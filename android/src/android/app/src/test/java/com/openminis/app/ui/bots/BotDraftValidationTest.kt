package com.openminis.app.ui.bots

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BotDraftValidationTest {
    @Test
    fun `empty draft cannot start BotLab`() {
        val draft = BotDraft(
            name = "",
            iconKey = "smart_toy",
            description = "",
            systemPrompt = "",
            modelEntryId = null,
            providerInstanceId = null,
            mcpIds = emptySet(),
        )

        assertFalse(draft.canStartLab())
    }

    @Test
    fun `draft without model or provider cannot start BotLab`() {
        val draft = BotDraft(
            name = "مساعد",
            iconKey = "smart_toy",
            description = "اختبار",
            systemPrompt = "أجب باختصار",
            modelEntryId = null,
            providerInstanceId = null,
            mcpIds = emptySet(),
        )

        assertFalse(draft.canStartLab())
    }

    @Test
    fun `complete draft can start BotLab`() {
        val draft = BotDraft(
            name = "مساعد",
            iconKey = "smart_toy",
            description = "اختبار",
            systemPrompt = "أجب باختصار",
            modelEntryId = "model-1",
            providerInstanceId = "provider-1",
            mcpIds = emptySet(),
        )

        assertTrue(draft.canStartLab())
    }
}
