package com.openminis.app.provider

import com.openminis.app.data.model.LLMError
import com.openminis.app.data.model.LLMStreamChunk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class LLMProviderCompletionTest {
    @Test
    fun `reasoning only stream is not a final answer`() = runBlocking {
        try {
            flowOf(
                LLMStreamChunk.Started,
                LLMStreamChunk.ThinkingDelta("internal progress"),
                LLMStreamChunk.ReasoningContent("opaque reasoning"),
                LLMStreamChunk.Finished("stop"),
            ).failOnSilentEmptyCompletion("test").toList()
            fail("reasoning-only stream must fail")
        } catch (error: LLMError.TransientError) {
            assertEquals("Server returned reasoning/progress without a final answer", error.detail)
        }
    }

    @Test
    fun `empty reasoning field is not a final answer`() = runBlocking {
        try {
            flowOf(
                LLMStreamChunk.ReasoningContent(""),
                LLMStreamChunk.Finished("stop"),
            ).failOnSilentEmptyCompletion("test").toList()
            fail("empty reasoning_content must fail")
        } catch (error: LLMError.TransientError) {
            assertEquals("Server returned reasoning/progress without a final answer", error.detail)
        }
    }

    @Test
    fun `tool cycle remains valid without text in the tool turn`() = runBlocking {
        val chunks = flowOf(
            LLMStreamChunk.ToolUseStart("call-1", "lookup"),
            LLMStreamChunk.ToolCallComplete("call-1", "lookup", org.json.JSONObject()),
            LLMStreamChunk.Finished("tool_calls"),
        ).failOnSilentEmptyCompletion("test").toList()
        assertEquals(3, chunks.size)
    }
}
