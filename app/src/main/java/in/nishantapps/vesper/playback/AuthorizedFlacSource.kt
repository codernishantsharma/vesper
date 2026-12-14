package `in`.nishantapps.vesper.playback

import `in`.nishantapps.vesper.data.monochrome.MONOCHROME_API
import `in`.nishantapps.vesper.data.monochrome.MonochromeSession
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import okhttp3.OkHttpClient
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/** The credential is for the Monochrome playback origin only. Never place it in MediaItem or logs. */
internal object AuthorizedFlacEndpoint {
    private val safeId = Regex("(?:x:)?[A-Za-z0-9_-]{1,128}")
    private fun enc(value: String) = URLEncoder.encode(value,"UTF-8")
    fun unsigned(id: String): String? = id.takeIf(safeId::matches)?.let {
        MONOCHROME_API + "/listen/" + enc(it) + "?q=lossless"
    }
    fun signed(id: String, token: String, expiry: Long, now: Long): String? {
        if (token.isBlank() || expiry <= now) return null
        return unsigned(id)?.plus("&s=" + enc(token))
    }
    fun diagnostic(id: String): String? = unsigned(id)?.plus("&s=<redacted>")
}

internal class AuthorizedFlacFailure(val reason: String) : IOException("Authorized FLAC route failed: $reason")

/** Reject redirects so the session cannot travel to another origin. */
@UnstableApi
internal object AuthorizedFlacTransport {
    private const val MAX_REDIRECTS = 5
    private val apiHost = java.net.URI(MONOCHROME_API).host
    private val client = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false)
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS)
        .build()

    fun hasSession(session: MonochromeSession): Boolean = session.isFresh()

    internal fun redirectTarget(current: HttpUrl, location: String?, sessionToken: String): HttpUrl? {
        val target = location?.let(current::resolve) ?: return null
        if (!target.isHttps || target.port != 443 || target.username.isNotEmpty() || target.password.isNotEmpty())
            return null
        if (target.host != apiHost && target.queryParameter("s") == sessionToken) {
            return target.newBuilder().removeAllQueryParameters("s").build()
        }
        return target
    }

    fun open(id: String, range: String?, session: MonochromeSession): Response {
        val now = System.currentTimeMillis()/1000L
        val sessionToken = session.current()
        val signed = AuthorizedFlacEndpoint.signed(id,sessionToken,session.expiresAt(),now)
            ?: throw AuthorizedFlacFailure("session_unavailable")
        var request = Request.Builder().url(signed)
            .header("Accept","audio/flac, application/octet-stream")
            .header("Accept-Encoding","identity")
            .apply { if (range != null) header("Range",range) }.build()
        for (redirectCount in 0..MAX_REDIRECTS) {
            val response = try { client.newCall(request).execute() }
            catch (_: Exception) { throw AuthorizedFlacFailure("connection") }
            if (response.code == 200 || response.code == 206) return response
            if (response.code in 300..399) {
                val target = redirectTarget(response.request.url,response.header("Location"),sessionToken)
                response.close()
                if (target == null) throw AuthorizedFlacFailure("redirect_rejected")
                if (redirectCount == MAX_REDIRECTS) throw AuthorizedFlacFailure("redirect_limit")
                request = request.newBuilder().url(target).build()
                continue
            }
            val code = response.code
            val firstParty = response.request.url.host == apiHost
            response.close()
            if (code == 401 && firstParty) session.invalidate()
            throw AuthorizedFlacFailure("http_$code")
        }
        throw AuthorizedFlacFailure("redirect_limit")
    }

    /** Confirm the origin returns an actual native FLAC header before choosing the route. */
    fun probe(id: String, session: MonochromeSession) {
        open(id,"bytes=0-3",session).use { res ->
            val body = res.body
            val prefix = try { body.source().readByteArray(4) }
                catch (_: IOException) { throw AuthorizedFlacFailure("short_header") }
            if (!prefix.contentEquals(byteArrayOf(0x66,0x4c,0x61,0x43)))
                throw AuthorizedFlacFailure("not_flac")
        }
    }
}

/** Stable, credential-free URI is exposed to Media3; signed requests stay inside this source. */
@UnstableApi
internal class AuthorizedFlacDataSource(
   private val id: String,
   private val session: MonochromeSession
) : BaseDataSource(true) {
    private var response: Response? = null
    private var input: InputStream? = null
    private var spec: DataSpec? = null
    private var remaining = C.LENGTH_UNSET.toLong()
    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val range = if (dataSpec.position > 0 || dataSpec.length >= 0) {
            val end = if (dataSpec.length >= 0) max(dataSpec.position, dataSpec.position+dataSpec.length-1).toString() else ""
            "bytes=${dataSpec.position}-$end"
        } else null
        val res = AuthorizedFlacTransport.open(id,range,session)
        try {
            if (dataSpec.position > 0 && res.code != 206) throw AuthorizedFlacFailure("range_unsupported")
            if (res.code == 206) {
                val start = Regex("""bytes (\d+)-\d+/(?:\d+|\*)""").matchEntire(res.header("Content-Range").orEmpty())
                    ?.groupValues?.get(1)?.toLongOrNull()
                if (start != dataSpec.position) throw AuthorizedFlacFailure("range_mismatch")
            }
            val body = res.body
            val length = body.contentLength()
            remaining = if(dataSpec.length >= 0 && length >= 0) min(dataSpec.length,length)
                else if(dataSpec.length >= 0) dataSpec.length else length
            input = body.byteStream()
            response = res
            spec = dataSpec
            transferStarted(dataSpec)
            return remaining
        } catch (e: Exception) {
            res.close()
            throw if(e is AuthorizedFlacFailure) e else AuthorizedFlacFailure("invalid_response")
        }
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if(length == 0) return 0
        if(remaining == 0L) return C.RESULT_END_OF_INPUT
        val count = try { checkNotNull(input).read(buffer,offset,if(remaining >= 0) min(remaining,length.toLong()).toInt() else length) }
            catch (_: Exception) { throw AuthorizedFlacFailure("read_failed") }
        if(count < 0) {
            if(remaining > 0) throw AuthorizedFlacFailure("truncated")
            return C.RESULT_END_OF_INPUT
        }
        if(count > 0) {
            if(remaining >= 0) remaining -= count
            bytesTransferred(count)
        }
        return count
    }
    override fun getUri(): Uri? = spec?.uri
    override fun close() {
        try { response?.close() } finally {
            response=null; input=null
            if(spec != null) { spec=null; transferEnded() }
        }
    }
}
