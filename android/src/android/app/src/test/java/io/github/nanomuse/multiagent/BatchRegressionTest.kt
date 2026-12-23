package io.github.nanomuse.multiagent

import com.openminis.app.multiagent.orchestration.isSimpleTeamGreeting
import com.openminis.app.multiagent.orchestration.isSimpleTeamRosterQuestion
import com.openminis.app.multiagent.orchestration.TeamPreset
import com.openminis.app.multiagent.ui.sharePayload
import com.openminis.app.multiagent.ui.teamVisibleMessages
import com.openminis.app.multiagent.ui.isolateTeamHandles
import com.openminis.app.ui.bots.labIdentityPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchRegressionTest {
    @Test fun colloquialGreetingsUseTheSingleCaptainPath() {
        listOf("كيفكن", "كيفكم", "كيفك", "شلونكم", "شلونك", "اخباركم", "أخباركم", "مساء الخير", "صباح الخير", "يسلمو", "تمام").forEach {
            assertTrue(it, isSimpleTeamGreeting(it))
        }
        assertTrue(isSimpleTeamRosterQuestion("كيفك مين معي"))
        assertTrue(isSimpleTeamRosterQuestion("مرحبا مين بالفريق"))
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

    @Test fun safetyNetKeepsUserAndLastAgentReplyAfterCompletedDraft() {
        val user = com.openminis.app.multiagent.db.TeamMessageEntity("u", "s", "t", "USER", null, "[]", "USER_PROMPT", "السؤال", null, false, 0, 0, null, 0, 0, null, null, "SENT", 1)
        val draft = user.copy(id = "a", senderType = "AGENT", senderBotId = "coder", messageKind = "DRAFT", content = "آخر رد")
        assertEquals(listOf("u", "a"), teamVisibleMessages(listOf(user, draft), terminal = true).map { it.id })
    }

    @Test fun handlePresentationKeepsAtSignOnTheLeft() {
        assertTrue(isolateTeamHandles("الناقد @critic").contains("@critic"))
    }
}
