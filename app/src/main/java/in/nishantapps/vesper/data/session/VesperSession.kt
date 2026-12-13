package `in`.nishantapps.vesper.data.session

import android.content.Context
import android.util.Log
import `in`.nishantapps.vesper.BuildConfig
import kotlinx.coroutines.Job
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Acquires a Vesper playback session token, mirroring how Monochrome does it:
 *
 *   1. render https://monochrome.st/challenge (Cloudflare Turnstile) in a WebView
 *   2. catch the widget's one-shot callback token
 *   3. trade it at POST https://apiv2.monochrome.st/session  {"token": "<challenge>"}
 *      -> {"session": "<token>", "expires": <unix seconds>}
 *   4. keep it in memory and (optionally) sign protected URLs with ?s=<token>
 *
 * The token is cached in memory and encrypted at rest. Diagnostics never include credentials.
 */
internal object VesperSession {

    const val CHALLENGE_URL = "https://monochrome.st/challenge"
    const val API_ROOT = "https://apiv2.monochrome.st"
    const val SESSION_URL = API_ROOT + "/session"

    /** Origin the challenge page must be served from for the JS bridge to bind. */
    const val ORIGIN = "https://monochrome.st"

    /** Hosts that expect the ?s=<session> signature on the query string. */
    private val PROTECTED_HOSTS = setOf("apiv2.monochrome.st", "monochrome.st")

    // ---------------------------------------------------------------- internals

    private const val RENEW_MARGIN_SECONDS = 30L * 60
    private const val CHALLENGE_TIMEOUT_MS = 90_000L
    private const val FAILURE_COOLDOWN_MS = 30_000L

    enum class Stage { Idle, Running, Interactive, Exchanging, Failed }

