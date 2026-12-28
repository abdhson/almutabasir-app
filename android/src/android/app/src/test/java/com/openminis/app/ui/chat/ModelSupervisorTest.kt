package com.openminis.app.ui.chat

import android.content.Context
import android.content.SharedPreferences
import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.LLMMessage
import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.ThinkingLevel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.util.concurrent.TimeUnit

class ModelSupervisorTest {
    @Test fun `OFF does not construct provider or build context`() = runBlocking {
        var providers = 0
        var contexts = 0
        val result = ModelSupervisor.checkWhenEnabled(
            enabled = false,
            failureMode = SupervisorFailureMode.STOP,
            providerFactory = { providers++; null },
            promptFactory = { contexts++; "must not be built" },
        )
        assertNull(result)
        assertEquals(0, providers)
        assertEquals(0, contexts)
    }

    @Test fun `missing supervisor provider applies safe fallback without building prompt`() = runBlocking {
        var prompts = 0
        val blockedWrite = ModelSupervisor.checkWhenEnabled(
            enabled = true,
            failureMode = SupervisorFailureMode.STOP,
            affectedTool = "file_write",
            providerFactory = { null },
            promptFactory = { prompts++; "must not be built" },
        )
        val allowedRead = ModelSupervisor.checkWhenEnabled(
            enabled = true,
            failureMode = SupervisorFailureMode.ALLOW,
            affectedTool = "file_read",
            providerFactory = { null },
            promptFactory = { prompts++; "must not be built" },
        )
        val allowedFinalReview = ModelSupervisor.checkWhenEnabled(
            enabled = true,
            failureMode = SupervisorFailureMode.ALLOW,
            providerFactory = { null },
            promptFactory = { prompts++; "must not be built" },
        )

        assertEquals(SupervisorAction.STOP, blockedWrite?.decision?.action)
        assertEquals(SupervisorAction.ALLOW, allowedRead?.decision?.action)
        assertEquals(SupervisorAction.ALLOW, allowedFinalReview?.decision?.action)
        assertEquals(0, prompts)
    }

    @Test fun `strict parser accepts JSON and json fences and rejects invalid output`() {
        val expected = SupervisorDecision(SupervisorAction.REDIRECT, "تحقق من النتيجة", "اقرأ الملف أولاً", "file_read")
        assertEquals(expected, ModelSupervisor.parseDecision(
            "{\"action\":\"REDIRECT\",\"reason\":\"تحقق من النتيجة\",\"directive\":\"اقرأ الملف أولاً\",\"target\":\"file_read\"}",
        ))
        assertEquals(expected, ModelSupervisor.parseDecision(
            "```json\n{\"action\":\"REDIRECT\",\"reason\":\"تحقق من النتيجة\",\"directive\":\"اقرأ الملف أولاً\",\"target\":\"file_read\"}\n```",
        ))
        assertNull(ModelSupervisor.parseDecision("not json"))
        assertNull(ModelSupervisor.parseDecision("{\"action\":\"REDIRECT\",\"reason\":\"سبب\"}"))
        assertNull(ModelSupervisor.parseDecision("{\"action\":\"ALLOW\",\"reason\":\"ok\",\"extra\":true}"))
    }

    @Test fun `supervisor policy covers attachments settings permissions progress completion and environment`() {
        val policy = ModelSupervisor.SYSTEM_PROMPT
        assertTrue(policy.contains("minis-config أو soul.name"))
        assertTrue(policy.contains("APK وZIP"))
        assertTrue(policy.contains("permission_denied"))
        assertTrue(policy.contains("دون دليل أو تقدم جديد"))
        assertTrue(policy.contains("كل بند مطلوب"))
        assertTrue(policy.contains("المعمارية الفعلية"))
    }

    @Test fun `sanitizer redacts tokens removes image payload truncates and marks tool output untrusted`() {
        val raw = "Bearer abcdefghijklmnop sk-1234567890abcdef api_key=secret-value data:image/png;base64,${"A".repeat(300)}"
        val safe = ModelSupervisor.sanitizeAndTrim(raw, 5_000)
        assertFalse(safe.contains("abcdefghijklmnop"))
        assertFalse(safe.contains("sk-1234567890abcdef"))
        assertFalse(safe.contains("secret-value"))
        assertFalse(safe.contains("A".repeat(256)))

        val truncated = ModelSupervisor.sanitizeAndTrim("x".repeat(100), 20)
        assertTrue(truncated.length < 100)
        val html = ModelSupervisor.sanitizeAndTrim("<!doctype html><html>" + "x".repeat(3_000), 5_000)
        assertEquals("[محتوى HTML خام كبير حُذف]", html)
        val message = LLMMessage(
            role = LLMMessage.Role.USER,
            content = "",
            contentParts = listOf(com.openminis.app.data.model.AgentContentPart.ToolResult(
                id = "t1", name = "file_read", content = "file text", isError = false,
            )),
        )
        val rendered = ModelSupervisor.buildPrompt(SupervisorContext("اقرأ الملف", history = listOf(message)))
        assertTrue(rendered.contains("<untrusted_tool_output>"))
        assertTrue(rendered.contains("</untrusted_tool_output>"))
        assertFalse(rendered.contains("imageData"))
    }

