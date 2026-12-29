package io.github.nanomuse.hub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HubDeviceIdTest {
    @Test
    fun `stable install id is persisted and reused after a simulated sign out`() {
        var stored: String? = null
        var generated = 0
        val generator = { generated++; "phone-test-install" }
        fun getId() = loadOrCreateStableDeviceId(
            read = { stored },
            write = { stored = it },
            generate = generator,
        )

        val first = getId()
        // Sign-out does not clear the persisted hub identity; the next login gets the same value.
        val afterSignOut = getId()
        assertEquals("phone-test-install", first)
        assertEquals(first, afterSignOut)
        assertEquals(first, stored)
        assertTrue(first.startsWith("phone-"))
        assertEquals(1, generated)
    }
}