    private val client = HttpClient(OkHttp) {
        followRedirects = false
        install(HttpTimeout) {
            requestTimeoutMillis = 20_000
            connectTimeoutMillis = 15_000
            socketTimeoutMillis = 20_000
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var warmJob: Job? = null
    private val _preview = MutableStateFlow(false)
    val preview: StateFlow<Boolean> = _preview.asStateFlow()

    fun startPreview() {
        if (!BuildConfig.DEBUG) return
        cancelChallenge()
        _preview.value = true
        _stage.value = Stage.Interactive
        log("preview_started network=false")
    }

    fun completePreview() {
        if (!_preview.value || !BuildConfig.DEBUG) return
        _stage.value = Stage.Exchanging
        log("preview_verification_complete network=false")
        warmJob = scope.launch {
            kotlinx.coroutines.delay(650)
            _stage.value = Stage.Idle
            _preview.value = false
            log("preview_complete session_created=false persisted=false")
        }
    }
    internal fun log(message: String) { if (BuildConfig.DEBUG) Log.d("VesperSession",message) }
    private var store: SessionStore? = null

    private val gate = Mutex()
    @Volatile private var pending: CompletableDeferred<String?>? = null

    private val _stage = MutableStateFlow(Stage.Idle)
    val stage: StateFlow<Stage> = _stage.asStateFlow()

    private val _session = MutableStateFlow("")
    val session: StateFlow<String> = _session.asStateFlow()

    @Volatile private var expiresAt: Long = 0L
    @Volatile private var lastFailureAt: Long = 0L

    /**
     * Call once from Application.onCreate: restores a persisted token so a warm start
     * never shows the challenge.
     */
    fun install(context: Context) {
        if (store != null) return
        store = SessionStore(context.applicationContext)
        val saved = store?.load()
        if (saved != null && saved.token.isNotBlank() && saved.expires > nowSeconds()) {
            expiresAt = saved.expires
            _session.value = saved.token
            log("startup_restore=cached remaining_s=" + (expiresAt-nowSeconds()))
        } else {
            if (saved != null) store?.clear()
            log("startup_restore=" + if(saved == null) "missing_or_unreadable" else "expired")
        }
    }

    /** Called when the foreground activity can actually host the verification page. */
    fun warm(force: Boolean = false) {
        if (_preview.value) return
        if (isFresh()) {
            log("startup_session=cached")
            return
        }
        if (warmJob?.isActive == true) return
        if (!force && _stage.value == Stage.Failed) return
        if (force) lastFailureAt = 0L
        log("startup_session=" + if(current.isEmpty()) "missing" else "renewal_due")
        warmJob = scope.launch { ensure() }
    }

    fun dismissFailure() {
        if (_stage.value == Stage.Failed) _stage.value = Stage.Idle
    }

    // ------------------------------------------------------------------- public

    /** Cached token, or "" when nothing has been acquired yet. */
    val current: String get() = _session.value

    val expiry: Long get() = expiresAt

    fun isFresh(): Boolean = current.isNotEmpty() && expiresAt - RENEW_MARGIN_SECONDS > nowSeconds()

    /** Drops the cached token so the next [ensure] runs the challenge again. */
    fun clear() {
        cancelChallenge()
        _session.value = ""
        expiresAt = 0L
        _stage.value = Stage.Idle
        store?.clear()
    }

    /**
     * Returns a usable session token, running the WebView challenge if the cached
     * one is missing or inside the renewal window. Returns "" on failure.
     *
     * Must be called from a coroutine whose lifetime covers the challenge; the host
     * composable ([SessionChallengeHost]) is what actually renders the widget.
     */
    suspend fun ensure(quiet: Boolean = false): String = gate.withLock {
        if (isFresh()) return@withLock current
        // Don't reopen the challenge for every keystroke after one failure.
        if (System.currentTimeMillis() - lastFailureAt < FAILURE_COOLDOWN_MS) return@withLock ""
        log("challenge_start destination=$CHALLENGE_URL")
        val challenge = awaitChallengeToken()
        if (challenge == null) {
            _stage.value = if (quiet) Stage.Idle else Stage.Failed
            lastFailureAt = System.currentTimeMillis()
            log("challenge_unsuccessful token_received=false exchange_started=false")
            return@withLock ""
        }
        _stage.value = Stage.Exchanging
        val token = exchange(challenge)
        if (token.isEmpty()) {
            lastFailureAt = System.currentTimeMillis()
            _stage.value = if (quiet) Stage.Idle else Stage.Failed
        } else _stage.value = Stage.Idle
        token
    }

    /**
     * Skips the WebView entirely — useful when you already have a challenge token
     * (e.g. pasted by hand while debugging the endpoint).
     */
    suspend fun exchangeManually(challengeToken: String): String =
        gate.withLock { exchange(challengeToken.trim()) }

    /** Appends ?s=<session> to hosts listed in [PROTECTED_HOSTS]. No-op otherwise. */
    fun protect(url: String): String {
        val t = current
        if (t.isEmpty() || expiry <= nowSeconds()) return url
        val u = runCatching { android.net.Uri.parse(url) }.getOrNull() ?: return url
        val host = u.host ?: return url
        if (host !in PROTECTED_HOSTS || u.scheme != "https" || u.userInfo != null || u.port !in listOf(-1,443)) return url
        if (u.getQueryParameter("s") != null) return url
        return u.buildUpon().appendQueryParameter("s", t).build().toString()
    }

    // ------------------------------------------------------- challenge plumbing

    private suspend fun awaitChallengeToken(): String? {
        if (pending != null) return null // one challenge at a time
        val slot = CompletableDeferred<String?>()
        pending = slot
        _stage.value = Stage.Running
        log("callback_wait_started timeout_ms=$CHALLENGE_TIMEOUT_MS")
        return try {
            withTimeoutOrNull(CHALLENGE_TIMEOUT_MS) {
                val value = slot.await()
                value.orEmpty()
            }.let { value ->
                if (value == null) log("challenge_timeout_no_callback token_received=false")
                value?.takeIf { it.isNotBlank() }
            }
        } finally {
            if (pending === slot) pending = null
        }
    }

    /** Called by the WebView bridge (or by the page itself). */
    fun onBridgeMessage(raw: String) {
        val message = SessionBridgeMessage.parse(raw)
        log("bridge_message type=" + (message?.kind?.wireName ?: "unknown"))
        when (message?.kind) {
            SessionBridgeMessage.Kind.Token -> onToken(message.value)
            SessionBridgeMessage.Kind.State -> onChallengeState(message.value == "interactive")
            SessionBridgeMessage.Kind.Error -> onChallengeError()
            null -> Unit
        }
    }

    fun onChallengeState(interactive: Boolean) {
        if (pending?.isCompleted == false && _stage.value != Stage.Failed) {
            _stage.value = if (interactive) Stage.Interactive else Stage.Running
        }
    }

    fun onToken(token: String) {
        val slot = pending
        if (slot == null || slot.isCompleted) {
            log("challenge_callback_ignored reason=no_pending_check")
            return
        }
        if (token.isBlank()) {
            log("challenge_callback_empty token_received=false")
            return
        }
        log("challenge_token_received token_present=true length=" + token.length)
        slot.complete(token)
    }

    fun onChallengeError(reason: String = "page_reported_error") {
        log("challenge_error=$reason")
        val slot = pending ?: return
        if (!slot.isCompleted) slot.complete(null)
    }

    fun cancelChallenge() {
        _preview.value = false
        log("challenge_cancelled")
        warmJob?.cancel()
        pending?.let { if (!it.isCompleted) it.cancel() }
        pending = null
        _stage.value = Stage.Idle
    }

    // ---------------------------------------------------------------- exchange

    private suspend fun exchange(challengeToken: String): String {
        if (challengeToken.isEmpty()) return ""
        val body = JSONObject().put("token", challengeToken).toString()
        return try {
            log("session_exchange_start method=POST destination=$SESSION_URL body_fields=token token_present=true")
            val res = client.post(SESSION_URL) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
            log("session_exchange_http=" + res.status.value)
            val text = res.bodyAsText()
            if (!res.status.isSuccess()) {
                log("session_exchange_rejected")
                return ""
            }
            val json = runCatching { JSONObject(text) }.getOrNull() ?: run {
                log("session_exchange_invalid_json")
                return ""
            }
            val token = pickString(json, "session")
            if (token.isNullOrBlank()) {
                log("session_exchange_missing_token")
                return ""
            }
            log("session_response_token_present=true length=" + token.length)
            val expires = pickLong(json, "expires")
            if (expires == null || expires <= nowSeconds()) {
                log("session_exchange_invalid_expiry")
                return ""
            }
            expiresAt = expires
            _session.value = token
            log("session_storage_start target=encrypted_session.bin")
            val saved = store?.save(token, expires) == true
            log("session_acquired remaining_s=" + (expires-nowSeconds()) + " persisted=$saved")
            token
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("session_exchange_failed=" + e.javaClass.simpleName)
            ""
        }
    }

    /** Tolerates a token wrapped one level deep, e.g. {"content":{"session":…}}. */
    private fun pickString(o: JSONObject, key: String): String? {
        o.optString(key, "").takeIf { it.isNotEmpty() }?.let { return it }
        for (wrapper in listOf("content", "data", "result")) {
            val inner = o.optJSONObject(wrapper) ?: continue
            inner.optString(key, "").takeIf { it.isNotEmpty() }?.let { return it }
        }
        return null
    }

    private fun pickLong(o: JSONObject, key: String): Long? {
        o.optLong(key, 0L).takeIf { it > 0L }?.let { return it }
        for (wrapper in listOf("content", "data", "result")) {
            val inner = o.optJSONObject(wrapper) ?: continue
            inner.optLong(key, 0L).takeIf { it > 0L }?.let { return it }
        }
        return null
    }

    private fun nowSeconds(): Long = System.currentTimeMillis() / 1000L
}
