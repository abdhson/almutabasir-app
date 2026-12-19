package io.github.nanomuse.hands

import com.openminis.app.data.model.LLMError
import com.openminis.app.speech.RecognitionError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class SkydiveVoiceTest {
    // ── AI-first routing: every complete sentence is a Hands task ───────────

    @Test fun `AI-first routes colloquial navigation and send sentences to Hands`() {
        listOf(
            "اطلع على واتس",
            "رجّعني",
            "افتح واتساب",
            "ارفع الصوت",
            "ابعت مرحبا لأبو حسون",
            "افتح واتساب وابعت مرحبا لأبو حسون",
            "open WhatsApp and type hello",
            "دورلي على مطعم قريب",
        ).forEach { phrase ->
            assertEquals(phrase, SkydiveVoiceController.VoiceCommandRoute.HANDS_TASK,
                SkydiveVoiceController.planVoiceCommand(phrase, taskInFlight = false).route)
            assertEquals(phrase, SkydiveVoiceController.VoiceCommandRoute.PREEMPT_HANDS,
                SkydiveVoiceController.planVoiceCommand(phrase, taskInFlight = true).route)
        }
        // Only four routes exist: no local fast path anymore.
        assertEquals(4, SkydiveVoiceController.VoiceCommandRoute.entries.size)
    }

    @Test fun `only explicit stop phrases stay off the model`() {
        listOf("وقف", "وقف المهمة", "توقف", "إلغاء", "cancel").forEach { phrase ->
            val plan = SkydiveVoiceController.planVoiceCommand(phrase, taskInFlight = true)
            assertEquals(phrase, SkydiveVoiceController.VoiceCommandRoute.STOP_TASK, plan.route)
            assertTrue(plan.keepsSession && plan.keepsCapsule && plan.rearmsMicrophone)
        }
        listOf("أنهي الجلسة", "سكّر Skydive", "أوقف الاستماع").forEach { phrase ->
            val plan = SkydiveVoiceController.planVoiceCommand(phrase, taskInFlight = true)
            assertEquals(phrase, SkydiveVoiceController.VoiceCommandRoute.END_SESSION, plan.route)
            assertFalse(plan.keepsSession || plan.keepsCapsule || plan.rearmsMicrophone)
        }
        // "لا تبعت" while not in a task is an ordinary sentence for the agent.
        assertEquals(SkydiveVoiceController.VoiceCommandRoute.HANDS_TASK,
            SkydiveVoiceController.planVoiceCommand("اكتب رسالة في واتساب", taskInFlight = false).route)
    }

    @Test fun `Arabic normalization keeps speech natural for the model`() {
        assertEquals("افتح واتساب", SkydiveVoiceController.normalizedUtterance("إِفْتَح واتساب"))
        assertTrue(SkydiveVoiceController.shouldAcceptVoiceTask("افتح واتساب", false, null, 0L, 1_000L))
        assertFalse(SkydiveVoiceController.shouldAcceptVoiceTask("افتح واتساب", true, null, 0L, 1_000L))
        assertFalse(SkydiveVoiceController.shouldAcceptVoiceTask("افتح واتساب", false, "افتح واتساب", 1_000L, 2_000L))
    }

    @Test fun `WhatsApp aliases resolve official and business packages`() {
        val packages = HandsApps.alias("واتساب")
        assertTrue(packages.orEmpty().contains("com.whatsapp"))
        assertTrue(packages.orEmpty().contains("com.whatsapp.w4b"))
        assertEquals(packages, HandsApps.alias("whatsapp"))
    }

    // ── Partials: warm-up and stop only, never dispatch ─────────────────────

    @Test fun `partial transcripts never dispatch only stop interrupts`() {
        listOf("افتح واتساب", "ابعث مرحبا لأبو حسون", "وشغل يوتيوب").forEach { phrase ->
            val decision = SkydiveVoiceController.partialVoiceDecision(phrase)
            assertTrue(phrase, decision == SkydiveVoiceController.PartialVoiceDecision.SILENCE_DISPATCH ||
                decision == SkydiveVoiceController.PartialVoiceDecision.HOLD_FOR_FINAL)
        }
        listOf("وقف", "توقف", "إيقاف", "اسكت", "خلاص").forEach { phrase ->
            assertEquals(phrase, SkydiveVoiceController.PartialVoiceDecision.INTERRUPT_NOW,
                SkydiveVoiceController.partialVoiceDecision(phrase))
        }
        // A partial only warms up; the final-result handler is never called from the partial path.
        val src = File("src/main/java/io/github/nanomuse/hands/SkydiveVoice.kt").readText()
        val partial = src.substringAfter("onPartial = { text ->").substringBefore("onError = {")
        assertFalse(partial.contains("handleRecognizedUtterance"))
        assertFalse(partial.contains("launchUtterance"))
        assertTrue(partial.contains("warmUp()"))
    }

    @Test fun `smart end-of-turn holds connector phrases at 600 to 750 ms`() {
        assertTrue(SkydiveVoiceController.PARTIAL_SILENCE_HOLD_MS in 600L..750L)
        assertEquals(1_000, SkydiveVoiceController.boundedSilenceTimeoutMs(1_000))
        assertEquals(700, SkydiveVoiceController.boundedSilenceTimeoutMs(10))
        listOf("افتح واتساب و", "افتح واتساب وابعت مرحبا", "افتح واتساب وأرسل مرحبا", "روح واتساب وبعدين",
            "روح واتساب وارجع", "روح واتساب وابحث", "افتح واتساب ثم", "افتح واتساب وافتح", "وشغل يوتيوب")
            .forEach { phrase -> assertTrue(phrase, SkydiveVoiceController.hasConnectorWords(phrase)) }
        assertFalse(SkydiveVoiceController.hasConnectorWords("افتح واتساب"))
    }

    // ── Errors: silence and NO_MATCH are quiet ──────────────────────────────

    @Test fun `first NO_MATCH and empty transcription are silent and only five real failures show`() {
        assertTrue(SkydiveVoiceController.isTransientVoiceError(RecognitionError.NO_MATCH))
        assertTrue(SkydiveVoiceController.isTransientVoiceError(RecognitionError.TRANSCRIPTION_FAILED))
        assertTrue(SkydiveVoiceController.isTransientVoiceError(null))
        assertEquals(5, SkydiveVoiceController.VOICE_ERRORS_BEFORE_NOTICE)
        val src = File("src/main/java/io/github/nanomuse/hands/SkydiveVoice.kt").readText()
        assertFalse("the removed hint must not come back", src.contains("قل أمراً جديداً"))
    }

    // ── Barge-in epoch: stale work never reaches the screen ────────────────

    @Test fun `barge-in epoch rejects an older plan before any dispatch`() {
        val epoch = HandsEpoch.next()
        assertTrue(HandsEpoch.isCurrent(epoch))
        val newer = HandsEpoch.next()
        assertFalse(HandsEpoch.isCurrent(epoch))
        assertTrue(HandsEpoch.isCurrent(newer))

        // A simulated old turn: the WhatsApp batch and typed text are captured with `epoch`.
        val pendingSend = AtomicBoolean(true)
        val dispatched = mutableListOf<String>()
        fun tryDispatch(action: String) {
            if (!HandsEpoch.isCurrent(epoch)) { pendingSend.set(false); return }
            dispatched += action
        }
        HandsEpoch.next() // the person says something new
        tryDispatch("tap:أبو حسون")
        tryDispatch("input_text:مرحبا")
        tryDispatch("enter")
        assertTrue(dispatched.isEmpty())
        assertFalse(pendingSend.get())
        assertTrue(newer <= HandsEpoch.current())
    }

    @Test fun `stale results and status lines carry the epoch`() {
        val src = File("src/main/java/io/github/nanomuse/hands/HandsOperator.kt").readText()
        assertTrue(src.contains("HandsEpoch.isCurrent(taskEpoch)"))
        assertTrue(src.contains("taskEpoch = HandsEpoch.current()"))
        // Never inject speech into an EditText: the voice path only types model-planned InputText.
        val voice = File("src/main/java/io/github/nanomuse/hands/SkydiveVoice.kt").readText()
        assertFalse(voice.contains("setText("))
        assertFalse(voice.contains("InputConnection"))
    }

    // ── Streaming batch: complete JSON only ─────────────────────────────────

    @Test fun `streaming batch dispatches only a complete JSON and keeps 1 to 4 actions`() {
        val partials = listOf(
            """{""",
            """{"actions":[{"action_type":"launch_app","app_name":"com.whatsapp"}]""",
            """{"actions":[{"action_type":"click","x":100,"y":200},""",
        )
        partials.forEach { assertFalse(it, HandsAction.hasCompleteVoiceJson(it)) }
        val complete = """{"actions":[{"action_type":"launch_app","app_name":"com.whatsapp"},{"action_type":"input_text","text":"مرحبا"}]}"""
        assertTrue(HandsAction.hasCompleteVoiceJson(complete))
        assertEquals(2, HandsAction.parseVoiceBatch(complete).actions.size)
        val five = (1..5).joinToString(",") { """{"action_type":"click","x":$it,"y":10}""" }
        assertFalse(HandsAction.hasCompleteVoiceJson("""{"actions":[$five]}"""))
        // need_vision asks for a screenshot with the same reply.
        assertTrue(HandsAction.parseVoiceBatch("""{"need_vision":true,"actions":[{"action_type":"click","x":1,"y":2}]}""").needVision)
    }

    // ── Loop detection: same tree twice, vision, then a real stop ───────────

    @Test fun `loop detection counts two identical trees escalates to vision then stops`() {
        var visionTries = 0
        var streak = 0
        var last = ""
        fun afterAction(tree: String): String {
            val unchanged = tree.isNotBlank() && tree == last
            last = tree
            streak = if (unchanged) streak + 1 else 0
            if (!unchanged || streak < 1) return "continue"
            if (visionTries < 2) { visionTries++; streak = 0; return "vision" }
            if (streak >= 3) return "stop"
            return "continue"
        }
        val tree = "- role: button @ 100,200"
        assertEquals("continue", afterAction(tree))
        assertEquals("vision", afterAction(tree))      // 2nd identical tree in a row
        assertEquals("vision", afterAction(tree))      // still identical: second vision try
        assertEquals("continue", afterAction(tree))    // vision spent
        assertEquals("continue", afterAction(tree))    // three in a row only after vision is spent
        assertEquals("stop", afterAction(tree))        // real reason, no more vision
        assertEquals(2, visionTries)
        // A changed screen resets everything.
        assertEquals("continue", afterAction("""- role: text @ 1,1"""))
        assertEquals(0, streak)
        val op = File("src/main/java/io/github/nanomuse/hands/HandsOperator.kt").readText()
        assertTrue(op.contains("MAX_VOICE_VISION_TRIES = 2"))
        assertTrue(op.contains("modelErrors >= 3"))
        assertTrue(op.contains("\"Vision\" else \"UI\""))
    }

    // ── Status line ─────────────────────────────────────────────────────────

    @Test fun `status line shows step route and timings`() {
        val line = SkydiveVoiceController.voiceStatusLine(3, "UI", 480L, 110L, "افتح واتساب")
        assertEquals("خطوة 3 · UI · AI 480ms · UI 110ms · افتح واتساب", line)
        assertTrue(SkydiveVoiceController.voiceStatusLine(0, "Vision", null, null, "").startsWith("خطوة 1 · Vision"))
    }

    // ── Rate limit (unchanged, VPS only, no tight caps) ────────────────────

    @Test fun `Hands rate limit waits the server delay once and skips permanent quota`() {
        assertEquals(1, HANDS_RATE_LIMIT_MAX_RETRIES)
        assertEquals(12_000L, handsRateLimitDelayMillis(LLMError.RateLimited(retryAfterS = 12), 0))
        assertEquals(121_000L, handsRateLimitDelayMillis(LLMError.RateLimited(retryAfterS = 121), 0))
        assertEquals(2_000L, handsRateLimitDelayMillis(LLMError.RateLimited(), 0))
        assertNull(handsRateLimitDelayMillis(LLMError.RateLimited(isPermanentQuota = true), 0))
    }

    // ── No redirects: every model/auth call stays on the VPS ────────────────

    @Test fun `models and auth stay on the VPS host without redirects`() {
        val src = File("src/main/java/io/github/nanomuse/hands/SkydiveVoice.kt").readText()
        assertFalse(src.contains("followRedirects(true)", ignoreCase = true))
        assertFalse(src.contains("almutabasir.duckdns.org") && src.contains("http://"))
        val tree = File("src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { it.readText().contains("followRedirects", ignoreCase = true) }
            .joinToString("\n") { it.readText() }
        assertFalse(tree.contains("followRedirects(true)", ignoreCase = true))
    }
}
