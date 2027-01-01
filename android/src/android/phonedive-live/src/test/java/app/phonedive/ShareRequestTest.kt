package app.phonedive

import org.junit.Assert.*
import org.junit.Test

class ShareRequestTest {
    @Test
    fun cancellationAndMissingGrantsDiscardTheRequest() {
        val gate = ShareRequest()
        for ((ok, grant) in listOf(false to false, false to true, true to false)) {
            assertTrue(gate.begin("skydive", true, "private"))
            assertNull(gate.finish("skydive", ok, grant))
            assertNull(gate.finish("skydive", true, true))
        }
    }

    @Test
    fun authorizedResultIsSingleUseAndProviderBound() {
        val gate = ShareRequest()
        assertTrue(gate.begin("skydive", false, "task"))
        assertFalse(gate.begin("other", true, "new"))
        assertNull(gate.finish("other", true, true))
        assertTrue(gate.begin("skydive", false, "task"))
        assertEquals(ShareRequest.Start("skydive", false, "task"), gate.finish("skydive", true, true))
        assertNull(gate.finish("skydive", true, true))
    }
}
