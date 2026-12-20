package io.github.nanomuse.hands

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HandsVoiceVisionPolicyTest {
    @Test
    fun telegramChannelWithUnlabelledRowsEscalatesToVision() {
        val tree = "Visible interactive elements:\n- Search: search [clickable] @ 500,80\n- FrameLayout: control [clickable] @ 500,400"
        assertTrue(HandsVoiceVisionPolicy.shouldAttachScreenshot("org.telegram.messenger", "فوت على قناة مجال", tree))
    }

    @Test
    fun sparseUnnamedMessagingRowsEscalateAcrossSupportedApps() {
        val tree = "Visible interactive elements:\n- FrameLayout: control [clickable] @ 500,200\n- LinearLayout: control [clickable] @ 500,400"
        assertTrue(HandsVoiceVisionPolicy.shouldAttachScreenshot("com.whatsapp", "افتح محادثة أبو حسون", tree))
    }

    @Test
    fun missingTargetWithSearchControlEscalatesButFocusedEditorDoesNot() {
        val searchTree = "Visible interactive elements:\n- Button: Search [clickable] @ 500,80\n- TextView: Chats [clickable] @ 500,200"
        assertTrue(HandsVoiceVisionPolicy.shouldAttachScreenshot("com.whatsapp", "ابعت مرحبا لأبو حسون", searchTree))

        val focusedTree = "Visible interactive elements:\n- EditText: Message [editable,focused] @ 500,900"
        assertFalse(HandsVoiceVisionPolicy.shouldAttachScreenshot("com.whatsapp", "ابعت مرحبا لأبو حسون", focusedTree))
    }

    @Test
    fun visibleTargetAndUnrelatedAppsDoNotEscalate() {
        val tree = "Visible interactive elements:\n- TextView: قناة مجال [clickable] @ 500,400"
        assertFalse(HandsVoiceVisionPolicy.shouldAttachScreenshot("org.telegram.messenger", "فوت على قناة مجال", tree))
        assertFalse(HandsVoiceVisionPolicy.shouldAttachScreenshot("com.google.android.youtube", "افتح قناة مجال", tree))
        assertFalse(HandsVoiceVisionPolicy.shouldAttachScreenshot("org.telegram.messenger", "افتح الإعدادات", tree))
    }

    @Test
    fun imageSizeUsesMaxEdgeAndPreservesAspectRatio() {
        assertEquals(324 to 720, HandsVisionImage.scaledSize(1080, 2400))
        assertEquals(720 to 324, HandsVisionImage.scaledSize(2400, 1080))
        assertEquals(400 to 720, HandsVisionImage.scaledSize(500, 900))
        assertEquals(50, HandsVisionImage.JPEG_QUALITY)
        assertEquals(720, HandsVisionImage.MAX_EDGE)
    }

    @Test
    fun voicePromptSharesHandsRulesAndAddsLiveAppContextAndTools() {
        val voice = HandsPrompt.voiceSystem("send hello", "nanoMuse", "English", "WhatsApp: com.whatsapp", "com.whatsapp", "WhatsApp")
        val imagePrompt = HandsPrompt.system("send hello", emptyList(), "nanoMuse", "English", "com.whatsapp", "WhatsApp")
        assertTrue(voice.contains("accessibility tree first"))
        assertTrue(voice.contains("If it is already focused, do not tap it again"))
        assertTrue(voice.contains("swipe it down"))
        assertTrue(voice.contains("Do not tap its video surface"))
        assertTrue(voice.contains("Home only when the user explicitly asks"))
        assertFalse(voice.contains("there is no accessibility tree"))
        assertTrue(voice.contains("open_settings"))
        assertTrue(voice.contains("copy_text"))
        assertTrue(voice.contains("never tap the final Clear all data control"))
        assertTrue(voice.contains("Current app label: WhatsApp"))
        assertTrue(voice.contains("Current app package: com.whatsapp"))
        assertTrue(imagePrompt.contains("Current app label: WhatsApp"))
        assertTrue(imagePrompt.contains("Current app package: com.whatsapp"))
        assertTrue(voice.contains("goal_status infeasible"))
        assertTrue(voice.contains("visible phrase") && voice.contains("\"evidence\""))
        assertTrue(voice.contains("Do not retry or work around it"))
        assertTrue(voice.contains("\"start_coordinate\":[x,y],\"end_coordinate\":[x,y]"))
        assertFalse(voice.contains("start_x"))
        val swipe = HandsAction.parseVoiceBatch("""{"actions":[{"action_type":"swipe","start_coordinate":[100,400],"end_coordinate":[100,700]}]}""")
        assertTrue(swipe.actions.single() is HandsAction.Swipe)
        assertTrue(voice.contains("If refused, finish with goal_status infeasible"))
        assertTrue(voice.contains("Verify any change on the next screenshot"))
        assertTrue(voice.length > imagePrompt.length)
        assertEquals(1, Regex("Installed apps").findAll(voice).count())
    }

    @Test
    fun visionReplanningDropsQueuedActionsAndKeepsFullTreeFingerprint() {
        val operator = File("src/main/java/io/github/nanomuse/hands/HandsOperator.kt").readText()
        assertTrue(operator.contains("parsed.needVision"))
        assertTrue(operator.contains("queued actions discarded"))
        assertTrue(operator.contains("queuedVoiceActions.clear()"))
        assertTrue(operator.contains("queuedBatchFingerprint = voiceElements"))
        assertTrue(operator.contains("it.take(MAX_VOICE_TREE_CHARS)"))
    }
}
