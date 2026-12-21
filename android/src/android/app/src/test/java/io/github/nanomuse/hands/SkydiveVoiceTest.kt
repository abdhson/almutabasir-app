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

    @Test fun `skydive error can be dismissed without stopping the controller`() {
        SkydiveVoiceController.reportStartupError("Invalid API key")
        assertEquals("Invalid API key", SkydiveVoiceController.error.value)
        SkydiveVoiceController.clearError()
        assertEquals("", SkydiveVoiceController.error.value)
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

    @Test fun `end-of-turn protects the specified colloquial connectors`() {
        assertEquals(1_150, SkydiveVoiceController.boundedSilenceTimeoutMs(1_000))
        assertEquals(1_200, SkydiveVoiceController.boundedSilenceTimeoutMs(1_200))
        assertEquals(1_150, SkydiveVoiceController.boundedSilenceTimeoutMs(10))
        assertEquals(2_500, SkydiveVoiceController.boundedSilenceTimeoutMs(5_000))
        listOf(
            "افتح واتساب و", "افتح واتساب وابعت مرحبا", "افتح واتساب وأرسل مرحبا", "روح واتساب وبعدين",
            "روح واتساب وارجع", "روح واتساب وابحث", "روح يوتيوب وبحث", "افتح يوتيوب وسوي بحث",
            "افتح يوتيوب ودور على الموسيقى", "افتح يوتيوب وشوف النتائج", "افتح يوتيوب واكتب موسيقى",
            "افتح يوتيوب وحط موسيقى", "افتح يوتيوب واعمل بحث", "افتح يوتيوب وكمان ابحث",
            "افتح واتساب وقول مرحبا", "افتح واتساب وابعت مرحبا", "افتح واتساب ثم افتح يوتيوب",
            "افتح يوتيوب وأرسل الرابط", "افتح واتساب وافتح", "وشغل يوتيوب",
            "افتح القناة الموجودة بـ", "افتح يوتيوب على", "ابحث عن", "روح على القناة في", "افتح الصفحة الـ",
        )
            .forEach { phrase -> assertTrue(phrase, SkydiveVoiceController.hasConnectorWords(phrase)) }
        assertFalse(SkydiveVoiceController.hasConnectorWords("افتح واتساب"))
        val engine = File("src/main/java/com/openminis/app/speech/SystemSpeechRecognitionEngine.kt").readText()
        assertTrue(engine.contains("skydiveSilenceTimeoutMs: Int = 1_200"))
        assertTrue(engine.contains("coerceIn(1_150, 2_500)"))
    }

    // ── Errors: NO_MATCH stays quiet; real failures need a five-error streak ─

    @Test fun `NO_MATCH is silent and only five real failures outside tasks show`() {
        assertTrue(SkydiveVoiceController.isTransientVoiceError(RecognitionError.NO_MATCH))
        assertFalse(SkydiveVoiceController.isTransientVoiceError(RecognitionError.TRANSCRIPTION_FAILED))
        assertTrue(SkydiveVoiceController.isTransientVoiceError(null))
        assertEquals(5, SkydiveVoiceController.VOICE_ERRORS_BEFORE_NOTICE)
        assertFalse(SkydiveVoiceController.shouldShowVoiceFailure(4, taskActive = false))
        assertTrue(SkydiveVoiceController.shouldShowVoiceFailure(5, taskActive = false))
        assertFalse(SkydiveVoiceController.shouldShowVoiceFailure(8, taskActive = true))
        val src = File("src/main/java/io/github/nanomuse/hands/SkydiveVoice.kt").readText()
        assertFalse("the removed hint must not come back", src.contains("قل أمراً جديداً"))
        assertFalse("the raw recognition error must never be sent to the capsule", src.contains("voiceStatus(\"\$reason"))
        assertFalse(src.contains("تعذّر: \${_error.value"))
        assertTrue(src.contains("تعذّر التعرف على الصوت · إعادة المحاولة"))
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
        val tooMany = """{"actions":[$five]}"""
        assertTrue(HandsAction.hasCompleteVoiceJson(tooMany))
        assertTrue(runCatching { HandsAction.parseVoiceBatch(tooMany) }.isFailure)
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


    @Test fun `new task epoch resets the production step counter to one`() {
        assertEquals(0, HandsStepNumber.reset())
        assertEquals(1, HandsStepNumber.next(HandsStepNumber.reset()))
        assertEquals(2, HandsStepNumber.next(1))
        val source = File("src/main/java/io/github/nanomuse/hands/HandsOperator.kt").readText()
        assertTrue(source.contains("steps = HandsStepNumber.reset()"))
        assertTrue(source.contains("steps = HandsStepNumber.next(steps)"))
        assertTrue(source.contains("capsuleForVoiceSession(opts.sessionId)"))
        assertTrue(source.contains("updateLiveStepStatus("))
        assertTrue(source.contains("lastScreen = null"))
        assertFalse(Regex("applyVoiceCommand\\([^\\n]*\\)\\s*steps--").containsMatchIn(source))
        val capsule = File("src/main/java/io/github/nanomuse/hands/HandsCapsule.kt").readText()
        assertTrue(capsule.contains("BuildConfig.GIT_COMMIT_SHORT"))
        assertTrue(File("build.gradle.kts").readText().contains("GIT_COMMIT_SHORT"))
    }

    @Test fun `labeled icon climbs to nearest clickable parent and wait cannot exceed 600ms`() {
        assertEquals(1, firstClickableAncestorIndex(listOf(false, true, true)))
        assertNull(firstClickableAncestorIndex(listOf(false, false, false)))
        assertTrue(accessibilityLabelMatchesTarget("بحث", "Search"))
        assertTrue(accessibilityLabelMatchesTarget("Search", "بحث"))
        assertFalse(accessibilityLabelMatchesTarget("بحث", "Close"))
        val wait = HandsAction.parseVoiceBatch("""{"actions":[{"action_type":"wait","seconds":2}]}""").action
        assertEquals(600, (wait as HandsAction.Wait).milliseconds)
        assertEquals(50, (HandsAction.parseVoiceBatch("""{"actions":[{"action_type":"wait","seconds":0.05}]}""").action as HandsAction.Wait).milliseconds)
    }

    @Test fun `screen cache is invalidated immediately after tap app launch and back before settling`() {
        val source = File("src/main/java/io/github/nanomuse/hands/HandsOperator.kt").readText()
        val tapAt = source.indexOf("val ok = tapAction(svc, action, px, py, packageName, onScreen)")
        val tapInvalidation = source.indexOf("invalidateScreenAfterAction()", tapAt)
        val tapWait = source.indexOf("settleForVoicePreemption(TAP_SETTLE_MS.toLong())", tapAt)
        assertTrue(tapAt >= 0 && tapInvalidation > tapAt && tapWait > tapInvalidation)

        val openAt = source.indexOf("HandsApps.open(context, requested)")
        val openInvalidation = source.indexOf("invalidateScreenAfterAction()", openAt)
        val openWait = source.indexOf("settleForVoicePreemption(OPEN_APP_SETTLE_MS.toLong())", openAt)
        assertTrue(openAt >= 0 && openInvalidation > openAt && openWait > openInvalidation)

        val backAt = source.indexOf("GLOBAL_ACTION_BACK", source.indexOf("HandsAction.Back ->"))
        val backInvalidation = source.indexOf("invalidateScreenAfterAction()", backAt)
        val backWait = source.indexOf("settleForVoicePreemption(TAP_SETTLE_MS.toLong())", backAt)
        assertTrue(backAt >= 0 && backInvalidation > backAt && backWait > backInvalidation)
        assertTrue(source.contains("actionScreenForTrace"))
    }

    @Test fun `accessibility binder errors are contained and stopping never disables the service`() {
        assertEquals("safe", com.openminis.app.accessibility.safeAccessibilityCall("safe") { throw SecurityException("binder gone") })
        assertEquals("safe", com.openminis.app.accessibility.safeAccessibilityCall("safe") { throw IllegalStateException("stale node") })
        assertEquals("safe", com.openminis.app.accessibility.safeAccessibilityCall("safe") { throw OutOfMemoryError("screenshot") })
        val source = File("src/main/java/com/openminis/app/accessibility/MinisAccessibilityService.kt").readText()
        assertFalse(source.contains("disableSelf("))
        assertTrue(source.contains("DeadObjectException"))
        assertTrue(source.contains("onUnbind"))
    }

    @Test fun `placeholder values are not shown in capsule text`() {
        assertEquals("خطوة 1", sanitizeHandsDisplayText("خطوة 1 ⟨value#5cb52e32⟩"))
        assertEquals("عنوان", sanitizeHandsDisplayText("عنوان value#5cb52e32"))
        val chat = File("src/main/java/com/openminis/app/ui/chat/ChatScreen.kt").readText()
        assertTrue(chat.contains("sanitizeHandsDisplayText(skydiveStepStatus)"))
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
