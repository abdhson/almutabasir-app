package app.phonedive

import org.junit.Assert.assertEquals
import org.junit.Test

class AssistantsTest {
    @Test fun modelIdsBecomeReadableNames() {
        assertEquals("DeepSeek Flash", Assistants.displayName("deepseek", "deepseek-flash"))
        assertEquals("Gemini 4 Live", Assistants.displayName("gemini_live", "gemini-4-live"))
        assertEquals("GPT Realtime 2.1 Mini", Assistants.displayName("openai_realtime", "gpt-realtime-2.1-mini"))
        assertEquals("Claude Sonnet", Assistants.displayName("claude", "sonnet"))
        assertEquals("Gemini 2.5 Flash", Assistants.displayName("openrouter", "google/gemini-2.5-flash"))
        assertEquals("Skydive", Assistants.displayName("skydive", ""))
    }

    @Test fun everyProviderHasItsOwnId() {
        assertEquals(8, Assistants.all.map { it.id }.toSet().size)
    }
}
