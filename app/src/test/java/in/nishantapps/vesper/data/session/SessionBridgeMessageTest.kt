package `in`.nishantapps.vesper.data.session

import org.junit.Assert.*
import org.junit.Test

class SessionBridgeMessageTest {
    @Test fun preservesCallbackPayloadWithoutLoggingIt() {
        val message = requireNotNull(SessionBridgeMessage.parse("token:demo:sample"))
        assertEquals(SessionBridgeMessage.Kind.Token,message.kind)
        assertEquals("demo:sample",message.value)
        assertFalse(message.toString().contains("demo:sample"))
    }

    @Test fun acceptsStateAndErrorMessages() {
        assertEquals("interactive",SessionBridgeMessage.parse("state:interactive")?.value)
        assertEquals(SessionBridgeMessage.Kind.State,SessionBridgeMessage.parse("state:idle")?.kind)
        assertEquals(SessionBridgeMessage.Kind.Error,SessionBridgeMessage.parse("error:test")?.kind)
        assertNull(SessionBridgeMessage.parse("unexpected:test"))
    }
}
