package io.github.nanomuse.multiagent

import com.openminis.app.data.db.BotEntity
import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.ModelEntry
import com.openminis.app.data.model.ProviderConfig
import com.openminis.app.data.model.ProviderCredential
import com.openminis.app.data.model.ProviderInstance
import com.openminis.app.data.model.ProviderType
import com.openminis.app.multiagent.ui.TeamProviderBindingFailure
import com.openminis.app.multiagent.ui.resolveTeamProviderBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TeamProviderBindingTest {
    private val model = ModelEntry("provider-1", LLMModel("test-model", "Test", "OpenAI"), uuid = "model-1")
    private val enabled = ProviderInstance("provider-1", "Test provider", ProviderType.openAI, ProviderCredential.apiKey)
    private val bot = BotEntity("bot-1", "Bot", "smart_toy", "", "prompt", "model-1", "provider-1", 1L, 1L)

    @Test fun `missing model is distinguished`() {
        val result = resolveTeamProviderBinding(bot, ProviderConfig(instances = mutableListOf(enabled)))
        assertEquals(TeamProviderBindingFailure.MODEL_MISSING, failure(result))
    }

    @Test fun `missing provider is distinguished`() {
        val config = ProviderConfig(modelEntries = mutableListOf(model))
        assertEquals(TeamProviderBindingFailure.PROVIDER_MISSING, failure(resolveTeamProviderBinding(bot, config)))
    }

    @Test fun `disabled provider is distinguished`() {
        val disabled = enabled.copy(isEnabled = false)
        val config = ProviderConfig(instances = mutableListOf(disabled), modelEntries = mutableListOf(model))
        assertEquals(TeamProviderBindingFailure.PROVIDER_DISABLED, failure(resolveTeamProviderBinding(bot, config)))
    }

    @Test fun `bot provider mismatch including legacy blank binding is distinguished`() {
        val config = ProviderConfig(instances = mutableListOf(enabled), modelEntries = mutableListOf(model))
        assertEquals(TeamProviderBindingFailure.PROVIDER_MISMATCH, failure(resolveTeamProviderBinding(bot.copy(providerInstanceId = "provider-2"), config)))
        assertEquals(TeamProviderBindingFailure.PROVIDER_MISMATCH, failure(resolveTeamProviderBinding(bot.copy(providerInstanceId = ""), config)))
    }

    @Test fun `valid binding returns model and provider from same snapshot`() {
        val config = ProviderConfig(instances = mutableListOf(enabled), modelEntries = mutableListOf(model))
        val binding = resolveTeamProviderBinding(bot, config).getOrThrow()
        assertEquals(model.id, binding.modelEntry.id)
        assertEquals(enabled.id, binding.providerInstance.id)
        assertTrue(binding.providerInstance.isEnabled)
    }

    private fun failure(result: Result<*>): TeamProviderBindingFailure? =
        (result.exceptionOrNull() as? com.openminis.app.multiagent.ui.TeamProviderBindingException)?.failure
}
