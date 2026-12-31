package com.openminis.app.live

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveProtocolTest {
    @Test fun setupUsesModelsResourceAndMinimalThinking() {
        val setup = LiveProtocol.setup().getJSONObject("setup")
        assertEquals("models/gemini-live-1", setup.getString("model"))
        assertEquals("MINIMAL", setup.getJSONObject("generationConfig").getJSONObject("thinkingConfig").getString("thinkingLevel"))
    }
    @Test fun toolCallIsParsedAndResponseMatchesId() {
        val msg = JSONObject("{\"toolCall\":{\"functionCalls\":[{\"id\":\"x1\",\"name\":\"tap\",\"args\":{\"x\":1}}]}}")
        val call = LiveProtocol.functionCalls(msg).single()
        assertEquals("x1", call.id); assertEquals("tap", call.name)
        assertEquals("x1", LiveProtocol.toolResponse(call.id, call.name, JSONObject().put("ok", true)).getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0).getString("id"))
    }
    @Test fun sensitiveActionsRequireConfirmation() { assertTrue(ConfirmationGate().requiresConfirmation("purchase")); assertFalse(ConfirmationGate().requiresConfirmation("tap")) }
    @Test fun goAwayAndSetupCompleteAreRecognized() { assertTrue(LiveProtocol.isSetupComplete(JSONObject("{\"setupComplete\":{}}"))); assertEquals(5L, LiveProtocol.goAwayMs(JSONObject("{\"goAway\":{\"timeLeft\":5}}"))) }
    @Test fun inactivityGuardExpiresAt120Seconds() {
        var now = 0L; val guard = InactivityGuard { now }; guard.markInput(); now = LiveProtocol.INACTIVITY_TIMEOUT_MS; assertTrue(guard.expired())
    }
}
