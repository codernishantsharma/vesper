package `in`.nishantapps.vesper.playback

import org.junit.Assert.*
import org.junit.Test
import okhttp3.Request

class AuthorizedFlacEndpointTest {
    @Test fun buildsMonochromeUrlAndRedactsCredential() {
        val url=AuthorizedFlacEndpoint.signed("x:abc","test token&value",5000,1000)
        assertEquals("https://apiv2.monochrome.st/listen/x%3Aabc?q=lossless&s=test+token%26value",url)
        assertEquals("https://apiv2.monochrome.st/listen/x%3Aabc?q=lossless&s=<redacted>",AuthorizedFlacEndpoint.diagnostic("x:abc"))
        assertNull(AuthorizedFlacEndpoint.signed("x:abc","test",1000,1000))
        assertNull(AuthorizedFlacEndpoint.signed("x:abc","",5000,1000))
        assertNull(AuthorizedFlacEndpoint.signed("x:abc?s=other","test",5000,1000))
        assertNull(AuthorizedFlacEndpoint.unsigned("x:abc?other"))
    }

    @Test fun resolvesHttpsRedirectsWithoutForwardingTheSessionToTheCdn() {
        val request = Request.Builder()
            .url("https://apiv2.monochrome.st/listen/abc?q=lossless&s=session-token")
            .build()
        val target = AuthorizedFlacTransport.redirectTarget(
            request.url,
            "https://cdn.example/audio.flac?sig=media-token&s=session-token",
            "session-token"
        )
        assertEquals("https://cdn.example/audio.flac?sig=media-token",target?.toString())
        assertEquals(
            "https://apiv2.monochrome.st/audio.flac",
            AuthorizedFlacTransport.redirectTarget(request.url,"/audio.flac","session-token")?.toString()
        )
    }

    @Test fun rejectsInsecureOrCredentialBearingRedirects() {
        val request = Request.Builder()
            .url("https://apiv2.monochrome.st/listen/abc?q=lossless&s=session-token")
            .build()
        assertNull(AuthorizedFlacTransport.redirectTarget(request.url,"http://cdn.example/audio.flac","session-token"))
        assertNull(AuthorizedFlacTransport.redirectTarget(request.url,"https://user:pass@cdn.example/audio.flac","session-token"))
        assertNull(AuthorizedFlacTransport.redirectTarget(request.url,null,"session-token"))
    }
}
