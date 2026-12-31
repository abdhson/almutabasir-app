package com.openminis.app.live

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveProtocolTest {
    @Test fun setupUsesModelsResourceAndMinimalThinking() {
        val setup = LiveProtocol.setup().getJSONObject("setup")
        assertEquals("models/gemini-live-1", setup.getString("model"))
        assertEquals("MINIMAL", setup.getJSONObject("generationConfig").getJSONObject("thinkingConfig").getString("thinkingLevel"))
        assertFalse(setup.getJSONObject("generationConfig").getJSONObject("thinkingConfig").has("thinkingBudget"))
        val functions = setup.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
        assertEquals(setOf("tap", "swipe", "write", "back", "home", "open_app", "read", "capture_screen"),
            (0 until functions.length()).map { functions.getJSONObject(it).getString("name") }.toSet())
        for (i in 0 until functions.length()) assertEquals("BLOCKING", functions.getJSONObject(i).getString("behavior"))
    }
    @Test fun lowThinkingUsesOnlyNonBlockingTools() {
        val setup = LiveProtocol.setup(thinkingLevel = "LOW").getJSONObject("setup")
        val thinking = setup.getJSONObject("generationConfig").getJSONObject("thinkingConfig")
        assertEquals("LOW", thinking.getString("thinkingLevel"))
        assertFalse(thinking.has("thinkingBudget"))
        val functions = setup.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
        for (i in 0 until functions.length()) assertEquals("NON_BLOCKING", functions.getJSONObject(i).getString("behavior"))
    }
    @Test fun textOnlyStillRequestsAudioAndUsesOutputTranscription() {
        val setup = LiveProtocol.setup(audio = false).getJSONObject("setup")
        val modalities = setup.getJSONObject("generationConfig").getJSONArray("responseModalities")
        assertEquals(1, modalities.length())
        assertEquals("AUDIO", modalities.getString(0))
        assertTrue(setup.getJSONObject("outputAudioTranscription").length() == 0)
        assertFalse(setup.has("inputAudioTranscription"))
        assertEquals("models/gemini-live-1", setup.getString("model"))
    }
    @Test fun audioModeRequestsAudioInputTranscriptionAndAcceptsModelsResourceName() {
        val setup = LiveProtocol.setup(model = "models/gemini-4-live", audio = true).getJSONObject("setup")
        assertEquals("models/gemini-4-live", setup.getString("model"))
        assertTrue(setup.has("inputAudioTranscription"))
        assertEquals("AUDIO", setup.getJSONObject("generationConfig").getJSONArray("responseModalities").getString(0))
    }
    @Test fun audioAndJpegUseInlineBase64RealtimeInput() {
        val audio = LiveProtocol.pcm16k(byteArrayOf(1, 2)).getJSONObject("realtimeInput").getJSONObject("audio")
        assertEquals("audio/pcm;rate=16000", audio.getString("mimeType"))
        assertEquals("AQI=", audio.getString("data"))
        val video = LiveProtocol.jpeg(byteArrayOf(3, 4)).getJSONObject("realtimeInput").getJSONObject("video")
        assertEquals("image/jpeg", video.getString("mimeType"))
        assertEquals("AwQ=", video.getString("data"))
        assertEquals(setOf("audio"), LiveProtocol.pcm16k(byteArrayOf(1)).getJSONObject("realtimeInput").keys().asSequence().toSet())
        assertEquals(setOf("video"), LiveProtocol.jpeg(byteArrayOf(1)).getJSONObject("realtimeInput").keys().asSequence().toSet())
        assertEquals(setOf("text"), LiveProtocol.text("hello").getJSONObject("realtimeInput").keys().asSequence().toSet())
    }
    @Test fun toolCallIsParsedAndResponseMatchesId() {
        val msg = JSONObject("{\"toolCall\":{\"functionCalls\":[{\"id\":\"x1\",\"name\":\"tap\",\"args\":{\"x\":1}}]}}")
        val call = LiveProtocol.functionCalls(msg).single()
        assertEquals("x1", call.id); assertEquals("tap", call.name)
        assertEquals("x1", LiveProtocol.toolResponse(call.id, call.name, JSONObject().put("ok", true)).getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0).getString("id"))
    }
    @Test fun stateChangingLiveToolsRequireConfirmation() {
        val gate = ConfirmationGate()
        listOf("tap", "swipe", "write", "back", "home", "open_app").forEach { assertTrue("$it must ask first", gate.requiresConfirmation(it)) }
        assertFalse(gate.requiresConfirmation("read"))
        assertFalse(gate.requiresConfirmation("capture_screen"))
    }
    @Test fun goAwayAndSetupCompleteAreRecognized() {
        assertTrue(LiveProtocol.isSetupComplete(JSONObject("{\"setupComplete\":{}}")))
        assertEquals(5L, LiveProtocol.goAwayMs(JSONObject("{\"goAway\":{\"timeLeft\":5}}")))
        assertEquals(30_000L, LiveProtocol.goAwayMs(JSONObject("{\"goAway\":{\"timeLeft\":\"30s\"}}")))
    }
    @Test fun parsesInputAndOutputTranscriptionAndSafeServerErrorCode() {
        val message = JSONObject("""{"serverContent":{"outputTranscription":{"text":"الرد"},"inputTranscription":{"text":"السؤال"}},"error":{"code":429,"message":"do not surface"}}""")
        assertEquals("الرد", LiveProtocol.outputTranscriptionText(message))
        assertEquals("السؤال", LiveProtocol.inputTranscriptionText(message))
        assertEquals(429, LiveProtocol.serverErrorCode(message))
        assertNull(LiveProtocol.outputTranscriptionText(JSONObject("{}")))
    }
    @Test fun cancellationIdsAreParsedWithoutSendingCancellationMessages() {
        assertEquals(listOf("x1", "x2"), LiveProtocol.cancelledToolCallIds(JSONObject("{\"toolCallCancellation\":{\"ids\":[\"x1\",\"x2\"]}}")))
        assertTrue(LiveProtocol.cancelledToolCallIds(JSONObject("{}" )).isEmpty())
    }
    @Test fun inactivityGuardExpiresAt120Seconds() {
        var now = 0L; val guard = InactivityGuard { now }; guard.markInput(); now = LiveProtocol.INACTIVITY_TIMEOUT_MS; assertTrue(guard.expired())
    }
}
