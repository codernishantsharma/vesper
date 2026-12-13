package `in`.nishantapps.vesper.playback

import org.junit.Assert.*
import org.junit.Test

class AuthorizedFlacEndpointTest {
    @Test fun buildsFirstPartyUrlAndRedactsCredential() {
        val url=AuthorizedFlacEndpoint.signed("x:abc","test token&value",5000,1000)
        assertEquals("https://apiv2.monochrome.st/listen/x%3Aabc?q=lossless&s=test+token%26value",url)
        assertEquals("https://apiv2.monochrome.st/listen/x%3Aabc?q=lossless&s=<redacted>",AuthorizedFlacEndpoint.diagnostic("x:abc"))
        assertNull(AuthorizedFlacEndpoint.signed("x:abc","test",1000,1000))
        assertNull(AuthorizedFlacEndpoint.signed("x:abc","",5000,1000))
        assertNull(AuthorizedFlacEndpoint.signed("x:abc?s=other","test",5000,1000))
    }
}
