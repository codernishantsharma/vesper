package `in`.nishantapps.vesper.data.lossless

import `in`.nishantapps.vesper.BuildConfig
import `in`.nishantapps.vesper.core.model.Record
import `in`.nishantapps.vesper.data.catalog.YouTubeKind
import android.util.Log
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale

/** A metadata match, not confirmation of audio quality or playback authorization. */
internal data class LosslessTag(val catalogId: String, val kind: YouTubeKind) {
    val label: String get() = if (kind == YouTubeKind.SONG) "FLAC" else "Match"
    val detail: String get() = "Monochrome catalogue match; FLAC format unverified"
}

/** Stable ranking: matched songs first, then matched albums/artists, then original order. */
internal fun prioritizeCatalogMatches(records: List<Record>, tags: Map<String,LosslessTag>): List<Record> =
    records.sortedBy { record ->
        val tag = tags[record.id] ?: record.tracks.firstOrNull()?.let { tags[it.id] }
        when {
            tag?.kind == YouTubeKind.SONG && record.remoteKind == YouTubeKind.SONG -> 0
            tag != null -> 1
            else -> 2
        }
    }

internal object LosslessCatalog {
    private const val ROOT = "https://apiv2.monochrome.st"
    private const val MIN_SCORE = 1.2
    private val safeId = Regex("(?:x:)?[A-Za-z0-9_-]{1,128}")
    private val http = HttpClient(OkHttp) {
        followRedirects = false
        install(HttpTimeout) {
            requestTimeoutMillis = 8000
            connectTimeoutMillis = 5000
            socketTimeoutMillis = 8000
        }
    }

    internal data class Candidate(
        val id: String, val title: String, val artists: List<String>, val seconds: Int?,
        val codec: String? = null, val bitrateKbps: Int? = null, val lossless: Boolean? = null,
        val kind: YouTubeKind = YouTubeKind.SONG, val isrc: String? = null
    )

    internal fun searchUrl(query: String, kind: YouTubeKind?): String {
        val path = when (kind) {
            YouTubeKind.SONG -> "/tracks"
            YouTubeKind.ALBUM -> "/releases"
            YouTubeKind.ARTIST -> "/artists"
            else -> ""
        }
        return ROOT + "/catalog/search" + path + "?q=" + URLEncoder.encode(query.trim(), "UTF-8") +
            "&limit=1"
    }

    suspend fun search(query: String, kind: YouTubeKind?): List<Candidate> = withContext(Dispatchers.IO) {
        if (query.isBlank() || kind == YouTubeKind.PLAYLIST) return@withContext emptyList()
        val response = http.get(searchUrl(query, kind)) { header("Accept", "application/json") }
        if (BuildConfig.DEBUG) Log.d("VesperMonochrome", "catalog_http=" + response.status.value + " kind=" + (kind?.name ?: "ALL"))
        if (!response.status.isSuccess()) throw java.io.IOException("Catalog HTTP " + response.status.value)
        parseSearch(JSONObject(response.bodyAsText())).also { if (BuildConfig.DEBUG) Log.d("VesperMonochrome", "catalog_candidates=" + it.size) }
    }

