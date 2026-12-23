package io.github.nanomuse.multiagent

import com.openminis.app.multiagent.orchestration.isSimpleTeamGreeting
import com.openminis.app.multiagent.orchestration.TeamPreset
import com.openminis.app.multiagent.ui.sharePayload
import com.openminis.app.ui.bots.labIdentityPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchRegressionTest {
    @Test fun colloquialGreetingsUseTheSingleCaptainPath() {
        listOf("كيفكن", "كيفكم", "كيفك", "شلونكم", "شلونك", "اخباركم", "أخباركم", "مساء الخير", "صباح الخير").forEach {
            assertTrue(it, isSimpleTeamGreeting(it))
        }
    }

    @Test fun sharePayloadIsNonEmptyAndUtf8Bounded() {
        assertEquals("", sharePayload("   "))
        val payload = sharePayload("مرحبا ".repeat(30_000), 100_000)
        assertTrue(payload.isNotBlank())
        assertTrue(payload.toByteArray(Charsets.UTF_8).size <= 100_000)
    }

    @Test fun labPromptUsesDraftNameInsteadOfGenericBotLabel() {
        assertTrue(labIdentityPrompt("صقر", "تجريبي").contains("صقر"))
        assertTrue(labIdentityPrompt("صقر", "تجريبي").contains("تجريبي"))
    }

    @Test fun grokRoleDescriptionsAreDistinct() {
        assertEquals(4, TeamPreset.roleDescriptions.distinct().size)
    }
}
