package app.phonedive

import org.junit.Assert.*
import org.junit.Test

class LiveControlTest {
    private data class Key(val label: String, val enabled: Boolean = true, val control: Boolean = true)
    private fun List<Key>.pick(label: String) = uniqueEnabledLabel(label, Key::label, Key::enabled, Key::control)

    @Test fun onlyUniqueEnabledTargets() {
        assertNull(listOf(Key("Play"), Key("Play")).pick("Play"))
        assertNull(listOf(Key("Playlists"), Key("Play Next")).pick("Play"))
        assertNull(listOf(Key("Play", enabled = false)).pick("Play"))
        val play = Key("Play")
        assertEquals(play, listOf(Key("Play", control = false), play).pick(" play "))
        assertEquals(Key("+"), listOf(Key("-"), Key("+")).pick("+"))
    }

    @Test fun gesturesRespectScreenBoundaries() {
        assertNull(Grammar.parse("tap 1140 1700"))
        assertNull(Grammar.parse("double -2 12"))
        assertEquals("swipe", Grammar.parse("swipe 500 700 500 200 1300")?.verb)
        assertTrue("swipe" in Cmd.SCREEN_CHANGING && "scroll" in Cmd.SCREEN_CHANGING)
    }

    @Test fun reasoningLifecycle() {
        assertEquals("MINIMAL", LiveReasoning.level("unknown", "LOW"))
        assertEquals("MEDIUM", LiveReasoning.level("gemini-live-1", "MEDIUM"))
        assertTrue(LiveReasoning.finished("MINIMAL", null, true))
        assertFalse(LiveReasoning.finished("LOW", "IN_PROGRESS", true))
        assertTrue(LiveReasoning.finished("MEDIUM", "IDLE", false))
        val prompt = ModelPrompts.systemPrompt(ModelPromptProfile.GEMINI_LIVE, languageMode = "auto")
        assertTrue(prompt.contains("mixed-language"))
        assertFalse(prompt.contains("NO MIXING"))
        val rtPrompt = ModelPrompts.systemPrompt(ModelPromptProfile.OPENAI_REALTIME, languageMode = "en")
        assertFalse(rtPrompt.contains("Never refuse by saying you cannot control a phone"))
    }

    @Test fun prioritizerKeepsFocusedFieldsAndInteractiveControls() {
        data class FakeEl(val label: String, val score: Int)
        val items = (1..100).map { FakeEl("Row $it", 10) } + listOf(FakeEl("Search", 180), FakeEl("Send", 85))
        val selected = UiTreePrioritizer.selectGeneric(items, budget = 30) { it.score }
        assertEquals(30, selected.size)
        assertTrue(selected.any { it.label == "Search" })
        assertTrue(selected.any { it.label == "Send" })
    }

    @Test fun targetResolverFlagsAmbiguousContactsAndPicksUnique() {
        val contacts = listOf("Ahmad Ali", "Ahmad Hasan", "Omar Tamimi")
        val amb = TargetResolver.resolve("Ahmad", contacts, { it })
        assertTrue(amb is TargetResolution.Ambiguous && amb.matches.size == 2)
        val uniq = TargetResolver.resolve("Omar", contacts, { it })
        assertTrue(uniq is TargetResolution.Unique && uniq.item == "Omar Tamimi")
    }

    @Test fun liveQuestionDetectorAndExecutionHealthGate() {
        assertTrue(LiveQuestionDetector.isClarifyingQuestion("Which Ahmad do you mean"))
        assertTrue(LiveQuestionDetector.isClarifyingQuestion("أي أحمد تقصد"))
        assertTrue(LiveQuestionDetector.isClarifyingQuestion("Send it now?"))
        assertFalse(LiveQuestionDetector.isClarifyingQuestion("Opened Notes."))

        assertEquals(ExecutionHealthVerdict.Ready, ExecutionHealthGate.check(screenReady = true, inputReady = true, voiceRequired = false, micHealthy = false))
        assertFalse(ExecutionHealthGate.check(screenReady = true, inputReady = true, voiceRequired = true, micHealthy = false).isReady)
        assertFalse(ExecutionHealthGate.check(screenReady = false, inputReady = true, voiceRequired = false, micHealthy = true).isReady)
    }
}
