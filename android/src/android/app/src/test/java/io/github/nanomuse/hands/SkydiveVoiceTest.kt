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

    @Test fun `compact JSON action chain is parsed with ids and ordered steps`() {
        val steps = SkydiveVoiceController.parseActions(
            """{"actions":[{"type":"tap","id":2},{"type":"type","id":5,"text":"hello"},{"type":"wait"}]}""",
        )
        assertEquals(3, steps.size)
        assertEquals(SkydiveVoiceController.Step("tap", id = 2), steps[0])
        assertEquals("hello", steps[1].text)
        assertEquals("wait", steps[2].type)
    }

    @Test fun `single JSON action is accepted but unsupported and oversized chains are rejected`() {
        assertEquals("home", SkydiveVoiceController.parseActions("""{"type":"home"}""").single().type)
        assertThrows(IllegalArgumentException::class.java) {
            SkydiveVoiceController.parseActions("""{"actions":[{"type":"pay"}]}""")
        }
        val tooMany = (1..9).joinToString(",") { "{\"type\":\"back\"}" }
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

    @Test fun `Gemini Flash and Groq are preferred but active model is the fallback`() {
        assertTrue(SkydiveVoiceController.isPreferredFastModel("gemini-2.5-flash", "GEMINI", null))
        assertTrue(SkydiveVoiceController.isPreferredFastModel("llama-3.3-70b", "OpenAI", "https://api.groq.com/openai/v1"))
        assertEquals(false, SkydiveVoiceController.isPreferredFastModel("qwen-flash", "OpenAI", null))

        val order = SkydiveVoiceController.planningEntryOrder(
            listOf(
                SkydiveVoiceController.PlanningChoice("active", preferred = false),
                SkydiveVoiceController.PlanningChoice("groq", preferred = true),
                SkydiveVoiceController.PlanningChoice("backup", preferred = false),
            ),
            activeEntryId = "active",
        )
        assertEquals(listOf("groq", "active", "backup"), order)
        assertEquals(
            listOf("active", "backup"),
            SkydiveVoiceController.planningEntryOrder(
                listOf(
                    SkydiveVoiceController.PlanningChoice("active", preferred = false),
                    SkydiveVoiceController.PlanningChoice("backup", preferred = false),
                ),
                activeEntryId = "active",
            ),
        )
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
}
