package `in`.nishantapps.vesper.data.monochrome

import org.json.JSONObject
import java.net.URI
import java.util.Locale

/**
 * The shape of Monochrome's playback gate, ported from `monochrome-music/mobile`
 * (`core/src/session.rs` and `core/src/streams.rs`).
 *
 * `apiv2.monochrome.st` answers `401` for `/listen` unless the request carries the short-lived
 * session token that `POST /session` mints. That token is only issued in exchange for a solved
 * Cloudflare Turnstile challenge, which `monochrome.st/challenge` renders inside a WebView.
 *
 * Everything here is pure so the rules stay unit-testable off-device:
 *
 *  - [MonochromeToken] holds the token plus its absolute expiry (epoch seconds).
 *  - [parseMonochromeSession] reads the `/session` response body.
 *  - [monochromeRequestUrl] adds the `s` parameter the API expects.
 *  - [parseMonochromeBridgeMessage] decodes what the WebView hook reports.
 */

/** API host that owns `/session` and `/listen`. */
internal const val MONOCHROME_API = "https://apiv2.monochrome.st"

/** Turnstile page; the challenge WebView loads exactly this document. */
internal const val MONOCHROME_CHALLENGE_URL = "https://monochrome.st/challenge"

/** Origin allowed to talk to the challenge bridge. */
internal const val MONOCHROME_ORIGIN = "https://monochrome.st"

/** Token exchange endpoint; `POST {"token": "<turnstile>"}`. */
internal const val MONOCHROME_SESSION_URL = "$MONOCHROME_API/session"

/**
 * Renew this long before expiry. Monochrome uses the same 30 minute margin, so a request can
 * never start on a token that expires while the answer is in flight.
 */
internal const val MONOCHROME_RENEW_MARGIN_SECONDS = 30L * 60

/** Used when the API omits `expires` so a token is never treated as instantly stale. */
internal const val MONOCHROME_FALLBACK_LIFETIME_SECONDS = MONOCHROME_RENEW_MARGIN_SECONDS + 600

/** Hosts whose URLs accept the `s` session parameter. */
internal val monochromeProtectedHosts = setOf(
    "apiv2.monochrome.st",
    "apiv2n2.monochrome.st",
    "senl.monochrome.st"
)

/** A session token and the instant it stops being usable. */
internal data class MonochromeToken(val session: String = "", val expires: Long = 0L) {
    val present: Boolean get() = session.isNotBlank()

    /** True while the token has more than [marginSeconds] left, so it is safe to start a request. */
    fun isFresh(nowSeconds: Long, marginSeconds: Long = MONOCHROME_RENEW_MARGIN_SECONDS): Boolean =
        present && expires - marginSeconds > nowSeconds
}

private const val HEX = "0123456789ABCDEF"

/** Byte-identical to Android's `Uri.encode` alphabet, which Monochrome's core also uses. */
internal fun monochromeEncode(value: String): String = buildString {
    for (byte in value.toByteArray(Charsets.UTF_8)) {
        val code = byte.toInt() and 0xff
        val char = code.toChar()
        val unreserved = char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' ||
            char in "_-!.'()*~"
        if (unreserved) {
            append(char)
        } else {
            append('%').append(HEX[code ushr 4]).append(HEX[code and 0x0f])
        }
    }
}

/**
 * Returns [rawUrl] with the session attached as `s=…`, or unchanged when the host does not use
 * the gate. Any stale `s` is dropped first so repeated calls cannot pile parameters up.
 */
internal fun monochromeRequestUrl(rawUrl: String, session: String, apiHost: String? = null): String {
    if (session.isBlank()) return rawUrl
    val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return rawUrl
    val host = uri.host?.lowercase(Locale.ROOT) ?: return rawUrl
    val gated = host in monochromeProtectedHosts || (apiHost != null && host == apiHost.lowercase(Locale.ROOT))
    if (!gated) return rawUrl
    val parts = uri.rawQuery?.split('&').orEmpty()
        .filter { it.isNotEmpty() && it.substringBefore('=') != "s" }
        .toMutableList()
    parts += "s=" + monochromeEncode(session)
    return buildString {
        append(uri.scheme).append("://").append(uri.rawAuthority).append(uri.rawPath.orEmpty())
        append('?').append(parts.joinToString("&"))
        uri.rawFragment?.let { append('#').append(it) }
    }
}

/**
 * Reads `{"session": "...", "expires": <epoch seconds>}`.
 *
 * Returns `null` when the body carries no token at all (a rejected or malformed challenge).
 * A missing or already-past `expires` falls back to a short lifetime instead of `0`, which would
 * otherwise make every later request look stale and re-run the challenge in a loop.
 */
internal fun parseMonochromeSession(body: String, nowSeconds: Long): MonochromeToken? {
    val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
    val session = root.optString("session", "").trim()
    if (session.isEmpty()) return null
    val raw = root.opt("expires")
    val expires = when (raw) {
        is Number -> raw.toLong()
        is String -> raw.toLongOrNull() ?: 0L
        else -> 0L
    }.let { value -> if (value > 100_000_000_000L) value / 1000 else value }
    val usable = if (expires > nowSeconds) expires else nowSeconds + MONOCHROME_FALLBACK_LIFETIME_SECONDS
    return MonochromeToken(session, usable)
}

/** On-disk form; the bytes themselves are sealed by the Keystore in MonochromeSessionStore. */
internal fun encodeMonochromeToken(token: MonochromeToken): String =
    JSONObject().put("session", token.session).put("expires", token.expires).toString()

internal fun decodeMonochromeToken(raw: String?): MonochromeToken {
    if (raw.isNullOrBlank()) return MonochromeToken()
    val root = runCatching { JSONObject(raw) }.getOrNull() ?: return MonochromeToken()
    return MonochromeToken(root.optString("session", ""), root.optLong("expires", 0L))
}

/** What the challenge page reports back through the WebView bridge. */
internal sealed interface MonochromeBridgeEvent {
    /** A solved challenge, ready to exchange for a session. */
    data class Solved(val token: String) : MonochromeBridgeEvent

    /** Turnstile wants a tap (true) or finished interacting (false). */
    data class Interaction(val interactive: Boolean) : MonochromeBridgeEvent

    /** The challenge failed or timed out. */
    data object Failed : MonochromeBridgeEvent
}

/** Decodes `token:<value>`, `state:interactive|idle` and `error:<code>` from the page hook. */
internal fun parseMonochromeBridgeMessage(raw: String?): MonochromeBridgeEvent? {
    if (raw.isNullOrEmpty()) return null
    val kind = raw.substringBefore(':')
    val value = raw.substringAfter(':', "")
    return when (kind) {
        "token" -> value.takeIf { it.isNotBlank() }?.let(MonochromeBridgeEvent::Solved)
        "state" -> MonochromeBridgeEvent.Interaction(value == "interactive")
        "error" -> MonochromeBridgeEvent.Failed
        else -> null
    }
}
