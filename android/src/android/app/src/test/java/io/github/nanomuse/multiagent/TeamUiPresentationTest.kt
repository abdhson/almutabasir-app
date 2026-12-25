package io.github.nanomuse.multiagent

import com.openminis.app.multiagent.model.MessageKind
import com.openminis.app.multiagent.model.OrchestrationMode
import com.openminis.app.multiagent.db.TeamMessageEntity
import com.openminis.app.multiagent.model.TeamMessageStatus
import com.openminis.app.multiagent.model.TeamSessionStatus
import com.openminis.app.multiagent.ui.TeamRoomActions
import com.openminis.app.multiagent.ui.applyTeamModelChoice
import com.openminis.app.multiagent.ui.isolateTeamHandles
import com.openminis.app.multiagent.ui.isolateTeamMessageText
import com.openminis.app.multiagent.ui.teamBotDisplayName
import com.openminis.app.multiagent.ui.teamHandleInputDisplay
import com.openminis.app.multiagent.ui.teamMentionHandles
import com.openminis.app.multiagent.ui.teamMentionSuggestions
import com.openminis.app.multiagent.ui.teamMessageKindLabel
import com.openminis.app.multiagent.ui.teamMessageStatusLabel
import com.openminis.app.multiagent.ui.teamModeLabel
import com.openminis.app.multiagent.ui.teamModelDisplayName
import com.openminis.app.multiagent.ui.teamRoomActions
import com.openminis.app.multiagent.ui.teamRoleDescriptionForDisplay
import com.openminis.app.multiagent.ui.teamSessionStatusLabel
import com.openminis.app.multiagent.ui.teamSessionHeaderTitle
import com.openminis.app.multiagent.ui.teamStageLabel
import com.openminis.app.multiagent.ui.teamTokenSummary
import com.openminis.app.multiagent.ui.teamTotalSteps
import com.openminis.app.multiagent.ui.teamVisibleMessages
import com.openminis.app.multiagent.ui.wasNearBottomBeforeAppend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TeamUiPresentationTest {
    private val uuid = "32de5561-b55a-4c09-82b5-821ead2b3101"
    private val arabic = Regex("[\\u0600-\\u06FF]")

    @Test fun autoScrollUsesPreviousItemCountBeforeAppend() {
        assertTrue(wasNearBottomBeforeAppend(firstVisibleItemIndex = 8, previousItemCount = 10))
        assertTrue(wasNearBottomBeforeAppend(firstVisibleItemIndex = 9, previousItemCount = 10))
        assertFalse(wasNearBottomBeforeAppend(firstVisibleItemIndex = 7, previousItemCount = 10))
        assertFalse(wasNearBottomBeforeAppend(firstVisibleItemIndex = 0, previousItemCount = 0))
        assertTrue(wasNearBottomBeforeAppend(firstVisibleItemIndex = 5, previousItemCount = 5, threshold = 0))
        assertFalse(wasNearBottomBeforeAppend(firstVisibleItemIndex = 4, previousItemCount = 5, threshold = 0))
    }

    @Test fun idleAllowsNewPromptAndClearButNotRetry() {
        assertEquals(TeamRoomActions(canSend = true, canClear = true), teamRoomActions("IDLE"))
    }

    @Test fun runningAllowsOnlyPauseAndCancel() {
        assertEquals(TeamRoomActions(canPause = true, canCancel = true), teamRoomActions("RUNNING"))
    }

    @Test fun pausedAllowsOnlyResumeAndCancel() {
        assertEquals(TeamRoomActions(canResume = true, canCancel = true), teamRoomActions("PAUSED"))
    }

    @Test fun awaitingApprovalAllowsApprovalAndCancelButNoSecondRun() {
        assertEquals(TeamRoomActions(canCancel = true, canApprove = true), teamRoomActions("AWAITING_APPROVAL"))
    }

    @Test fun failedAndCancelledAllowRetryOrNewPrompt() {
        listOf("FAILED", "CANCELLED", "INTERRUPTED").forEach { status ->
            assertEquals(TeamRoomActions(canSend = true, canRetry = true, canClear = true), teamRoomActions(status))
        }
    }

    @Test fun completedAllowsNewPromptButDoesNotReplaySuccessfulRun() {
        assertEquals(TeamRoomActions(canSend = true, canClear = true), teamRoomActions("COMPLETED"))
    }

    @Test fun loadingAndUnknownStateDoNotEnableRunControls() {
        assertEquals(TeamRoomActions(), teamRoomActions(null))
        assertEquals(TeamRoomActions(), teamRoomActions("unrecognized"))
    }

    @Test fun everySessionStatusHasArabicLabel() {
        TeamSessionStatus.values().forEach { assertTrue(it.name, arabic.containsMatchIn(teamSessionStatusLabel(it.name))) }
        assertTrue(arabic.containsMatchIn(teamSessionStatusLabel(null)))
        assertTrue(arabic.containsMatchIn(teamSessionStatusLabel("future_status")))
    }

    @Test fun everyMessageKindIncludingDraftHasArabicLabel() {
        MessageKind.values().forEach { assertTrue(it.name, arabic.containsMatchIn(teamMessageKindLabel(it.name))) }
        assertEquals("مسودة", teamMessageKindLabel("DRAFT"))
        assertEquals("رسالة وكيل", teamMessageKindLabel("HANDOFF"))
        assertEquals("رسالة", teamMessageKindLabel("new_kind"))
    }

    @Test fun everyMessageStatusHasArabicLabel() {
        TeamMessageStatus.values().forEach { assertTrue(it.name, arabic.containsMatchIn(teamMessageStatusLabel(it.name))) }
    }

    @Test fun legacyGrokRoleDescriptionIsTranslatedForDisplayOnly() {
        assertEquals("دور ضمن فريق Grok", teamRoleDescriptionForDisplay("Grok team role"))
        assertEquals("دور ضمن فريق Grok", teamRoleDescriptionForDisplay("دور ضمن فريق Grok"))
        assertEquals("وصفي المخصص", teamRoleDescriptionForDisplay("وصفي المخصص"))
        assertEquals("", teamRoleDescriptionForDisplay(""))
    }

    @Test fun allModesUseSharedArabicLabelsAndDebateIsUniform() {
        OrchestrationMode.values().forEach { assertTrue(it.name, arabic.containsMatchIn(teamModeLabel(it.name))) }
        assertEquals("نقاش 4 مراحل", teamModeLabel("DEBATE_4PHASE"))
    }

    @Test fun stagesAndTraceEventsNeverLeakRawEnglishIdentifiers() {
        listOf("agent_response", "agent_error", "run_complete", "draft", "critique", "revision", "synthesis", "unknown_event").forEach {
            assertTrue(it, arabic.containsMatchIn(teamStageLabel(it)))
        }
    }

    @Test fun handlesAreIsolatedWithAtSignOnTheLeft() {
        assertEquals("قال \u2066@critic\u2069 راجع \u2066@researcher\u2069", isolateTeamHandles("قال @critic راجع @researcher"))
        assertFalse(isolateTeamHandles("@critic").contains("critic@"))
    }

    @Test fun handleIsolationIsIdempotentAndDoesNotModifyEmailAddresses() {
        val raw = "اسأل @captain أو user@example.com"
        assertEquals(isolateTeamHandles(raw), isolateTeamHandles(isolateTeamHandles(raw)))
        assertTrue(isolateTeamHandles(raw).contains("user@example.com"))
    }

    @Test fun sessionHeaderUsesRoomTitleAndShortensIdentifierFallback() {
        assertEquals("غرفة البحث", teamSessionHeaderTitle("غرفة البحث", "new_1234567890"))
        assertEquals("new_1234", teamSessionHeaderTitle(null, "new_1234567890"))
        assertEquals("جلسة فريق", teamSessionHeaderTitle(" ", " "))
    }

    @Test fun mixedArabicMessageIsolatesMachineTokenWithoutReorderingIt() {
        val text = isolateTeamMessageText("researcher: :ROOM_ALL_CAPTAIN_OK")
        assertEquals("researcher: \u2066:ROOM_ALL_CAPTAIN_OK\u2069", text)
        assertTrue(text.contains(":ROOM_ALL_CAPTAIN_OK"))
    }

    @Test fun inputHandleIsolationPreservesAllCursorOffsetsAndRawText() {
        listOf("", "نص عربي", "@critic", "راجع @critic ثم @captain", "user@example.com", "😀 @critic").forEach { raw ->
            val display = teamHandleInputDisplay(raw)
            assertEquals(isolateTeamHandles(raw), display.text)
            assertEquals(raw.length + 1, display.originalOffsets.size)
            assertEquals(display.text.length + 1, display.transformedOffsets.size)
            assertTrue(display.originalOffsets.zipWithNext().all { (a, b) -> a <= b })
            assertTrue(display.transformedOffsets.zipWithNext().all { (a, b) -> a <= b })
            raw.indices.plus(raw.length).forEach { offset ->
                assertEquals(offset, display.transformedOffsets[display.originalOffsets[offset]])
            }
            assertTrue(display.originalOffsets.all { it in 0..display.text.length })
            assertTrue(display.transformedOffsets.all { it in 0..raw.length })
        }
    }

    @Test fun missingBotNameNeverFallsBackToInternalId() {
        assertEquals("وكيل الفريق", teamBotDisplayName(uuid, emptyMap()))
        assertEquals("وكيل الفريق", teamBotDisplayName(uuid, mapOf(uuid to " ")))
        assertEquals("وكيل الفريق", teamBotDisplayName(uuid, mapOf(uuid to uuid)))
        assertEquals("منسق الفريق", teamBotDisplayName(null, emptyMap(), "منسق الفريق"))
        assertEquals("\u2066@critic\u2069", teamBotDisplayName(uuid, mapOf(uuid to "@critic")))
    }

    @Test fun modelEntryUuidResolvesToFriendlyProviderAndModel() {
        assertEquals("xAI · Grok 4", teamModelDisplayName(uuid, mapOf(uuid to "xAI · Grok 4")))
        assertEquals("نموذج غير معروف", teamModelDisplayName(uuid, emptyMap()))
        assertEquals("نموذج غير محدد", teamModelDisplayName(null, emptyMap()))
    }

    @Test fun legacyMetadataHidesUuidButRetainsUsefulModelName() {
        assertEquals("grok-4", teamModelDisplayName("$uuid::grok-4", emptyMap()))
        assertEquals("Grok 4", teamModelDisplayName("Grok 4", emptyMap()))
        assertEquals("نموذج غير معروف", teamModelDisplayName("{\"entryId\":\"$uuid\"}", emptyMap()))
    }

    @Test fun totalsIncludeLiveInputOutputAndConfiguredBudget() {
        assertEquals("التوكنات: إدخال 120 · إخراج 35 · الإجمالي 155 · الحد الأقصى 40000", teamTokenSummary(120, 35, 40_000))
        assertTrue(teamTokenSummary(null, null, 40_000).contains("الإجمالي 0"))
        assertTrue(teamTokenSummary(-1, -5, 100).contains("إدخال 0 · إخراج 0"))
        assertTrue(teamTokenSummary(Int.MAX_VALUE, Int.MAX_VALUE, 1).contains("الإجمالي 4294967294"))
    }

    @Test fun bulkModelSelectionAppliesToEverySelectedMemberOnly() {
        val choices = mapOf("captain" to "old", "outside" to "leave")
        assertEquals(mapOf("captain" to "new", "critic" to "new", "outside" to "leave"), applyTeamModelChoice(listOf("captain", "critic"), choices, "new"))
        assertEquals(mapOf("captain" to "old", "outside" to "leave"), choices)
    }

    @Test fun individualOverridePreservesOtherMemberChoices() {
        val bulk = applyTeamModelChoice(listOf("captain", "critic"), emptyMap(), "shared")
        assertEquals(mapOf("captain" to "shared", "critic" to "custom"), applyTeamModelChoice(listOf("critic"), bulk, "custom"))
        assertEquals(bulk, applyTeamModelChoice(listOf("critic"), bulk, " "))
        assertEquals(bulk, applyTeamModelChoice(emptyList(), bulk, "new"))
    }

    @Test fun totalStepsIncludesFinalDecisionWithoutImpossibleSevenOfSix() {
        assertEquals(7, teamTotalSteps("DEBATE_4PHASE", memberCount = 3, rounds = 3, maxHops = 6))
        assertEquals(4, teamTotalSteps("PIPELINE_SEQUENTIAL", memberCount = 4, rounds = 3, maxHops = 6))
        assertTrue(teamTotalSteps("GROUP_CHAT_MENTION", 4, 3, 6) >= 1)
    }

    @Test fun completedFallbackFinalReplacesIdenticalDraftInVisibleMessages() {
        val user = TeamMessageEntity("prompt", "session", "turn", "USER", null, "[]", "USER_PROMPT", "Question", null, false, 0, 0, null, 0, 0, null, null, "SENT", 1)
        val draft = TeamMessageEntity("draft", "session", "turn", "AGENT", "captain", "[]", "DRAFT", "Answer", null, false, 1, 1, null, 0, 0, null, null, "SENT", 2)
        val fallback = draft.copy(id = "fallback", messageKind = "FINAL", createdAt = 3)

        val visible = teamVisibleMessages(listOf(user, draft, fallback), terminal = true)

        assertEquals(listOf("prompt", "fallback"), visible.map { it.id })
        assertEquals(listOf("Question", "Answer"), visible.map { it.content })
    }

    @Test fun mentionSuggestionsUseFriendlyHandlesNotMemberUuids() {
        val names = mapOf("one" to "@critic", "two" to "@researcher", "last" to "@writer", "bad" to uuid, "arabic" to "الباحث")
        val handles = teamMentionHandles(listOf("one", "two", "one", "bad", "arabic", "last", "missing"), names)
        assertEquals(listOf("critic", "researcher", "writer"), handles)
        assertEquals(listOf("@writer"), teamMentionSuggestions("@w", handles))
        assertEquals(listOf("@all", "@critic", "@researcher", "@writer"), teamMentionSuggestions("@", handles))
        assertTrue(teamMentionSuggestions("user@mail.com", handles).isEmpty())
        assertTrue(teamMentionSuggestions("@writer next", handles).isEmpty())
    }
}
