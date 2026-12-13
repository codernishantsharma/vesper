package `in`.nishantapps.vesper.data.monochrome

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Progress of the Turnstile challenge that mints a session. */
internal enum class MonochromeChallenge {
    /** Nothing to do; no WebView is mounted. */
    IDLE,

    /** The page is solving the challenge on its own, off-screen. */
    RUNNING,

    /** Turnstile needs the user to tap; the host makes itself visible. */
    INTERACTIVE,

    /** The challenge did not complete. */
    FAILED
}

private const val CHALLENGE_TIMEOUT_MS = 90_000L
private const val FAILURE_BACKOFF_MS = 15_000L
private const val CONNECT_TIMEOUT_MS = 15_000
private const val READ_TIMEOUT_MS = 20_000

/**
 * Holds the Monochrome playback session and renews it lazily, exactly like Monochrome's
 * `Session::ensure_inner`:
 *
 *  1. A token that still has [MONOCHROME_RENEW_MARGIN_SECONDS] left is returned as-is — no network.
 *  2. Otherwise the challenge page is asked for a Turnstile token, the token is exchanged at
 *     `POST /session`, and the result is persisted. This happens *before* the old token expires, so
 *     a request never races the deadline.
 *  3. Renewals are serialised, so a burst of callers produces exactly one challenge, and a recent
 *     failure is remembered for [FAILURE_BACKOFF_MS] instead of re-running the challenge in a loop.
 *
 * The UI half is [in].nishantapps.vesper.ui.components.MonochromeChallengeHost: it observes
 * [challenge] and drives [onToken], [onChallengeState] and [onChallengeError] from the WebView.
 */
