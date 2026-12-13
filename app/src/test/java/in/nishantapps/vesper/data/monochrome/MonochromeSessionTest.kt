package `in`.nishantapps.vesper.data.monochrome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MonochromeSessionTest {
    private val now = 1_700_000_000L

    @Test fun tokenRenewsInsideTheMargin() {
        val fresh = MonochromeToken("s", now + 3_600)
        assertTrue(fresh.isFresh(now))
        // 31 minutes left is still online; 29 minutes is not, because renewal happens at 30.
        assertTrue(MonochromeToken("s", now + 31 * 60).isFresh(now))
        assertFalse(MonochromeToken("s", now + 29 * 60).isFresh(now))
        assertFalse(MonochromeToken("s", now - 1).isFresh(now))
        assertFalse(MonochromeToken("", now + 3_600).isFresh(now))
        assertFalse(MonochromeToken().isFresh(now))
    }

    @Test fun successfulExchangeIsParsed() {
        val token = parseMonochromeSession("""{"session":"eyJhbGciOi","expires":${now + 7200}}""", now)
        assertEquals("eyJhbGciOi", token?.session)
        assertEquals(now + 7200, token?.expires)
    }

    @Test fun exchangeToleratesStringAndMillisecondExpiry() {
        assertEquals(now + 7200, parseMonochromeSession("""{"session":"a","expires":"${now + 7200}"}""", now)?.expires)
        assertEquals(now + 7200, parseMonochromeSession("""{"session":"a","expires":${(now + 7200) * 1000}}""", now)?.expires)
    }

    @Test fun rejectedChallengeYieldsNoToken() {
        assertNull(parseMonochromeSession("""{"error":"CHALLENGE_FAILED"}""", now))
        assertNull(parseMonochromeSession("""{"session":""}""", now))
        assertNull(parseMonochromeSession("<html>nope</html>", now))
    }

    @Test fun missingExpiryStillUsesTheToken() {
        val token = parseMonochromeSession("""{"session":"a"}""", now)
        assertEquals(now + MONOCHROME_FALLBACK_LIFETIME_SECONDS, token?.expires)
        assertTrue(token!!.isFresh(now))
        // A past expiry is repaired the same way instead of looping the challenge.
        assertTrue(parseMonochromeSession("""{"session":"a","expires":${now - 5}}""", now)!!.isFresh(now))
    }

    @Test fun sessionParameterIsAttachedOnlyToGatedHosts() {
        val gated = monochromeRequestUrl("https://apiv2.monochrome.st/listen/abc?q=lossless", "tok")
        assertEquals("https://apiv2.monochrome.st/listen/abc?q=lossless&s=tok", gated)
        assertEquals(
            "https://senl.monochrome.st/x",
            monochromeRequestUrl("https://senl.monochrome.st/x", "")
        )
        assertEquals(
            "https://example.org/listen?q=hi",
            monochromeRequestUrl("https://example.org/listen?q=hi", "tok")
        )
        assertEquals(
            "https://api.example.test/listen?a=1&s=tok",
            monochromeRequestUrl("https://api.example.test/listen?a=1", "tok", "api.example.test")
        )
    }

    @Test fun staleSessionParameterIsReplacedNotDuplicated() {
        assertEquals(
            "https://apiv2.monochrome.st/listen/abc?q=hi&n=2&s=new",
            monochromeRequestUrl("https://apiv2.monochrome.st/listen/abc?q=hi&s=old&n=2", "new")
        )
    }

    @Test fun sessionParameterIsUriEncodedLikeAndroid() {
        assertEquals("a%20b%2Bc", monochromeEncode("a b+c"))
        // Same alphabet as Android's Uri.encode and Monochrome's core: ~ * ! . ' ( ) - _ survive.
        assertEquals("a%20b%26c%2F%C3%A9*~", monochromeEncode("a b&c/é*~"))
        assertEquals("._-!'()*~", monochromeEncode("._-!'()*~"))
        assertTrue(monochromeRequestUrl("https://apiv2.monochrome.st/l?q=1", "a/b+c").endsWith("s=a%2Fb%2Bc"))
    }

    @Test fun storedTokenSurvivesARoundTrip() {
        val token = MonochromeToken("abc.def", now + 60)
        assertEquals(token, decodeMonochromeToken(encodeMonochromeToken(token)))
        assertEquals(MonochromeToken(), decodeMonochromeToken(null))
        assertEquals(MonochromeToken(), decodeMonochromeToken("not json"))
        assertFalse(decodeMonochromeToken("""{"session":""}""").present)
    }

    @Test fun bridgeMessagesAreDecoded() {
        assertEquals(MonochromeBridgeEvent.Solved("0.abc"), parseMonochromeBridgeMessage("token:0.abc"))
        // Turnstile tokens can contain a colon; only the first one separates the kind.
        assertEquals(MonochromeBridgeEvent.Solved("a:b"), parseMonochromeBridgeMessage("token:a:b"))
        assertEquals(MonochromeBridgeEvent.Interaction(true), parseMonochromeBridgeMessage("state:interactive"))
        assertEquals(MonochromeBridgeEvent.Interaction(false), parseMonochromeBridgeMessage("state:idle"))
        assertEquals(MonochromeBridgeEvent.Failed, parseMonochromeBridgeMessage("error:300030"))
        assertNull(parseMonochromeBridgeMessage("token:"))
        assertNull(parseMonochromeBridgeMessage("something-else"))
        assertNull(parseMonochromeBridgeMessage(null))
    }
}