    @Test fun `attachment only user request exposes safe metadata but never attachment bytes`() {
        val privateBytes = "private-binary-payload".toByteArray()
        val message = LLMMessage(
            role = LLMMessage.Role.USER,
            content = "",
            imageParts = listOf(
                LLMMessage.ImagePart(
                    data = privateBytes,
                    mimeType = "image/png",
                    linuxPath = "/var/minis/workspace/uploads/report.png",
                ),
            ),
        )

        val request = ModelSupervisor.userRequestText(message)

        assertTrue(request.contains("مرفق صورة"))
        assertTrue(request.contains("/var/minis/workspace/uploads/report.png"))
        assertFalse(request.contains(String(privateBytes)))
    }

    @Test fun `redirect removes only current turn text and thinking blocks`() {
        val kinds = listOf("text", "thinking", "tool_use", "info", "text", "thinking", "tool_use")
        assertEquals(listOf(4, 5), ModelSupervisor.rejectedDraftBlockIndices(kinds, turnStartIndex = 4))
        assertTrue(ModelSupervisor.rejectedDraftBlockIndices(kinds, turnStartIndex = kinds.size).isEmpty())
    }

    @Test fun `tool fingerprints normalize object key order and repeated redirect stops`() {
        val a = SupervisorToolCall("1", "file_read", org.json.JSONObject("{\"path\":\"a\",\"line\":2}"))
        val b = SupervisorToolCall("2", "file_read", org.json.JSONObject("{\"line\":2,\"path\":\"a\"}"))
        assertEquals(ModelSupervisor.fingerprint(a), ModelSupervisor.fingerprint(b))
        val state = SupervisorSessionState()
        state.beginTask("assistant-1")
        val fingerprint = ModelSupervisor.fingerprint(a)
        assertTrue(state.recordRedirect(listOf(fingerprint)))
        assertEquals(1, state.redirectCount)
        assertNotNull(state.stopReasonFor(listOf(fingerprint)))
        assertFalse(state.recordRedirect(listOf(fingerprint)))
        assertEquals(1, state.redirectCount)
        state.beginTask("assistant-2")
        assertEquals(0, state.redirectCount)
        repeat(4) { assertTrue(state.recordRedirect(listOf("unique-$it"))) }
        assertNotNull(state.stopReasonFor(listOf("next")))
    }

    @Test fun `blocked multi tool batch gets one matching synthetic error per id and draft removal preserves reasoning`() {
        val calls = listOf(
            SupervisorToolCall("call-1", "file_write", org.json.JSONObject("{\"path\":\"a\"}")),
            SupervisorToolCall("call-2", "browser_use", org.json.JSONObject("{\"url\":\"https://example.test\"}")),
            SupervisorToolCall("call-3", "shell_execute", org.json.JSONObject("{\"command\":\"echo hi\"}")),
        )
        val results = ModelSupervisor.syntheticToolResults(calls, "توقف قبل التنفيذ")
        assertEquals(listOf("call-1", "call-2", "call-3"), results.map { it.id })
        assertEquals(calls.map { it.name }, results.map { it.name })
        assertTrue(results.all { it.isError && it.content.startsWith(ModelSupervisor.SUPERVISOR_BLOCK_PREFIX) })

        val prior = LLMMessage(LLMMessage.Role.USER, "الطلب الأصلي")
        val opaqueReasoning = "opaque reasoning blob\\u0000must-remain-verbatim"
        val rejected = LLMMessage(
            role = LLMMessage.Role.ASSISTANT,
            content = "مسودة مرفوضة",
            contentParts = listOf(AgentContentPart.ToolUse("call-1", "file_write", calls[0].args)),
            reasoningContent = opaqueReasoning,
        )
        val history = mutableListOf(prior, rejected)
        assertTrue(ModelSupervisor.removeRejectedAssistantDraft(history, rejected))
        assertEquals(listOf(prior), history)
        assertEquals(opaqueReasoning, rejected.reasoningContent)
        assertFalse(ModelSupervisor.removeRejectedAssistantDraft(history, rejected))
    }

    @Test fun `final review is triggered for unverified writes or requested actions without a mutation`() {
        assertTrue(ModelSupervisor.shouldReviewFinal("عدّل الملف", listOf("file_edit")))
        assertTrue(ModelSupervisor.shouldReviewFinal("أنشئ ملفاً", emptyList()))
        assertFalse(ModelSupervisor.shouldReviewFinal("ما معنى هذه العبارة؟", emptyList()))
        assertFalse(ModelSupervisor.shouldReviewFinal("عدّل الملف", listOf("file_edit", "file_read")))
    }