internal class MonochromeSession(
    private val store: MonochromeSessionStore,
    private val endpoint: String = MONOCHROME_SESSION_URL,
    private val clock: () -> Long = System::currentTimeMillis
) {
    constructor(context: Context) : this(MonochromeSessionStore(context.applicationContext))

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gate = Mutex()
    private val waiters = Any()
    private var waiter: CompletableDeferred<String?>? = null

    @Volatile
    private var failedAt = 0L

    private val _token = MutableStateFlow(store.read())
    private val _challenge = MutableStateFlow(MonochromeChallenge.IDLE)

    /** Current token and expiry; safe to observe from the UI. */
    val token: StateFlow<MonochromeToken> = _token.asStateFlow()

    /** What the challenge host should render right now. */
    val challenge: StateFlow<MonochromeChallenge> = _challenge.asStateFlow()

    private fun nowSeconds() = clock() / 1000

    fun current(): String = _token.value.session

    fun expiresAt(): Long = _token.value.expires

    fun isFresh(): Boolean = _token.value.isFresh(nowSeconds())

    /** Drops the token after the gate rejects it, so the next call re-challenges. */
    fun invalidate() {
        store.clear()
        _token.value = MonochromeToken()
    }

    /**
     * Renews a stored session in the background when it is about to expire, without ever starting
     * a challenge for someone who is not using Monochrome at all. Safe to call on every foreground.
     */
    fun renewIfStale() {
        val token = _token.value
        if (!token.present || token.isFresh(nowSeconds())) return
        scope.launch { runCatching { ensure(quiet = true) } }
    }

    /**
     * Returns a usable session, renewing it first when it is missing or inside the margin.
     * The returned string can be empty when the challenge could not complete; callers then see the
     * gate's `401` and should report it through [invalidate].
     */
    suspend fun ensure(quiet: Boolean = false): String {
        if (isFresh()) return current()
        if (clock() - failedAt < FAILURE_BACKOFF_MS) return current()
        gate.withLock {
            if (isFresh()) return current()
            setChallenge(MonochromeChallenge.RUNNING)
            val solved = awaitChallenge(CHALLENGE_TIMEOUT_MS)
            if (solved == null) {
                if (!quiet) failedAt = clock()
                setChallenge(if (quiet) MonochromeChallenge.IDLE else MonochromeChallenge.FAILED)
            } else if (exchange(solved)) {
                setChallenge(MonochromeChallenge.IDLE)
            } else {
                // Turnstile answered but the gate refused the exchange (or the network failed):
                // surface it the same way as an unsolved challenge so the card offers a retry.
                failedAt = clock()
                setChallenge(if (quiet) MonochromeChallenge.IDLE else MonochromeChallenge.FAILED)
            }
            return current()
        }
    }

    /** Ensures a fresh session, then returns [rawUrl] with `s=` attached when the host is gated. */
    suspend fun attach(rawUrl: String, apiHost: String? = null): String =
        monochromeRequestUrl(rawUrl, ensure(), apiHost)

    /** Attaches whatever session is already held; use when a network round trip is not acceptable. */
    fun attachNow(rawUrl: String, apiHost: String? = null): String =
        monochromeRequestUrl(rawUrl, current(), apiHost)

    /** Called by the challenge host when Turnstile produces a token. */
    fun onToken(value: String) {
        if (value.isBlank()) {
            onChallengeError()
            return
        }
        val pending = synchronized(waiters) {
            val current = waiter
            waiter = null
            current
        }
        if (pending != null) {
            pending.complete(value)
        } else {
            // A late token (challenge finished after the caller timed out) is still worth keeping.
            scope.launch { exchange(value) }
        }
    }

    /** Called by the challenge host when Turnstile starts or stops needing a tap. */
    fun onChallengeState(interactive: Boolean) {
        val waiting = synchronized(waiters) { waiter != null }
        if (!waiting) return
        setChallenge(if (interactive) MonochromeChallenge.INTERACTIVE else MonochromeChallenge.RUNNING)
    }

    /** Called by the challenge host when the page reports a failure. */
    fun onChallengeError() {
        val pending = synchronized(waiters) {
            val current = waiter
            waiter = null
            current
        }
        pending?.complete(null)
    }

    /** Clears the remembered failure and lets the next [ensure] try again. */
    fun retry() {
        failedAt = 0
        setChallenge(MonochromeChallenge.IDLE)
    }

    /** Hides the failure card without retrying now. */
    fun dismissFailure() {
        if (_challenge.value == MonochromeChallenge.FAILED) setChallenge(MonochromeChallenge.IDLE)
    }

    private fun setChallenge(state: MonochromeChallenge) {
        if (_challenge.value != state) _challenge.value = state
    }

    private suspend fun awaitChallenge(timeoutMs: Long): String? {
        val deferred = CompletableDeferred<String?>()
        synchronized(waiters) { waiter = deferred }
        return try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } finally {
            synchronized(waiters) { if (waiter === deferred) waiter = null }
        }
    }

    private suspend fun exchange(challengeToken: String): Boolean = withContext(Dispatchers.IO) {
        val token = runCatching { post(challengeToken) }.getOrNull()
        if (token == null || !token.present) return@withContext false
        store.write(token)
        _token.value = token
        true
    }

    private fun post(challengeToken: String): MonochromeToken? {
        val connection = URL(endpoint).openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Accept", "application/json")
            val body = JSONObject().put("token", challengeToken).toString().toByteArray(Charsets.UTF_8)
            connection.outputStream.use { it.write(body) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) null else parseMonochromeSession(text, nowSeconds())
        } finally {
            runCatching { connection.disconnect() }
        }
    }
}

/** Process-wide session shared by the challenge host and every request helper. */
internal object MonochromeSessions {
    @Volatile
    private var instance: MonochromeSession? = null

    fun of(context: Context): MonochromeSession =
        instance ?: synchronized(this) {
            instance ?: MonochromeSession(context.applicationContext).also { instance = it }
        }
}

/**
 * Attaches the session to ordinary `HttpURLConnection` requests.
 *
 * ```kotlin
 * val connection = MonochromeRequests.open(MonochromeSessions.of(context), url, mapOf("Range" to "bytes=0-0"))
 * if (MonochromeRequests.rejectIfUnauthorized(session, connection.responseCode)) { /* re-challenge */ }
 * ```
 */
internal object MonochromeRequests {
    suspend fun open(
        session: MonochromeSession,
        rawUrl: String,
        headers: Map<String, String> = emptyMap()
    ): HttpURLConnection {
        val connection = URL(session.attach(rawUrl)).openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = 30_000
        headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
        return connection
    }

    /** True when the gate rejected the request; the session has been cleared so the next call renews. */
    fun rejectIfUnauthorized(session: MonochromeSession, responseCode: Int): Boolean {
        if (responseCode != HttpURLConnection.HTTP_UNAUTHORIZED) return false
        session.invalidate()
        return true
    }
}
