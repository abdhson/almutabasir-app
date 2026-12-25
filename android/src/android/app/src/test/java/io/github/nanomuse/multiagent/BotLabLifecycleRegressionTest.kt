package io.github.nanomuse.multiagent

import com.openminis.app.ui.bots.BotLabSessionCleanup
import com.openminis.app.ui.bots.BotDraft
import com.openminis.app.ui.bots.canStartLab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BotLabLifecycleRegressionTest {
    @Test fun `unsaved Saqr with empty description and selected Gemini can enter lab`() {
        val draft = BotDraft("صقر", "smart_toy", "", "تجريبي", "gemini-3.1-flash-lite", "provider-instance", emptySet())
        assertTrue(draft.canStartLab())
        assertFalse(draft.copy(modelEntryId = null).canStartLab())
    }

    @Test fun `null effect disposal after session creation does not delete the new parent row`() {
        var currentSessionId: String? = null
        val parents = mutableSetOf<String>()
        val deleted = mutableListOf<String>()
        val initialEffect = BotLabSessionCleanup(currentSessionId, {}, { deleted += it; parents -= it })

        currentSessionId = "__lab__saqr"
        parents += currentSessionId
        // Compose disposes the old null-keyed effect after assigning the new state.
        initialEffect.dispose()
        assertTrue("messages.session_id still has its parent before sending مرحبا", currentSessionId in parents)
        assertTrue(deleted.isEmpty())
    }

    @Test fun `lab exit cancels only its captured stream before deleting only its own session`() {
        var currentSessionId = "__lab__old"
        val events = mutableListOf<String>()
        val effect = BotLabSessionCleanup(currentSessionId, { events += "cancel" }, { events += "delete:$it" })
        currentSessionId = "__lab__new"
        effect.dispose()
        effect.dispose()
        assertEquals(listOf("cancel", "delete:__lab__old"), events)
        assertFalse(events.contains("delete:$currentSessionId"))
    }
}
