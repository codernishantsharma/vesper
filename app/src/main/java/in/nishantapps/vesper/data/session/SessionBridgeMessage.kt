package `in`.nishantapps.vesper.data.session

/** Wire messages from the first-party verification page. Never log message contents. */
internal class SessionBridgeMessage private constructor(val kind: Kind, val value: String) {
    enum class Kind(val wireName: String) {
        Token("token"), State("state"), Error("error")
    }
    override fun toString(): String = "SessionBridgeMessage(kind=${kind.wireName}, value=<redacted>)"

    companion object {
        fun parse(raw: String): SessionBridgeMessage? {
            val kind = Kind.entries.firstOrNull { it.wireName == raw.substringBefore(':') }
                ?: return null
            val value = raw.substringAfter(':', "")
            return SessionBridgeMessage(kind, value)
        }
    }
}