    internal fun parseSearch(root: JSONObject): List<Candidate> = buildList {
        for ((key, kind) in listOf("tracks" to YouTubeKind.SONG, "releases" to YouTubeKind.ALBUM, "artists" to YouTubeKind.ARTIST)) {
            val array = root.optJSONArray(key) ?: continue
            for (i in 0 until minOf(array.length(), 100)) {
                val o = array.optJSONObject(i) ?: continue
                val id = str(o, when(kind) {
                    YouTubeKind.SONG -> "trackId"
                    YouTubeKind.ALBUM -> "releaseId"
                    else -> "artistId"
                }) ?: str(o,"id") ?: continue
                if (!safeId.matches(id)) continue
                if (kind == YouTubeKind.SONG && o.has("playable") && !o.optBoolean("playable",true)) continue
                val title = if(kind == YouTubeKind.ARTIST) str(o,"displayName") ?: str(o,"name") else str(o,"title")
                if (title == null) continue
                val artists = artistNames(o.optJSONArray("artists")).ifEmpty { artistNames(o.optJSONArray("artistNames")) }
                val seconds = if (kind == YouTubeKind.SONG) o.optLong("duration", 0).takeIf { it > 0 }?.let { (it / 1000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() } else null
                val isrc = str(o,"isrc")?.uppercase(Locale.ROOT)?.replace("-","")?.takeIf { it.matches(Regex("[A-Z]{2}[A-Z0-9]{3}[0-9]{7}")) }
                add(Candidate(id,title,artists,seconds,kind=kind,isrc=isrc))
            }
        }
    }

    private fun artistNames(array: JSONArray?): List<String> = buildList {
        if (array != null) for(i in 0 until array.length()) {
            when(val value = array.opt(i)) {
                is JSONObject -> (str(value,"name") ?: str(value,"displayName"))?.let(::add)
                is String -> value.trim().takeIf { it.isNotEmpty() }?.let(::add)
            }
        }
    }
    private fun str(o: JSONObject, key: String): String? =
        o.optString(key,"").trim().takeIf { it.isNotEmpty() && it != "null" }

    internal fun annotate(records: List<Record>, candidates: List<Candidate>): Map<String, LosslessTag> = buildMap {
        for (record in records) {
            val kind = record.remoteKind ?: continue
            if (kind == YouTubeKind.PLAYLIST) continue
            val track = if (kind == YouTubeKind.SONG) record.tracks.firstOrNull() else null
            val match = bestMatch(kind,track?.title ?: record.title,track?.artist ?: record.artist,track?.seconds ?: 0,candidates) ?: continue
            val tag = LosslessTag(match.id, kind)
            put(record.id,tag)
            track?.id?.let { put(it,tag) }
        }
    }

    internal fun bestMatch(kind: YouTubeKind, title: String, artist: String?, seconds: Int, candidates: List<Candidate>): Candidate? {
        val ranked = candidates.asSequence().filter { it.kind == kind }.distinctBy { it.id }.map { candidate ->
            val rating = if (kind == YouTubeKind.ARTIST) {
                if (normalize(title).isNotEmpty() && normalize(title) == normalize(candidate.title)) 2.0 else 0.0
            } else score(title,artist,seconds,candidate)
            candidate to rating
        }.filter { it.second >= MIN_SCORE }.sortedByDescending { it.second }.toList()
        // Album/single copies of the same recording share an ISRC. Treat them as
        // one recording, but keep different ISRCs (or missing ISRCs) separate.
        val distinct = ranked.distinctBy { (candidate,_) ->
            if (kind == YouTubeKind.SONG && candidate.isrc != null) "isrc:" + candidate.isrc else "id:" + candidate.id
        }
        val first = distinct.firstOrNull() ?: return null
        if (distinct.size > 1 && first.second - distinct[1].second < .15) return null
        return first.first
    }

    internal fun rejectionReason(title: String, artist: String?, seconds: Int, c: Candidate): String? {
        val rt = normalize(title)
        val ct = normalize(c.title)
        if (rt.isEmpty() || rt != ct) return "title_mismatch"
        if (variantWords(title) != variantWords(c.title)) return "recording_version_mismatch"
        val ra = normalizeArtist(artist.orEmpty())
        val artists = c.artists.map(::normalizeArtist).filter { it.isNotEmpty() }
        if (ra.isEmpty() || artists.isEmpty()) return "missing_artist"
        val individual = artist.orEmpty().split(Regex("""\s*(?:,|&|·| / |;|\bfeat\.?\s+|\bft\.?\s+|\bfeaturing\s+)\s*""",RegexOption.IGNORE_CASE)).map(::normalizeArtist)
        val artistMatch = artists.any { a -> sameArtist(a,ra) || individual.any { sameArtist(a,it) } } || ra == artists.joinToString(" ")
        if (!artistMatch) return "artist_mismatch"
        val wantedGuests = featuredArtists(title)
        val statedGuests = featuredArtists(c.title)
        if (wantedGuests.isNotEmpty() && statedGuests.isNotEmpty() && wantedGuests != statedGuests)
            return "featured_artist_mismatch"
        if (wantedGuests.isNotEmpty() && statedGuests.isEmpty()) {
            val extraArtists = artists.filterNot { a -> sameArtist(a,ra) || individual.any { sameArtist(a,it) } }
            if (extraArtists.isNotEmpty() && wantedGuests.none { g -> extraArtists.any { sameArtist(g,it) } })
                return "featured_artist_mismatch"
        }
        val delta = if (seconds > 0 && c.seconds != null && c.seconds > 0) kotlin.math.abs(seconds-c.seconds) else null
        if (delta != null && delta > 15) return "duration_mismatch"
        return null
    }

    internal fun score(title: String, artist: String?, seconds: Int, c: Candidate): Double {
        if (rejectionReason(title,artist,seconds,c) != null) return 0.0
        val delta = if (seconds > 0 && c.seconds != null && c.seconds > 0) kotlin.math.abs(seconds-c.seconds) else null
        val wantedGuests = featuredArtists(title)
        val candidateGuests = featuredArtists(c.title)
        val candidateCredits = c.artists.map(::normalizeArtist)
        val guestBonus = when {
            wantedGuests.isNotEmpty() && wantedGuests == candidateGuests -> .8
            wantedGuests.isNotEmpty() && wantedGuests.all { g -> candidateCredits.any { sameArtist(g,it) } } -> .65
            else -> 0.0
        }
        return 1.6 + guestBonus + when { delta == null -> 0.0; delta <= 2 -> .4; delta <= 6 -> .25; else -> 0.0 }
    }

    private fun sameArtist(a: String, b: String): Boolean {
        if (a.isBlank() || b.isBlank()) return false
        if (a == b) return true
        val parts = a.split(' ')
        return parts.size == 2 && parts.reversed().joinToString(" ") == b
    }

    private fun featuredArtists(title: String): Set<String> {
        val credits = Regex("""\b(?:feat(?:uring)?|ft)\.?\s+([^)]*)""",RegexOption.IGNORE_CASE)
            .find(title)?.groupValues?.get(1)?.substringBefore(']') ?: return emptySet()
        return credits.split(Regex("""\s*(?:,|&|;|\band\b)\s*""",RegexOption.IGNORE_CASE))
            .map(::normalizeArtist).filter { it.isNotBlank() }.toSet()
    }

    private val variants = Regex("""\b(live|acoustic|remix|instrumental|karaoke|sped[ -]up|slowed|nightcore|demo|radio edit|extended mix|clean|explicit)\b""",RegexOption.IGNORE_CASE)
    private fun variantWords(s: String): Set<String> = variants.findAll(s).map { it.value.lowercase(Locale.ROOT).replace('-',' ') }.toSet()
    private val edition = Regex("""(?:\(|\[)\s*(feat|ft|featuring|from|with|prod|remaster|remastered|deluxe|expanded|anniversary|live|edit|version|mix|radio|explicit|clean|bonus|mono|stereo)[^)\]]*[)\]]""",RegexOption.IGNORE_CASE)
    private val presentation = Regex("""(?:\s*[-–—|]\s*|\s*[(\[])\s*(?:official(?: music)? video|official audio|lyric video|lyrics|audio|visualizer|music video|video song)(?:\s+(?:hd|4k))?\s*[)\]]?\s*$""",RegexOption.IGNORE_CASE)
    private fun normalizeArtist(value: String): String =
        normalize(value.replace(Regex("""\s*[-–—]\s*topic\s*$""",RegexOption.IGNORE_CASE),""))
    internal fun normalize(value: String): String {
        // Remove Latin accents without stripping meaningful vowel signs in Indian scripts.
        var t = Normalizer.normalize(value,Normalizer.Form.NFD).replace(Regex("""(\p{IsLatin})\p{M}+"""),"$1")
        t = Normalizer.normalize(t,Normalizer.Form.NFC).lowercase(Locale.ROOT)
        // Stylized Latin O (e.g. H∅WL); do not rewrite isolated mathematical symbols.
        t = t.replace(Regex("""(?<=[a-z])[∅ø](?=[a-z])"""),"o")
        t = presentation.replace(t,"")
        t = Regex("""\s+[-–—]\s+(?:from\b|remaster(?:ed)?\b|live\b|acoustic\b|remix\b|radio edit\b|extended mix\b|sped[ -]up\b|slowed\b|instrumental\b|karaoke\b|demo\b|nightcore\b).*$""").replace(t,"")
        t = edition.replace(t," ")
        t = Regex("""\b(feat|ft|featuring)\b.*$""").replace(t," ")
        return t.replace(Regex("""[^\p{L}\p{M}\p{N} ]+""")," ").replace(Regex("""\s+""")," ").trim()
    }

    /** Small, bounded query alternatives for metadata spelling/presentation differences. */
    internal fun lookupQueries(title: String, artist: String): List<String> =
        listOf(title + " " + artist, normalize(title) + " " + normalizeArtist(artist), normalize(title))
            .map { it.trim().take(200) }.filter { it.isNotBlank() }.distinctBy { it.lowercase(Locale.ROOT) }

    internal fun describe(value: String): String = value.replace(Regex("""[\p{Cntrl}]""")," ").take(140)

    /** Debug-only summary: never returns the raw credential or any of its characters. */
    internal fun sessionDiagnostics(token: String, expiry: Long, now: Long): String {
        val present = token.isNotEmpty()
        val state = when {
            !present -> "missing"
            expiry <= now -> "expired"
            expiry - now <= 1800L -> "renewal_due"
            else -> "cached"
        }
        val fingerprint = if (present) {
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(token.toByteArray(Charsets.UTF_8))
                .take(6).joinToString("") { "%02x".format(Locale.ROOT,it.toInt() and 0xff) }
        } else "none"
        val remaining = if (present && expiry > now) expiry-now else 0L
        return "vesper_session=$state session_present=$present token_length=${token.length} " +
            "expires_epoch_s=$expiry remaining_s=$remaining sha256_prefix=$fingerprint"
    }

    internal fun logRejections(title: String, artist: String, seconds: Int, candidates: List<Candidate>) {
        if (!BuildConfig.DEBUG) return
        val tracks = candidates.filter { it.kind == YouTubeKind.SONG }
        val eligible = tracks.count { rejectionReason(title,artist,seconds,it) == null }
        Log.d("VesperMonochrome","catalog_no_confident_match candidates=" + tracks.size + " eligible=" + eligible +
            " reason=" + if (eligible > 0) "ambiguous_recording" else "metadata_mismatch")
        tracks.take(10).forEach { c ->
            Log.d("VesperMonochrome","candidate title=" + describe(c.title) + " artist=" + describe(c.artists.joinToString(", ")) +
                " duration=" + c.seconds + " reason=" + (rejectionReason(title,artist,seconds,c) ?: "eligible"))
        }
    }

    /** Redacted template only; the session value is never included. */
    internal fun diagnosticListenUrl(id: String): String? =
        streamEndpoint(id)?.plus("&s=<redacted>")

    /** Diagnostic string only. Never requested, never includes a session credential. */
    internal fun streamEndpoint(id: String): String? =
        id.takeIf { safeId.matches(it) }?.let { ROOT + "/listen/" + URLEncoder.encode(it,"UTF-8") + "?q=lossless" }
}

/** Process-local metadata map used by the playback service, including late search matches. */
internal object MonochromeMatchLog {
    private val matches = LinkedHashMap<String,String>(16,.75f,true)
    private val _newMatches = MutableSharedFlow<String>(extraBufferCapacity=64)
    val newMatches = _newMatches.asSharedFlow()
    private var current: Pair<String,Int>? = null
    private var playing = false
    private var logged: Pair<String,Int>? = null
    @Synchronized fun remember(tags: Map<String,LosslessTag>) {
        for ((id,tag) in tags) if (tag.kind == YouTubeKind.SONG) {
            val previous = matches[id]
            matches[id] = tag.catalogId
            if (previous != tag.catalogId) _newMatches.tryEmit(id)
        }
        while(matches.size > 512) matches.remove(matches.keys.first())
        maybeLog()
    }
    @Synchronized fun hasMatch(id: String): Boolean = matches.containsKey(id)
    @Synchronized fun catalogIdFor(id: String): String? = matches[id]
    @Synchronized fun onPlayback(id: String?, index: Int, isPlaying: Boolean) {
        val next = id?.let { it to index }
        if (next != current) {
            logged = null
            if (BuildConfig.DEBUG && next != null) Log.d("VesperMonochrome", "playback_item_changed cached_match=" + matches.containsKey(next.first))
        }
        current = next
        playing = isPlaying
        maybeLog()
    }
    private fun maybeLog() {
        if (!BuildConfig.DEBUG || !playing) return
        val item = current ?: return
        if (logged == item) return
        val id = matches[item.first] ?: return
        val endpoint = LosslessCatalog.diagnosticListenUrl(id) ?: return
        Log.d("VesperMonochrome", "matched_endpoint=$endpoint credential=redacted")
        logged = item
    }
}
