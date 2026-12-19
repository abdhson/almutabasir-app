package io.github.nanomuse.hands

import com.openminis.app.data.model.LLMError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SkydiveVoiceTest {
    @Test fun `fast path maps back home volume and app launch without a model`() {
        assertEquals("back", SkydiveVoiceController.fastIntent("رجوع")?.type)
        assertEquals("home", SkydiveVoiceController.fastIntent("الشاشة الرئيسية")?.type)
        assertEquals("volume_up", SkydiveVoiceController.fastIntent("ارفع الصوت")?.type)
        assertEquals("volume_down", SkydiveVoiceController.fastIntent("volume down")?.type)
        assertEquals("volume_mute", SkydiveVoiceController.fastIntent("mute")?.type)
        assertEquals("خرائط", SkydiveVoiceController.fastIntent("افتح خرائط")?.app)
        assertEquals("واتساب", SkydiveVoiceController.fastIntent("افتح واتساب")?.app)
        assertNull(SkydiveVoiceController.fastIntent("ابحث عن مطعم قريب"))
        assertNull(SkydiveVoiceController.fastIntent("افتح واتساب واكتب بالمحادثة مرحبا"))
        assertNull(SkydiveVoiceController.fastIntent("افتح واتساب ثم أرسل رسالة"))
        assertNull(SkydiveVoiceController.fastIntent("open WhatsApp and type hello"))
        assertNull(SkydiveVoiceController.fastIntent("رجوع ثم هوم"))
    }

    @Test fun `app fast path accepts only an exact installed app label package or alias`() {
        val whatsapp = HandsApps.App("WhatsApp", "com.whatsapp")
        assertTrue(SkydiveVoiceController.isExactAppReference("WhatsApp", whatsapp))
        assertTrue(SkydiveVoiceController.isExactAppReference("com.whatsapp", whatsapp))
        assertTrue(SkydiveVoiceController.isExactAppReference("واتساب", whatsapp))
        assertFalse(SkydiveVoiceController.isExactAppReference("واتساب واكتب مرحبا", whatsapp))
    }

    @Test fun `Arabic normalization and compound app opening preserve the remaining instruction`() {
        assertEquals("افتح واتساب", SkydiveVoiceController.normalizedUtterance("إِفْتَح واتساب"))
        assertEquals("الشاشه الرييسيه", SkydiveVoiceController.normalizedUtterance("الشاشة الرئيسية"))
        val parsed = SkydiveVoiceController.openAppCommand("افتح واتساب واكتب بالمحادثة مرحبا")
        assertEquals("واتساب", parsed?.appName)
        assertEquals("اكتب بالمحادثة مرحبا", parsed?.remainder)
        assertNull(SkydiveVoiceController.openAppCommand("افتح واتساب" )?.remainder?.takeIf(String::isNotEmpty))
    }

    @Test fun `compact JSON action chain is parsed with ids and ordered steps`() {
        val steps = SkydiveVoiceController.parseActions(
            """{"actions":[{"type":"tap","id":2},{"type":"type","id":5,"text":"hello"},{"type":"wait"}]}""",
        )
        assertEquals(3, steps.size)
        assertEquals(SkydiveVoiceController.Step("tap", id = 2), steps[0])
        assertEquals("hello", steps[1].text)
        assertEquals("wait", steps[2].type)
    }

    @Test fun `compact action aliases parse as a sequential batch and may request a screenshot`() {
        val steps = SkydiveVoiceController.parseActions(
            """{"actions":[{"a":"click_node","id":3},{"a":"type_node","id":4,"text":"مرحبا"},{"a":"press_enter","id":4},{"a":"request_screenshot"}]}""",
        )
        assertEquals(listOf("tap", "type", "enter", "request_screenshot"), steps.map { it.type })
        assertEquals(3, steps.first().id)
        assertEquals("مرحبا", steps[1].text)
    }

    @Test fun `local accessibility matching requires a unique exact Arabic label`() {
        val row = SkydiveVoiceController.NodeRow(
            id = 1, label = "إرسال", viewId = "send", className = "Button", packageName = "app",
            clickable = true, editable = false, scrollable = false, signature = "send-signature",
        )
        assertEquals(SkydiveVoiceController.Step("tap", id = 1), SkydiveVoiceController.localTreeAction("اضغط إرسال", listOf(row)))
        assertNull(SkydiveVoiceController.localTreeAction("اضغط إرسال", listOf(row, row.copy(id = 2))))
    }

    @Test fun `local search and typing match a unique editable accessibility field`() {
        val searchField = SkydiveVoiceController.NodeRow(
            id = 3, label = "بحث", viewId = "search_input", className = "EditText", packageName = "app",
            clickable = false, editable = true, scrollable = false, signature = "search-field",
        )
        val focusedMessage = SkydiveVoiceController.NodeRow(
            id = 4, label = "رسالة", viewId = "message_input", className = "EditText", packageName = "app",
            clickable = false, editable = true, scrollable = false, signature = "message-field", focused = true,
        )

        assertEquals(
            SkydiveVoiceController.Step("type", id = 3, text = "مطعم قريب"),
            SkydiveVoiceController.localTreeAction("ابحث عن مطعم قريب", listOf(searchField)),
        )
        assertEquals(
            SkydiveVoiceController.Step("type", id = 4, text = "مرحبا"),
            SkydiveVoiceController.localTreeAction("اكتب مرحبا", listOf(searchField, focusedMessage)),
        )
        assertNull(SkydiveVoiceController.localTreeAction("ابحث عن مطعم", listOf(searchField, searchField.copy(id = 5))))
    }

    @Test fun `screenshot fallback is reserved for empty trees explicit requests or forced retry`() {
        val useful = SkydiveVoiceController.NodeRow(
            id = 1, label = "إرسال", viewId = "send", className = "Button", packageName = "app",
            clickable = true, editable = false, scrollable = false, signature = "send-signature",
        )
        assertFalse(SkydiveVoiceController.needsScreenshot(listOf(useful), "افتح زر الإرسال"))
        assertTrue(SkydiveVoiceController.needsScreenshot(emptyList(), "افتح التطبيق"))
        assertTrue(SkydiveVoiceController.needsScreenshot(listOf(useful), "شوف الشاشة"))
        assertTrue(SkydiveVoiceController.needsScreenshot(listOf(useful), "افتح التطبيق", forceVision = true))
    }

    @Test fun `Skydive silence timeout clamps to supported range`() {
        assertEquals(700, SkydiveVoiceController.boundedSilenceTimeoutMs(100))
        assertEquals(1_000, SkydiveVoiceController.boundedSilenceTimeoutMs(1_000))
        assertEquals(2_500, SkydiveVoiceController.boundedSilenceTimeoutMs(9_000))
    }

    @Test fun `action batches accept four steps but reject unsupported and oversized chains`() {
        assertEquals("home", SkydiveVoiceController.parseActions("""{"type":"home"}""").single().type)
        val four = (1..4).joinToString(",") { "{\"type\":\"back\"}" }
        assertEquals(4, SkydiveVoiceController.parseActions("{\"actions\":[$four]}").size)
        assertThrows(IllegalArgumentException::class.java) {
            SkydiveVoiceController.parseActions("""{"actions":[{"type":"pay"}]}""")
        }
        val tooMany = (1..5).joinToString(",") { "{\"type\":\"back\"}" }
        assertThrows(IllegalArgumentException::class.java) {
            SkydiveVoiceController.parseActions("{\"actions\":[$tooMany]}")
        }
    }

    @Test fun `WhatsApp aliases resolve official and business packages`() {
        val packages = HandsApps.alias("واتساب")
        assertTrue(packages.orEmpty().contains("com.whatsapp"))
        assertTrue(packages.orEmpty().contains("com.whatsapp.w4b"))
        assertEquals(packages, HandsApps.alias("whatsapp"))
    }

    @Test fun `planning uses only the active model and has no preferred model fallback`() {
        val available = listOf("active", "groq", "backup")
        assertEquals("active", SkydiveVoiceController.selectActivePlanningEntry(available, "active"))
        assertNull(SkydiveVoiceController.selectActivePlanningEntry(available, "missing-active"))
        assertNull(SkydiveVoiceController.selectActivePlanningEntry(available, null))
    }

    @Test fun `voice admission rejects concurrent and duplicate tasks but accepts a later or different utterance`() {
        assertFalse(SkydiveVoiceController.shouldAcceptVoiceTask("افتح واتساب", true, null, 0L, 1_000L))
        assertTrue(SkydiveVoiceController.shouldAcceptVoiceTask("افتح واتساب", false, null, 0L, 1_000L))
        assertFalse(SkydiveVoiceController.shouldAcceptVoiceTask("افتح واتساب", false, "افتح واتساب", 1_000L, 2_000L))
        assertTrue(SkydiveVoiceController.shouldAcceptVoiceTask("افتح واتساب", false, "افتح واتساب", 1_000L, 3_500L))
        assertTrue(SkydiveVoiceController.shouldAcceptVoiceTask("افتح خرائط", false, "افتح واتساب", 1_000L, 2_000L))
    }

    @Test fun `single app interruption preserves the voice session capsule and microphone`() {
        val plan = SkydiveVoiceController.planVoiceCommand("افتح تلكرام", taskInFlight = true)

        assertEquals(SkydiveVoiceController.VoiceCommandRoute.PREEMPT_HANDS, plan.route)
        assertEquals(SkydiveVoiceController.Step("open_app", app = "تلكرام"), plan.fastAction)
        assertTrue(plan.keepsSession)
        assertTrue(plan.keepsCapsule)
        assertTrue(plan.rearmsMicrophone)
    }

    @Test fun `task stop cancels the current work without ending the voice session`() {
        listOf("وقف المهمة", "وقف").forEach { phrase ->
            val plan = SkydiveVoiceController.planVoiceCommand(phrase, taskInFlight = true)
            assertEquals(SkydiveVoiceController.VoiceCommandRoute.STOP_TASK, plan.route)
            assertTrue(plan.keepsSession)
            assertTrue(plan.keepsCapsule)
            assertTrue(plan.rearmsMicrophone)
        }
    }

    @Test fun `explicit end-session phrases close the session and capsule`() {
        listOf("أنهي الجلسة", "سكّر Skydive", "أوقف الاستماع").forEach { phrase ->
            val plan = SkydiveVoiceController.planVoiceCommand(phrase, taskInFlight = true)
            assertEquals(SkydiveVoiceController.VoiceCommandRoute.END_SESSION, plan.route)
            assertFalse(plan.keepsSession)
            assertFalse(plan.keepsCapsule)
            assertFalse(plan.rearmsMicrophone)
        }
    }

    @Test fun `a new compound command after task stop starts Hands in the same live session`() {
        val stopped = SkydiveVoiceController.planVoiceCommand("وقف المهمة", taskInFlight = true)
        val next = SkydiveVoiceController.planVoiceCommand("افتح واتساب واكتب مرحبا", taskInFlight = true)

        assertEquals(SkydiveVoiceController.VoiceCommandRoute.STOP_TASK, stopped.route)
        assertEquals(SkydiveVoiceController.VoiceCommandRoute.PREEMPT_HANDS, next.route)
        assertNull(next.fastAction)
        assertTrue(next.keepsSession)
        assertTrue(next.keepsCapsule)
        assertTrue(next.rearmsMicrophone)
    }

    @Test fun `Hands rate limit waits the server delay once and skips permanent quota`() {
        assertEquals(1, HANDS_RATE_LIMIT_MAX_RETRIES)
        assertEquals(12_000L, handsRateLimitDelayMillis(LLMError.RateLimited(retryAfterS = 12), 0))
        assertEquals(121_000L, handsRateLimitDelayMillis(LLMError.RateLimited(retryAfterS = 121), 0))
        assertEquals(0L, handsRateLimitDelayMillis(LLMError.RateLimited(retryAfterS = 0), 0))
        assertEquals(2_000L, handsRateLimitDelayMillis(LLMError.RateLimited(), 0))
        assertEquals(4_000L, handsRateLimitDelayMillis(LLMError.RateLimited(), 1))
        assertNull(handsRateLimitDelayMillis(LLMError.RateLimited(isPermanentQuota = true), 0))
    }

    @Test fun `rate limit retry waits once within the bound and never retries permanent quota`() {
        assertEquals(12L, SkydiveVoiceController.rateLimitRetryDelaySeconds(LLMError.RateLimited(retryAfterS = 12)))
        assertEquals(0L, SkydiveVoiceController.rateLimitRetryDelaySeconds(LLMError.RateLimited(retryAfterS = 0)))
        assertEquals(null, SkydiveVoiceController.rateLimitRetryDelaySeconds(LLMError.RateLimited(isPermanentQuota = true)))
        assertEquals(null, SkydiveVoiceController.rateLimitRetryDelaySeconds(LLMError.RateLimited(retryAfterS = 121)))
    }

    // ── Premature dispatch: partials never open apps or run tasks ───────────

    @Test fun `partial open app is never dispatched as a fast action`() {
        assertEquals(SkydiveVoiceController.PartialVoiceDecision.SILENCE_DISPATCH,
            SkydiveVoiceController.partialVoiceDecision("افتح واتساب"))
        // Even a silence-dispatched "افتح واتساب" is planned as a task, never run from a partial.
        assertTrue(SkydiveVoiceController.hasConnectorWords("افتح واتساب وابعت مرحبا"))
        assertEquals(SkydiveVoiceController.PartialVoiceDecision.HOLD_FOR_FINAL,
            SkydiveVoiceController.partialVoiceDecision("افتح واتساب و"))
        assertEquals(SkydiveVoiceController.PartialVoiceDecision.HOLD_FOR_FINAL,
            SkydiveVoiceController.partialVoiceDecision("افتح واتساب وابعت مرحبا"))
        assertEquals(SkydiveVoiceController.PartialVoiceDecision.HOLD_FOR_FINAL,
            SkydiveVoiceController.partialVoiceDecision("افتح واتساب ثم"))
        assertTrue(SkydiveVoiceController.PARTIAL_SILENCE_HOLD_MS in 600L..800L)
    }

    @Test fun `partial stop commands interrupt immediately`() {
        listOf("وقف", "توقف", "إيقاف", "اسكت", "خلاص").forEach { phrase ->
            assertEquals(phrase, SkydiveVoiceController.PartialVoiceDecision.INTERRUPT_NOW,
                SkydiveVoiceController.partialVoiceDecision(phrase))
        }
        assertEquals(SkydiveVoiceController.PartialVoiceDecision.SILENCE_DISPATCH,
            SkydiveVoiceController.partialVoiceDecision("ابعث مرحبا لأبو حسون"))
    }

    // ── Exit commands: local home/back, never the LLM ───────────────────────

    @Test fun `exit commands map to local home and back without a model`() {
        listOf("اخرج", "اخرج من واتساب", "اطلع", "اطلع من التطبيق", "روح للشاشة الرئيسية", "روح للهوم", "الرئيسية")
            .forEach { phrase ->
                assertEquals(phrase, "home", SkydiveVoiceController.fastIntent(phrase)?.type)
                assertEquals(phrase, SkydiveVoiceController.VoiceCommandRoute.LOCAL_FAST_PATH,
                    SkydiveVoiceController.planVoiceCommand(phrase, taskInFlight = false).route)
            }
        assertEquals("back", SkydiveVoiceController.fastIntent("ارجع")?.type)
        assertEquals("back", SkydiveVoiceController.fastIntent("ارجع من المحادثة")?.type)
        assertNull(SkydiveVoiceController.fastIntent("اخرج وابعت مرحبا لأبو حسون"))
        // "اطلع من الوضع الصوتي" still ends the session, not the home screen.
        assertEquals(SkydiveVoiceController.VoiceCommandRoute.END_SESSION,
            SkydiveVoiceController.planVoiceCommand("اطلع من الوضع الصوتي", taskInFlight = false).route)
    }

    // ── Send inside the opened app ──────────────────────────────────────────

    private fun row(id: Int, label: String, clickable: Boolean = true, editable: Boolean = false,
                    viewId: String = "", focused: Boolean = false) = SkydiveVoiceController.NodeRow(
        id = id, label = label, viewId = viewId, className = if (editable) "EditText" else "View",
        packageName = "com.whatsapp", clickable = clickable, editable = editable, scrollable = false,
        signature = "$label|$id", focused = focused,
    )

    @Test fun `send command parses recipient and message from Arabic speech`() {
        assertTrue(SkydiveVoiceController.isSendCommand("ابعث مرحبا لأبو حسون"))
        assertEquals(SkydiveVoiceController.SendCommand("أبو حسون", "مرحبا"),
            SkydiveVoiceController.parseSendCommand("ابعث لأبو حسون: مرحبا"))
        assertEquals(SkydiveVoiceController.SendCommand("أبو حسون", "مرحبا"),
            SkydiveVoiceController.parseMarkedSend("ابعث على أبو حسون واكتب مرحبا"))

        val rows = listOf(
            row(1, "ابحث أو ابدأ محادثة جديدة"),
            row(2, "أبو حسون", viewId = "contact_row_view"),
            row(3, "مجموعة العائلة"),
        )
        val tail = SkydiveVoiceController.resolveSend("ابعث مرحبا لأبو حسون", rows)
        assertEquals(SkydiveVoiceController.SendCommand("مرحبا لأبو حسون", "مرحبا"), tail?.first)
        assertEquals(2, tail?.second)
        val lead = SkydiveVoiceController.resolveSend("ابعث على أبو حسون مرحبا كيفك", rows)
        assertEquals(SkydiveVoiceController.SendCommand("أبو حسون مرحبا كيفك", "مرحبا كيفك"), lead?.first)
        assertEquals(2, lead?.second)
        assertNull(SkydiveVoiceController.resolveSend("ابعث مرحبا لأبو حسون", rows.filter { it.id != 2 }))
    }

    @Test fun `local send plan taps recipient types message and sends`() {
        val rows = listOf(
            row(2, "أبو حسون"),
            row(4, "رسالة", editable = true, viewId = "entry", focused = true),
            row(5, "إرسال"),
        )
        val command = SkydiveVoiceController.parseSendCommand("ابعث لأبو حسون: مرحبا")!!
        assertEquals(
            listOf(
                SkydiveVoiceController.Step("tap", id = 2),
                SkydiveVoiceController.Step("type", id = 4, text = "مرحبا"),
                SkydiveVoiceController.Step("tap", id = 5),
            ),
            SkydiveVoiceController.localSendSteps(command, rows),
        )
        assertEquals(4, SkydiveVoiceController.messageField(rows)?.id)
        assertEquals(5, SkydiveVoiceController.sendButton(rows)?.id)
    }

    @Test fun `a compound open and send keeps the send part for the opened screen`() {
        val parsed = SkydiveVoiceController.openAppCommand("افتح واتساب وابعت مرحبا لأبو حسون")
        assertEquals("واتساب", parsed?.appName)
        assertEquals("ابعت مرحبا لأبو حسون", parsed?.remainder)
        assertEquals(SkydiveVoiceController.VoiceCommandRoute.HANDS_TASK,
            SkydiveVoiceController.planVoiceCommand("افتح واتساب وابعت مرحبا لأبو حسون", taskInFlight = false).route)
    }
}
