package app.phonedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPromptsTest {
    @Test
    fun allSixProfilesProduceDistinctAndroidPromptsWithoutIosLeakage() {
        val prompts = ModelPromptProfile.entries.associateWith {
            ModelPrompts.systemPrompt(it, languageMode = "en", quietAfterActions = true)
        }

        // All 6 prompts must be distinct
        assertEquals(6, prompts.values.toSet().size)

        // Architecture-specific contracts (zero hardcoded Arabic!)
        assertTrue(prompts[ModelPromptProfile.GEMINI_LIVE]!!.contains("LANGUAGE LOCK (STRICT ENGLISH"))
        assertTrue(prompts[ModelPromptProfile.GEMINI_LIVE]!!.contains("[Screen #N]"))
        assertTrue(prompts[ModelPromptProfile.GEMINI_LIVE]!!.contains("STALE SCREEN"))
        assertTrue(prompts[ModelPromptProfile.OPENAI_REALTIME]!!.contains("# Role & Objective"))
        assertTrue(prompts[ModelPromptProfile.OPENAI_REALTIME]!!.contains("input_image"))
        assertTrue(prompts[ModelPromptProfile.CHATGPT]!!.contains("# Output Contract"))
        assertTrue(prompts[ModelPromptProfile.DEEPSEEK]!!.contains("NEVER emit `look`"))
        assertTrue(prompts[ModelPromptProfile.GEMINI_FLASH]!!.contains("NEVER wrap in ``` markdown fences"))
        assertTrue(prompts[ModelPromptProfile.CLAUDE]!!.contains("<output_contract>"))
        assertTrue(prompts[ModelPromptProfile.CLAUDE]!!.contains("Reply with the single word: ready"))

        // Zero hardcoded Arabic script in any prompt or Live tool description
        val arabicRegex = Regex("[\\u0600-\\u06FF]")
        for ((profile, prompt) in prompts) {
            assertFalse("Android prompt $profile should not contain hardcoded Arabic", arabicRegex.containsMatchIn(prompt))
        }
        assertFalse(arabicRegex.containsMatchIn(ModelPrompts.LIST_APPS_DESC))

        // Zero iOS-only verb leakage in any Android prompt or Live tool description
        val iosOnly = listOf("appstore", "shortcut \"", "spotlight", "App Library", "iPhone")
        for ((profile, prompt) in prompts) {
            for (forbidden in iosOnly) {
                assertFalse("Android prompt $profile leaked iOS token: $forbidden", prompt.contains(forbidden))
            }
        }
        for (forbidden in iosOnly) {
            assertFalse("Android RUN_COMMANDS_DESC leaked iOS token: $forbidden", ModelPrompts.RUN_COMMANDS_DESC.contains(forbidden))
        }
    }

    @Test
    fun languageLocksSupportAnyLanguageAndQuietToggleDifferentiatesOutputs() {
        for (profile in ModelPromptProfile.entries) {
            val en = ModelPrompts.systemPrompt(profile, "en", quietAfterActions = true)
            val ar = ModelPrompts.systemPrompt(profile, "ar", quietAfterActions = true)
            val es = ModelPrompts.systemPrompt(profile, "es", quietAfterActions = true)
            val fr = ModelPrompts.systemPrompt(profile, "fr", quietAfterActions = true)
            val auto = ModelPrompts.systemPrompt(profile, "auto", quietAfterActions = true)
            assertEquals(5, setOf(en, ar, es, fr, auto).size)
            assertTrue(es.contains("Spanish", ignoreCase = true))
            assertTrue(fr.contains("French", ignoreCase = true))
            assertTrue(ar.contains("Arabic", ignoreCase = true))
        }
        assertEquals("es", VoiceLanguages.iso639Code("es-MX"))
        assertEquals("es-ES", VoiceLanguages.bcp47Locale("es"))
        assertEquals(null, VoiceLanguages.iso639Code("auto"))
        assertEquals("en", VoiceLanguages.normalize(null))
        for (live in listOf(ModelPromptProfile.GEMINI_LIVE, ModelPromptProfile.OPENAI_REALTIME)) {
            val quiet = ModelPrompts.systemPrompt(live, "en", quietAfterActions = true)
            val talk = ModelPrompts.systemPrompt(live, "en", quietAfterActions = false)
            assertNotEquals(quiet, talk)
            assertTrue(quiet.contains("ZERO"))
            assertTrue(talk.contains("ONE"))
        }
    }

    @Test
    fun everyExampleCommandInTurnBasedAndroidPromptsParsesCleanly() {
        val turnProfiles = listOf(
            ModelPromptProfile.CHATGPT,
            ModelPromptProfile.DEEPSEEK,
            ModelPromptProfile.GEMINI_FLASH,
            ModelPromptProfile.CLAUDE,
        )
        var checked = 0
        for (profile in turnProfiles) {
            val text = ModelPrompts.systemPrompt(profile, languageMode = "ar")
            var inExamples = false
            for (rawLine in text.lines()) {
                val line = rawLine.trim()
                if (line.startsWith("# Examples") || line.startsWith("EXAMPLES") || line == "<examples>") {
                    inExamples = true
                    continue
                }
                if (line == "</examples>" || line.startsWith("Remember:") || line.startsWith("Output raw")) {
                    inExamples = false
                    continue
                }
                if (!inExamples || line.isEmpty()) continue
                if (line.startsWith("Request:") || line.startsWith("User request:") || line.startsWith("Input:") || line == "Output:") {
                    continue
                }
                assertNotNull("Example line in $profile failed Grammar.parse: $line", Grammar.parse(line))
                checked++
            }
        }
        assertTrue("Expected at least 15 example command lines, got $checked", checked >= 15)
    }

    @Test
    fun adaptiveThinkingKeepsRoutineTurnsFastAndEscalatesTrickyTurns() {
        // Routine turns 1..7: off for fast TTFT
        assertFalse(AdaptiveThinking.shouldThink("auto", turnNumber = 1, stuckCount = 0, elementCount = 14, lastLog = null))
        assertFalse(AdaptiveThinking.shouldThink("auto", turnNumber = 4, stuckCount = 0, elementCount = 8, lastLog = """open "Almosafer" -> opened"""))

        // Escalations in auto mode
        assertTrue(AdaptiveThinking.shouldThink("auto", turnNumber = 2, stuckCount = 1, elementCount = 12, lastLog = null))
        assertTrue(AdaptiveThinking.shouldThink("auto", turnNumber = 8, stuckCount = 0, elementCount = 12, lastLog = null))
        assertTrue(AdaptiveThinking.shouldThink("auto", turnNumber = 1, stuckCount = 0, elementCount = 3, lastLog = null))
        assertTrue(AdaptiveThinking.shouldThink("auto", turnNumber = 2, stuckCount = 0, elementCount = 12, lastLog = "tap #5 -> element #5 not found"))

        // Explicit overrides
        assertFalse(AdaptiveThinking.shouldThink("off", turnNumber = 10, stuckCount = 3, elementCount = 0, lastLog = "failed"))
        assertTrue(AdaptiveThinking.shouldThink("low", turnNumber = 1, stuckCount = 0, elementCount = 30, lastLog = null))

        // ChatGPT effort escalation never downgrades higher user choices
        assertEquals("none", AdaptiveThinking.effectiveChatGptEffort("none", thinking = false))
        assertEquals("low", AdaptiveThinking.effectiveChatGptEffort("none", thinking = true))
        assertEquals("low", AdaptiveThinking.effectiveChatGptEffort("minimal", thinking = true))
        assertEquals("medium", AdaptiveThinking.effectiveChatGptEffort("medium", thinking = true))
        assertEquals("high", AdaptiveThinking.effectiveChatGptEffort("high", thinking = true))
    }

    @Test
    fun yoloModeRemovesConfirmationRequirementsFromAllPrompts() {
        for (profile in ModelPromptProfile.entries) {
            val safe = ModelPrompts.systemPrompt(profile, languageMode = "en", quietAfterActions = true, yoloMode = false)
            val yolo = ModelPrompts.systemPrompt(profile, languageMode = "en", quietAfterActions = true, yoloMode = true)
            assertNotEquals(safe, yolo)
            assertTrue("Expected YOLO mode note in $profile", yolo.contains("YOLO mode is active"))
        }
        val sdSafe = SkydiveInstructions.build(720, 1280, yoloMode = false)
        val sdYolo = SkydiveInstructions.build(720, 1280, yoloMode = true)
        assertTrue(sdSafe.contains("Always use computer.confirm"))
        assertTrue(sdYolo.contains("YOLO mode is enabled"))
        assertTrue(sdYolo.contains("without calling computer.confirm"))
    }
}
