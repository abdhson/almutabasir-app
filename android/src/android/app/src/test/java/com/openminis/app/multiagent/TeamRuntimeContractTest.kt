package com.openminis.app.multiagent

import com.openminis.app.multiagent.model.MessageKind
import com.openminis.app.multiagent.model.TeamEnvelope
import com.openminis.app.multiagent.orchestration.hasSuccessfulTeamResponse
import com.openminis.app.multiagent.orchestration.TeamPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TeamRuntimeContractTest {
    @Test
    fun `empty or error-only team responses are not successful`() {
        assertFalse(hasSuccessfulTeamResponse(emptyList()))
        assertFalse(hasSuccessfulTeamResponse(listOf(TeamEnvelope(MessageKind.ERROR, "", "فشل"))))
        assertTrue(hasSuccessfulTeamResponse(listOf(TeamEnvelope(MessageKind.FINAL, "ok", "تم"))))
    }

    @Test
    fun `grok preset accepts the active model and never selects an unrelated first model`() {
        assertEquals("gemini", TeamPreset.chooseActiveModelEntryId("gemini", listOf("qwen", "gemini")))
        assertEquals(null, TeamPreset.chooseActiveModelEntryId(null, listOf("qwen", "gemini")))
        assertEquals(null, TeamPreset.chooseActiveModelEntryId("deleted", listOf("qwen", "gemini")))
    }
}
