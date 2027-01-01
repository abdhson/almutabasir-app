package com.openminis.app.live

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveProtocolTest {
    @Test fun defaultSetupUsesAudioAutoAndBlockingToolsWithLocalTreeSchemas() {
        val setup = LiveProtocol.setup().getJSONObject("setup")
        assertEquals("models/gemini-live-1", setup.getString("model"))
        assertFalse(setup.getJSONObject("generationConfig").has("thinkingConfig"))
        assertEquals("AUDIO", setup.getJSONObject("generationConfig").getJSONArray("responseModalities").getString(0))
        assertTrue(setup.has("inputAudioTranscription"))
        assertTrue(setup.has("outputAudioTranscription"))
        val functions = setup.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
        val expected = setOf("tap", "click_node", "set_text", "scroll", "swipe", "type_text", "back", "home", "open_app", "run_commands", "read_screen", "screenshot")
        assertEquals(expected,
            (0 until functions.length()).map { functions.getJSONObject(it).getString("name") }.toSet())
        for (i in 0 until functions.length()) assertEquals("BLOCKING", functions.getJSONObject(i).getString("behavior"))
        val tap = (0 until functions.length()).map { functions.getJSONObject(it) }.first { it.getString("name") == "tap" }
        assertTrue(tap.getString("description").contains("0 to 1000"))
        assertTrue(setOf("x", "y", "point", "text", "contentDescription", "expectedPackage").all { tap.getJSONObject("parameters").getJSONObject("properties").has(it) })
        val schemas = (0 until functions.length()).map { functions.getJSONObject(it) }.associateBy { it.getString("name") }
        assertTrue(schemas.getValue("click_node").getJSONObject("parameters").getJSONArray("required").toString().contains("id"))
        assertTrue(schemas.getValue("set_text").getJSONObject("parameters").getJSONArray("required").toString().contains("text"))
        assertTrue(schemas.getValue("scroll").getJSONObject("parameters").getJSONArray("required").toString().contains("direction"))
        val instruction = setup.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text")
        assertTrue(instruction.contains("After the batch, verify activeHeader and uiTree"))
        assertTrue(instruction.contains("Never repeat a failed action"))
        assertTrue(instruction.contains("5–8 words"))
        assertTrue(instruction.contains("at most 1 FPS"))
    }

    @Test fun higherThinkingUsesUppercaseLevelAndNonBlockingToolsWithoutBudget() {
        val setup = LiveProtocol.setup(model = "gemini-live-1", thinkingLevel = "HIGH").getJSONObject("setup")
        val thinking = setup.getJSONObject("generationConfig").getJSONObject("thinkingConfig")
        assertEquals("HIGH", thinking.getString("thinkingLevel"))
        assertFalse(thinking.has("thinkingBudget"))
        val functions = setup.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
        for (i in 0 until functions.length()) assertEquals("NON_BLOCKING", functions.getJSONObject(i).getString("behavior"))
    }

    @Test fun gemini4LiveUsesNonBlockingToolsEvenWithAutoThinking() {
        val setup = LiveProtocol.setup(model = "gemini-4-live", thinkingLevel = "AUTO").getJSONObject("setup")
        assertFalse(setup.getJSONObject("generationConfig").has("thinkingConfig"))
        val functions = setup.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
        for (i in 0 until functions.length()) assertEquals("NON_BLOCKING", functions.getJSONObject(i).getString("behavior"))
    }

    @Test fun minimalSetupContainsOnlyModelAndAudioModalityEvenForRobotics() {
        val setup = LiveProtocol.minimalSetup("gemini-live-1").getJSONObject("setup")
        assertEquals(setOf("model", "generationConfig"), setup.keys().asSequence().toSet())
        assertEquals(setOf("responseModalities"), setup.getJSONObject("generationConfig").keys().asSequence().toSet())
        assertEquals("AUDIO", setup.getJSONObject("generationConfig").getJSONArray("responseModalities").getString(0))
        assertFalse(setup.has("outputAudioTranscription"))
        val robotics = LiveProtocol.minimalSetup("gemini-robotics-er-2-streaming-preview").getJSONObject("setup")
        assertEquals("AUDIO", robotics.getJSONObject("generationConfig").getJSONArray("responseModalities").getString(0))
        assertFalse(robotics.has("tools"))
        assertFalse(robotics.has("thinkingConfig"))
    }

    @Test fun roboticsSetupUsesAudioTranscriptionAndNonBlockingToolsAtHigherThinking() {
        val setup = LiveProtocol.setup("gemini-robotics-er-2-streaming-preview", audio = true, thinkingLevel = "HIGH").getJSONObject("setup")
        assertEquals("AUDIO", setup.getJSONObject("generationConfig").getJSONArray("responseModalities").getString(0))
        assertFalse(setup.has("inputAudioTranscription"))
        assertTrue(setup.has("outputAudioTranscription"))
        val declarations = setup.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
        for (i in 0 until declarations.length()) assertEquals("NON_BLOCKING", declarations.getJSONObject(i).getString("behavior"))
    }

    @Test fun toolResponseRecursivelyRemovesScheduling() {
        val response = JSONObject("""{"ok":true,"scheduling":"WHEN_IDLE","nested":{"scheduling":"SILENT","items":[{"scheduling":"ASYNC"}]}}""")
        val body = LiveProtocol.toolResponse("id", "tap", response).getJSONObject("toolResponse")
        val result = body.getJSONArray("functionResponses").getJSONObject(0).getJSONObject("response")
        assertFalse(result.has("scheduling"))
        assertFalse(result.getJSONObject("nested").has("scheduling"))
        assertFalse(result.getJSONObject("nested").getJSONArray("items").getJSONObject(0).has("scheduling"))
    }

    @Test fun failedGestureStillHasAResponseWithOriginalToolNameAndSafeError() {
        val response = JSONObject().put("ok", false).put("error", "gesture_timeout")
        val functionResponse = LiveProtocol.toolResponse("call-7", "click", response)
            .getJSONObject("toolResponse").getJSONArray("functionResponses").getJSONObject(0)
        assertEquals("call-7", functionResponse.getString("id"))
        assertEquals("click", functionResponse.getString("name"))
        assertEquals("gesture_timeout", functionResponse.getJSONObject("response").getString("error"))
    }

    @Test fun binaryUtf8JsonUsesSameMessageEnvelopeAndRejectsOnlyInvalidFrames() {
        val bytes = "{\"setupComplete\":{}}".toByteArray(Charsets.UTF_8)
        val decoded = LiveProtocol.decodeBinaryFrame(bytes) as LiveProtocol.DecodedServerFrame.Message
        assertTrue(LiveProtocol.isSetupComplete(decoded.value))
        assertTrue(LiveProtocol.isSetupComplete(LiveProtocol.parseTextFrame(String(bytes, Charsets.UTF_8))!!))
        assertEquals(2, (LiveProtocol.decodeBinaryFrame("[1,2]".toByteArray()) as LiveProtocol.DecodedServerFrame.JsonArray).length)
        assertTrue(LiveProtocol.decodeBinaryFrame(byteArrayOf(0xC3.toByte(), 0x28)).toString().contains("Invalid"))
        assertTrue(LiveProtocol.decodeBinaryFrame("{} trailing".toByteArray()).toString().contains("Invalid"))
    }

    @Test fun setupSummaryWhitelistsFieldsAndRedactsKeyAndUrls() {
        val setup = LiveProtocol.setup("gemini-live-1", audio = true)
        val summary = LiveProtocol.setupSummary(setup, "secret-test-key")
        assertTrue(summary.contains("responseModalities=AUDIO"))
        assertTrue(summary.contains("thinkingLevel=محذوف"))
        assertTrue(summary.contains("tools=12"))
        assertTrue(summary.contains("behavior=BLOCKING"))
        assertFalse(summary.contains("secret-test-key"))
        assertFalse(summary.contains("https://"))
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

    @Test fun toolActionLogIncludesPhysicalCoordinatesOutcomeAndResponseDelivery() {
        val event = LiveDiagnostics.toolActionResult("نقر", 540, 1200, true, responseSent = true)
        assertTrue(event.contains("نقر (540, 1200)"))
        assertTrue(event.contains("نجح"))
        assertTrue(event.contains("تم إرسال toolResponse"))
        val measured = LiveDiagnostics.toolActionResult("click_node #12", succeeded = true, responseSent = true,
            method = "node", toolMs = 170, frameMs = 65, source = "a11y", packageName = "com.whatsapp", nodeCount = 32)
        assertTrue(measured.contains("node"))
        assertTrue(measured.contains("170ms"))
        assertTrue(measured.contains("frame=65ms (a11y)"))
        assertTrue(measured.contains("com.whatsapp"))
        assertTrue(measured.contains("nodes=32"))
        val failure = LiveDiagnostics.toolActionResult("سحب", succeeded = false, errorCode = "gesture_cancelled", responseSent = true)
        assertTrue(failure.contains("فشل: gesture_cancelled"))
        assertFalse(failure.contains("secret"))
        assertTrue(LiveDiagnostics.toolActionResult("نقر", succeeded = false, errorCode = "user_denied", responseSent = true).contains("رفض المستخدم"))
        assertTrue(LiveDiagnostics.toolActionResult("نقر", succeeded = false, errorCode = "cancelled", responseSent = true).contains("أُلغي"))
        assertTrue(LiveDiagnostics.toolActionResult("نقر", succeeded = true, responseSent = false).contains("تعذر إرسال toolResponse"))
    }

    @Test fun stateChangingLiveToolsRequireConfirmation() {
        val gate = ConfirmationGate()
        listOf("tap", "click_node", "set_text", "scroll", "swipe", "type_text", "write", "back", "home", "open_app", "run_commands").forEach { assertTrue("$it must ask first", gate.requiresConfirmation(it)) }
        assertFalse(gate.requiresConfirmation("read_screen"))
        assertFalse(gate.requiresConfirmation("screenshot"))
    }

    @Test fun legacyToolNamesCanonicalizeWithoutChangingOriginalCallName() {
        assertEquals("type_text", LiveProtocol.canonicalToolName("write"))
        assertEquals("read_screen", LiveProtocol.canonicalToolName("read"))
        assertEquals("screenshot", LiveProtocol.canonicalToolName("capture_screen"))
        assertEquals("tap", LiveProtocol.canonicalToolName("tap"))
    }

    @Test fun disablingAskFirstNeverHoldsAnyCurrentOrLegacyToolForConfirmation() {
        listOf("tap", "swipe", "type_text", "write", "back", "home", "open_app", "run_commands", "read_screen", "screenshot")
            .forEach { assertFalse("$it must pass immediately when ask-first is off", ToolConfirmationPolicy.shouldAsk(false, it)) }
    }

    @Test fun enablingAskFirstPromptsOnlyForStateChangingTools() {
        listOf("tap", "click_node", "set_text", "scroll", "swipe", "type_text", "write", "back", "home", "open_app", "run_commands")
            .forEach { assertTrue("$it must request confirmation when enabled", ToolConfirmationPolicy.shouldAsk(true, it)) }
        assertFalse(ToolConfirmationPolicy.shouldAsk(true, "read_screen"))
        assertFalse(ToolConfirmationPolicy.shouldAsk(true, "screenshot"))
    }

    @Test fun runCommandsSchemaRequiresStepsAndIdentityCheck() {
        val declarations = LiveProtocol.setup().getJSONObject("setup").getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
        val batch = (0 until declarations.length()).map { declarations.getJSONObject(it) }.first { it.getString("name") == "run_commands" }
        val parameters = batch.getJSONObject("parameters")
        assertTrue(parameters.getJSONArray("required").toString().contains("steps"))
        assertFalse(parameters.getJSONObject("properties").has("required"))
        assertTrue(parameters.getJSONObject("properties").has("steps"))
        val clickNode = (0 until declarations.length()).map { declarations.getJSONObject(it) }
            .first { it.getString("name") == "click_node" }.getJSONObject("parameters")
        assertTrue(clickNode.getJSONObject("properties").has("expectedLabel"))
        val steps = parameters.getJSONObject("properties").getJSONObject("steps")
        assertEquals("ARRAY", steps.getString("type"))
        assertEquals(1, steps.getInt("minItems"))
        assertEquals(8, steps.getInt("maxItems"))
        assertTrue(steps.getJSONObject("items").getJSONArray("required").toString().contains("cmd"))
        assertTrue(batch.getString("description").contains("1 to 8"))
        assertTrue(ConfirmationGate().requiresConfirmation("run_commands"))
        assertTrue(LiveProtocol.SYSTEM_INSTRUCTION.contains("run_commands"))
        assertTrue(LiveProtocol.SYSTEM_INSTRUCTION.contains("activeHeader and uiTree"))
    }

    @Test fun goAwayAndSetupCompleteAreRecognizedStrictly() {
        assertTrue(LiveProtocol.isSetupComplete(JSONObject("{\"setupComplete\":{}}")))
        assertFalse(LiveProtocol.isSetupComplete(JSONObject("{\"setupComplete\":true}")))
        assertEquals(5L, LiveProtocol.goAwayMs(JSONObject("{\"goAway\":{\"timeLeft\":5}}")))
        assertEquals(30_000L, LiveProtocol.goAwayMs(JSONObject("{\"goAway\":{\"timeLeft\":\"30s\"}}")))
    }

    @Test fun sessionReadinessGateOpensOnlyOnceForParsedSetupCompleteObject() {
        val gate = SetupCompleteGate()
        assertFalse(gate.isReady())
        assertFalse(gate.accept(JSONObject("{\"setupComplete\":true}")))
        assertFalse(gate.isReady())
        assertTrue(gate.accept(JSONObject("{\"setupComplete\":{}}")))
        assertTrue(gate.isReady())
        assertFalse(gate.accept(JSONObject("{\"setupComplete\":{}}")))
    }

    @Test fun parsesTextAndInputOutputTranscription() {
        val message = JSONObject("""{"serverContent":{"outputTranscription":{"text":"الرد"},"inputTranscription":{"text":"السؤال"}},"error":{"code":429,"message":"do not surface"}}""")
        assertEquals("الرد", LiveProtocol.outputTranscriptionText(message))
        assertEquals("السؤال", LiveProtocol.inputTranscriptionText(message))
        assertEquals(429, LiveProtocol.serverErrorCode(message))
        assertEquals(listOf("نص روبوتي"), LiveProtocol.modelTurnText(JSONObject("""{"serverContent":{"modelTurn":{"parts":[{"text":"نص روبوتي"}]}}}""")))
        assertNull(LiveProtocol.outputTranscriptionText(JSONObject("{}")))
    }

    @Test fun cancellationIdsAreParsedWithoutSendingCancellationMessages() {
        assertEquals(listOf("x1", "x2"), LiveProtocol.cancelledToolCallIds(JSONObject("{\"toolCallCancellation\":{\"ids\":[\"x1\",\"x2\"]}}")))
        assertTrue(LiveProtocol.cancelledToolCallIds(JSONObject("{}" )).isEmpty())
    }

    @Test fun inactivityGuardExpiresAtConfiguredTimeout() {
        var now = 0L; val guard = InactivityGuard { now }; guard.markInput(); now = LiveProtocol.INACTIVITY_TIMEOUT_MS; assertTrue(guard.expired())
    }
}
