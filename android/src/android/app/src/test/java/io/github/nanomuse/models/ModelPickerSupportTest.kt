package io.github.nanomuse.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPickerSupportTest {
    @Test fun `free model detection matches common provider suffixes`() {
        assertTrue(ModelPickerSupport.isFree("meta-llama/llama-3.3-70b-instruct:free"))
        assertTrue(ModelPickerSupport.isFree("google/gemma-2-9b-free"))
        assertTrue(ModelPickerSupport.isFree("vendor/model", "Sample Model (free)"))
        assertFalse(ModelPickerSupport.isFree("openai/gpt-4o", "GPT-4o"))
        assertFalse(ModelPickerSupport.isFree("deepseek/freedom-chat", "Freedom Chat"))
    }

    @Test fun `audio model detection matches known audio model names`() {
        assertTrue(ModelPickerSupport.looksLikeAudio("openai/whisper-large-v3"))
        assertTrue(ModelPickerSupport.looksLikeAudio("openai/gpt-4o-audio-preview"))
        assertTrue(ModelPickerSupport.looksLikeAudio("vendor/tts-1", "Text to Speech"))
        assertFalse(ModelPickerSupport.looksLikeAudio("anthropic/claude-sonnet-4", "Claude Sonnet 4"))
    }

    @Test fun `search matches all tokens across id and display name`() {
        assertTrue(ModelPickerSupport.matchesSearch("gemini flash", "google/gemini-2.5-flash", "Gemini 2.5 Flash"))
        assertTrue(ModelPickerSupport.matchesSearch("2.5 PRO", "google/gemini-2.5-pro", "Gemini 2.5 Pro"))
        assertFalse(ModelPickerSupport.matchesSearch("claude flash", "google/gemini-2.5-flash", "Gemini 2.5 Flash"))
        assertTrue(ModelPickerSupport.matchesSearch("   ", "any/model", null))
    }

    @Test fun `default expanded providers only opens the active group`() {
        assertEquals(emptySet<String>(), ModelPickerSupport.defaultExpandedProviders(null))
        assertEquals(emptySet<String>(), ModelPickerSupport.defaultExpandedProviders(""))
        assertEquals(setOf("openrouter"), ModelPickerSupport.defaultExpandedProviders("openrouter"))
    }

    @Test fun `filter matching honours each chip`() {
        assertTrue(ModelPickerSupport.matchesFilter(ModelPickerFilter.ALL, false, false, false, false))
        assertTrue(ModelPickerSupport.matchesFilter(ModelPickerFilter.FAVORITES, true, false, false, false))
        assertFalse(ModelPickerSupport.matchesFilter(ModelPickerFilter.FAVORITES, false, true, true, true))
        assertTrue(ModelPickerSupport.matchesFilter(ModelPickerFilter.VISION, false, true, false, false))
        assertTrue(ModelPickerSupport.matchesFilter(ModelPickerFilter.AUDIO, false, false, true, false))
        assertTrue(ModelPickerSupport.matchesFilter(ModelPickerFilter.FREE, false, false, false, true))
    }
}
