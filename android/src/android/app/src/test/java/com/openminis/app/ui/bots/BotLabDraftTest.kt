package com.openminis.app.ui.bots

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BotLabDraftTest {
    @Test
    fun `empty name or model cannot start lab`() {
        val valid = BotDraft(
            name = "صقر",
            iconKey = "smart_toy",
            description = "",
            systemPrompt = "أجب باختصار",
            modelEntryId = "model-1",
            providerInstanceId = "provider-1",
            mcpIds = emptySet(),
        )
        assertTrue(valid.canStartLab())
        assertFalse(valid.copy(name = "   ").canStartLab())
        assertFalse(valid.copy(modelEntryId = null).canStartLab())
        assertFalse(valid.copy(providerInstanceId = "").canStartLab())
    }
}
