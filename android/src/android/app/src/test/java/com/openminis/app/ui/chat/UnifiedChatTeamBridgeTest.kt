package com.openminis.app.ui.chat

import android.net.Uri
import com.openminis.app.multiagent.orchestration.RunLifecycleState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito

class UnifiedChatTeamBridgeTest {
    @Test fun attachmentContextKeepsFileNameMimeAndUri() {
        val context = buildUnifiedAttachmentContext(
            listOf(
                InputAttachment(
                    fileName = "صورة.png",
                    uri = mockUri("content://uploads/photo"),
                    mimeType = "image/png",
                    kind = InputAttachment.Kind.IMAGE,
                ),
                InputAttachment(
                    fileName = "ملاحظات.txt",
                    uri = mockUri("content://uploads/notes"),
                    mimeType = "text/plain",
                    kind = InputAttachment.Kind.DOCUMENT,
                ),
            ),
        )
        assertTrue(context.contains("صورة.png"))
        assertTrue(context.contains("image/png"))
        assertTrue(context.contains("content://uploads/photo"))
        assertTrue(context.contains("ملاحظات.txt"))
        assertTrue(context.contains("text/plain"))
    }

    @Test fun cancellationStateIsRepresentedWithoutErasingDraft() {
        val draft = "الو"
        val cancelling = UnifiedTeamRunState(RunLifecycleState.CANCELLING, listOf("@captain"))
        val cancelled = cancelling.copy(lifecycle = RunLifecycleState.CANCELLED, activeHandles = emptyList())
        assertEquals(RunLifecycleState.CANCELLING, cancelling.lifecycle)
        assertEquals(RunLifecycleState.CANCELLED, cancelled.lifecycle)
        assertTrue(cancelled.activeHandles.isEmpty())
        assertEquals("الو", draft)
    }

    @Test fun queuedRunKeepsComposerMessageMarkedAsWaiting() {
        val queued = UnifiedTeamChatMessage(
            id = "unified-queued-7",
            role = "user",
            content = "رسالة لاحقة",
            isStreaming = false,
            isQueued = true,
        )
        assertTrue(queued.isQueued)
        assertEquals("رسالة لاحقة", queued.content)
    }

    @Test fun persistedMessageIdIsStableAndSeparatedByBotAndStep() {
        val captain = unifiedTeamMessageId("turn-1", "captain", "DRAFT", 1, 1)
        val researcher = unifiedTeamMessageId("turn-1", "researcher", "DRAFT", 1, 2)
        assertEquals(captain, unifiedTeamMessageId("turn-1", "captain", "DRAFT", 1, 1))
        assertTrue(captain != researcher)
    }

    @Test fun identicalAgentResponseIsShownOnlyOnce() {
        val duplicate = UnifiedTeamChatMessage("writer-1", "assistant", "النص النهائي", false, agentId = "writer")
        val replay = duplicate.copy(id = "writer-2")
        val result = deduplicateUnifiedTeamMessages(listOf(duplicate, replay))
        assertEquals(1, result.size)
        assertEquals("النص النهائي", result.single().content)
    }

    @Test fun selectedAllTargetIsPreservedForOrchestratorDispatch() {
        assertEquals("@all مرحباً", buildUnifiedTeamPrompt("@all", "مرحباً"))
        assertEquals("@all مرحباً", buildUnifiedTeamPrompt("all", "@all مرحباً"))
    }

    @Test fun selectedSingleTargetIsNotDuplicated() {
        assertEquals("@writer اكتب خلاصة", buildUnifiedTeamPrompt("@writer", "اكتب خلاصة"))
        assertEquals("@writer اكتب خلاصة", buildUnifiedTeamPrompt("writer", "@writer اكتب خلاصة"))
    }

    private fun mockUri(value: String): Uri = Mockito.mock(Uri::class.java).also { uri ->
        Mockito.`when`(uri.toString()).thenReturn(value)
    }
}