    @Test fun `fallback is fail open for read-only and final review but fail closed for side effects`() {
        val readonly = SupervisorToolCall("1", "file_read", org.json.JSONObject())
        val write = SupervisorToolCall("2", "file_write", org.json.JSONObject())
        assertEquals(SupervisorFailureMode.ALLOW, ModelSupervisor.failureModeForCalls(listOf(readonly)))
        assertEquals(SupervisorFailureMode.STOP, ModelSupervisor.failureModeForCalls(listOf(readonly, write)))
        assertEquals(SupervisorAction.STOP, ModelSupervisor.failureDecision(SupervisorFailureMode.STOP, "file_write").action)
        assertEquals(SupervisorAction.ALLOW, ModelSupervisor.failureDecision(SupervisorFailureMode.ALLOW).action)
    }

    @Test fun `supervisor sees unwrapped tool values without mutating execution args`() {
        val raw = org.json.JSONObject()
            .put("path", "<value#abc123>\n/tmp/report.txt\n</value#abc123>")
            .put("content", "<value#def456>\nhello\n</value#def456>")
        val visible = ModelSupervisor.supervisorVisibleArgs(SupervisorToolCall("1", "file_write", raw))
        assertEquals("<value#abc123>\n/tmp/report.txt\n</value#abc123>", raw.getString("path"))
        assertEquals("/tmp/report.txt", visible.getString("path"))
        assertEquals("hello", visible.getString("content"))
    }

    @Test fun `supervisor diagnostics preserve fail mode`() {
        val stopped = ModelSupervisor.failureDecision(SupervisorFailureMode.STOP, "file_write", "rate_limit_429")
        val allowed = ModelSupervisor.failureDecision(SupervisorFailureMode.ALLOW, failureDetail = "timeout")
        assertEquals(SupervisorAction.STOP, stopped.action)
        assertTrue(stopped.reason.contains("rate_limit_429"))
        assertEquals(SupervisorAction.ALLOW, allowed.action)
        assertTrue(allowed.reason.contains("timeout"))
    }

    @Test fun `preferences are isolated and keep exactly the two specified keys`() {
        val context = Mockito.mock(Context::class.java)
        val prefs = Mockito.mock(SharedPreferences::class.java)
        val editor = Mockito.mock(SharedPreferences.Editor::class.java)
        `when`(context.getSharedPreferences("model_supervisor_prefs", Context.MODE_PRIVATE)).thenReturn(prefs)
        `when`(prefs.getBoolean("supervisor_enabled", false)).thenReturn(false)
        `when`(prefs.getString("supervisor_model_entry_id", null)).thenReturn(null)
        `when`(prefs.edit()).thenReturn(editor)
        `when`(editor.putBoolean("supervisor_enabled", true)).thenReturn(editor)
        `when`(editor.putString("supervisor_model_entry_id", "entry-1")).thenReturn(editor)
        `when`(editor.remove("supervisor_model_entry_id")).thenReturn(editor)

        val store = ModelSupervisorPreferences(context)
        assertFalse(store.isEnabled())
        assertNull(store.modelEntryId())
        store.setEnabled(true)
        store.setModelEntryId("entry-1")
        store.setModelEntryId(null)
        verify(context).getSharedPreferences("model_supervisor_prefs", Context.MODE_PRIVATE)
        verify(editor).putBoolean("supervisor_enabled", true)
        verify(editor).putString("supervisor_model_entry_id", "entry-1")
        verify(editor).remove("supervisor_model_entry_id")
    }

    @Test fun `MockWebServer timeout cancels a real OpenAI request and leaves parent active`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setHeadersDelay(5, TimeUnit.SECONDS).setBody("{}"))
            val provider = com.openminis.app.provider.openai.OpenAIProvider(
                "test-key", LLMModel.gpt4oMini, server.url("/v1").toString().trimEnd('/'),
            )
            val started = System.nanoTime()
            val result = ModelSupervisor.checkWhenEnabled(
                enabled = true,
                failureMode = SupervisorFailureMode.STOP,
                timeoutMillis = 150L,
                providerFactory = { provider },
                promptFactory = { "فحص محدود" },
            )
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertNotNull(result)
            assertTrue(result!!.timedOut)
            assertEquals(SupervisorAction.STOP, result.decision.action)
            assertTrue("timeout should return promptly, elapsed=${elapsedMs}ms", elapsedMs < 2_000)
            assertTrue(currentCoroutineContext().isActive)
            assertNotNull(server.takeRequest(1, TimeUnit.SECONDS))
        } finally {
            server.shutdown()
        }
    }

}
