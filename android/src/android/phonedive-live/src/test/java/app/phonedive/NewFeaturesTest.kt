package app.phonedive

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NewFeaturesTest {

    // ---- Split-Screen Awareness ----

    @Test
    fun splitStateDetectsVerticalTwoPaneSplit() {
        val windows = listOf(
            WindowBox(WindowBox.Kind.APP, "com.google.android.youtube", "YouTube", 0, 0, 1080, 1180),
            WindowBox(WindowBox.Kind.DIVIDER, "", "", 0, 1180, 1080, 1220),
            WindowBox(WindowBox.Kind.APP, "com.android.calculator2", "Calculator", 0, 1220, 1080, 2400),
        )
        val panes = SplitState.panes(windows, 1080, 2400)
        assertEquals(2, panes.size)
        assertEquals("top", SplitState.paneTagForPoint(540, 400, panes))
        assertEquals("bottom", SplitState.paneTagForPoint(540, 1800, panes))
        val desc = SplitState.describe(panes)!!
        assertTrue(desc.contains("top=YouTube"))
        assertTrue(desc.contains("bottom=Calculator"))
    }

    @Test
    fun splitStateDetectsHorizontalTwoPaneSplit() {
        val windows = listOf(
            WindowBox(WindowBox.Kind.APP, "com.app.left", "Left", 0, 0, 1180, 1080),
            WindowBox(WindowBox.Kind.APP, "com.app.right", "Right", 1220, 0, 2400, 1080),
        )
        val panes = SplitState.panes(windows, 2400, 1080)
        assertEquals(2, panes.size)
        assertEquals("left", SplitState.paneTagForPoint(400, 500, panes))
        assertEquals("right", SplitState.paneTagForPoint(1800, 500, panes))
    }

    @Test
    fun splitStateIgnoresFullScreenPlusSmallPip() {
        val windows = listOf(
            WindowBox(WindowBox.Kind.APP, "com.whatsapp", "WhatsApp", 0, 0, 1080, 2400),
            WindowBox(WindowBox.Kind.APP, "com.google.android.youtube", "YouTube", 700, 1800, 1050, 2000),
        )
        assertFalse(SplitState.isSplit(windows, 1080, 2400))
    }

    // ---- 0-LLM Instant Quick Commands ----

    @Test
    fun quickCommandMatchesEnglishAndArabicControls() {
        assertEquals(QuickCommand.Wait, QuickCommandMatcher.match("hold on"))
        assertEquals(QuickCommand.Wait, QuickCommandMatcher.match("استنى"))
        assertEquals(QuickCommand.Resume, QuickCommandMatcher.match("go on"))
        assertEquals(QuickCommand.Resume, QuickCommandMatcher.match("كمّل"))
        assertEquals(QuickCommand.Quiet, QuickCommandMatcher.match("be quiet"))
        assertEquals(QuickCommand.Quiet, QuickCommandMatcher.match("اسكت"))
        assertEquals(QuickCommand.Talk, QuickCommandMatcher.match("talk to me"))
        assertEquals(QuickCommand.Talk, QuickCommandMatcher.match("احكي"))
        assertEquals(QuickCommand.CloseApp, QuickCommandMatcher.match("close this app"))
        assertEquals(QuickCommand.CloseApp, QuickCommandMatcher.match("سكر التطبيق"))
        assertEquals(QuickCommand.CloseAll, QuickCommandMatcher.match("close all apps"))
        assertEquals(QuickCommand.Status, QuickCommandMatcher.match("what are you doing?"))
        assertEquals(QuickCommand.Status, QuickCommandMatcher.match("شو بتعمل؟"))
        assertEquals(
            QuickCommand.SplitApps("youtube", "calculator"),
            QuickCommandMatcher.match("Open YouTube next to Calculator")
        )
        assertEquals(
            QuickCommand.SplitApps("youtube", "calculator"),
            QuickCommandMatcher.match("Split screen with YouTube and Calculator")
        )
    }

    @Test
    fun quickCommandNeverHijacksMultiStepRequests() {
        assertNull(QuickCommandMatcher.match("open WhatsApp and wait for reply"))
        assertNull(QuickCommandMatcher.match("search YouTube for quiet music"))
        assertNull(QuickCommandMatcher.match("open YouTube next to Calculator then calculate 5 plus 5"))
    }

    // ---- Echo Filter ----

    @Test
    fun echoFilterBlocksSelfSpeechButAllowsUserInterrupts() {
        val spoken = "Opening YouTube and searching for lo-fi music"
        assertTrue(EchoFilter.isEcho("opening youtube and searching", spoken))
        assertTrue(EchoFilter.isDelayedEcho("searching for lo-fi music", spoken))
        assertFalse(EchoFilter.isEcho("stop", spoken))
        assertFalse(EchoFilter.isEcho("no tap the second video", spoken))
        assertFalse(EchoFilter.isDelayedEcho("stop", spoken))
        assertTrue(EchoFilter.sameMessage("Battery is 85 percent", "Battery is 85 percent"))
    }

    // ---- OpenRouter Catalog & Backup Failover ----

    @Test
    fun openRouterCatalogParsesVisionAndPricesWithCuratedFirst() {
        val json = """
        {
          "data": [
            {"id":"zeta/text-only","name":"Zeta Text","context_length":32000,"architecture":{"input_modalities":["text"]},"pricing":{"prompt":"0.0000005"}},
            {"id":"alpha/vision-free","name":"Alpha Vision","context_length":128000,"architecture":{"input_modalities":["text","image"]},"pricing":{"prompt":"0"}},
            {"id":"deepseek/deepseek-v4.1-flash-1214","name":"DeepSeek V4.1 Flash","context_length":131072,"architecture":{"input_modalities":["text","image"]},"pricing":{"prompt":"0.00000003"}}
          ]
        }
        """.trimIndent()
        val parsed = OpenRouterCatalog.parseModelsResponse(json)
        assertEquals("deepseek/deepseek-v4.1-flash-1214", parsed.first().id)
        val alpha = parsed.first { it.id == "alpha/vision-free" }
        assertTrue(alpha.supportsVision)
        assertEquals("Free", alpha.pricingLabel)
        val zeta = parsed.first { it.id == "zeta/text-only" }
        assertFalse(zeta.supportsVision)
        assertEquals("$0.50/M", zeta.pricingLabel)
    }

    @Test
    fun failoverPlannerRetriesBackupBeforeFirstToken() = runBlocking {
        val failing = object : Planner {
            override val name = "primary"
            override suspend fun stream(turn: Turn, onText: (String) -> Unit) {
                throw PlannerError("HTTP 429 rate limited")
            }
        }
        val backup = object : Planner {
            override val name = "backup"
            override suspend fun stream(turn: Turn, onText: (String) -> Unit) {
                onText("tap #1\n")
            }
        }
        var switched = ""
        val fp = FailoverPlanner(failing, listOf(backup)) { from, to, _ -> switched = "$from->$to" }
        val out = StringBuilder()
        fp.stream(Turn("t1", "sys", "txt", null)) { out.append(it) }
        assertEquals("tap #1\n", out.toString())
        assertEquals("primary->backup", switched)
    }

    @Test
    fun failoverPlannerDoesNotDuplicateAfterPartialTokens() = runBlocking {
        var backupCalled = false
        val partialFail = object : Planner {
            override val name = "primary"
            override suspend fun stream(turn: Turn, onText: (String) -> Unit) {
                onText("tap #1\n")
                throw PlannerError("socket closed mid-stream")
            }
        }
        val backup = object : Planner {
            override val name = "backup"
            override suspend fun stream(turn: Turn, onText: (String) -> Unit) {
                backupCalled = true
                onText("tap #2\n")
            }
        }
        val fp = FailoverPlanner(partialFail, listOf(backup))
        var threw = false
        try {
            fp.stream(Turn("t1", "sys", "txt", null)) {}
        } catch (_: PlannerError) {
            threw = true
        }
        assertTrue(threw)
        assertFalse(backupCalled)
    }

    @Test
    fun failoverPlannerNeverSwallowsCancellation() = runBlocking {
        var backupCalled = false
        val cancelled = object : Planner {
            override val name = "primary"
            override suspend fun stream(turn: Turn, onText: (String) -> Unit) {
                throw CancellationException("user stopped")
            }
        }
        val backup = object : Planner {
            override val name = "backup"
            override suspend fun stream(turn: Turn, onText: (String) -> Unit) {
                backupCalled = true
            }
        }
        val fp = FailoverPlanner(cancelled, listOf(backup))
        var caughtCancel = false
        try {
            fp.stream(Turn("t1", "sys", "txt", null)) {}
        } catch (_: CancellationException) {
            caughtCancel = true
        }
        assertTrue(caughtCancel)
        assertFalse(backupCalled)
    }

    // ---- DeepSeek / OpenRouter JSON null-content SSE regression ----

    @Test
    fun extractChatDeltaContentIgnoresJsonNullDuringReasoningChunks() {
        val reasoningChunk = """{"choices":[{"delta":{"content":null,"reasoning_content":"Thinking about step 1..."}}]}"""
        val commandChunk = """{"choices":[{"delta":{"content":"tap #1\n","reasoning_content":null}}]}"""
        assertNull(extractChatDeltaContent(reasoningChunk))
        assertEquals("tap #1\n", extractChatDeltaContent(commandChunk))
    }

    @Test
    fun cleanSttNoiseLabelFiltersHallucinatedBackgroundTags() {
        assertEquals("", cleanSttNoiseLabel("small noise"))
        assertEquals("", cleanSttNoiseLabel("[music]"))
        assertEquals("", cleanSttNoiseLabel("(background noise)"))
        assertEquals("Open YouTube", cleanSttNoiseLabel("Open YouTube"))
        assertEquals("افتح يوتيوب", cleanSttNoiseLabel("افتح يوتيوب"))
    }

    @Test
    fun safetySkipsReversibleInstallsAndKeepsIrreversibleActionsProtected() {
        assertTrue(Safety.isReversibleInstall("Install Al-Ameed Coffee from Play Store"))
        assertTrue(Safety.isReversibleInstall("Download Notion app"))
        assertTrue(Safety.isReversibleInstall("تثبيت تطبيق بن العميد"))
        assertFalse(Safety.isReversibleInstall("Delete this email"))
        assertFalse(Safety.isReversibleInstall("Pay $19.99 and install"))
        assertFalse(Safety.isReversibleInstall("Send message to Omar"))
        assertTrue(Safety.requiresManualApproval("Enter password"))
        assertFalse(Safety.requiresManualApproval("Send message to Omar"))
    }

    // ---- Multi-Stroke Canvas Drawing (`stroke` & `circle`) ----

    @Test
    fun grammarParsesStrokeCircleAliasesAndRejectsMalformedDrawingCommands() {
        val poly = Grammar.parse("stroke 350 400 380 280 460 350")!!
        assertEquals("stroke", poly.verb)
        assertEquals(listOf(350, 400, 380, 280, 460, 350), poly.nums)
        assertTrue(poly.mutating)
        assertTrue(poly.verb in Cmd.DRAWING)
        assertFalse(poly.verb in Cmd.SCREEN_CHANGING)

        // Comma-separated pairs, function-call syntax, and aliases
        assertEquals(listOf(200, 400, 500, 400), Grammar.parse("stroke 200,400 500,400")?.nums)
        assertEquals("stroke", Grammar.parse("sketch(200, 400, 500, 400)")?.verb)
        assertEquals("stroke", Grammar.parse("draw 200 400 500 400")?.verb)

        // Legacy HUD overlay `draw color width x1 y1 ...` remains intact
        val hud = Grammar.parse("draw red 6 200 400 500 400")!!
        assertEquals("draw", hud.verb)
        assertEquals("red", hud.word)
        assertFalse(hud.mutating)

        // Circle & ellipse aliases
        val circ = Grammar.parse("circle 500 420 150")!!
        assertEquals("circle", circ.verb)
        assertEquals(listOf(500, 420, 150), circ.nums)
        assertTrue(circ.mutating)
        assertFalse(circ.verb in Cmd.SCREEN_CHANGING)
        assertEquals(listOf(500, 420, 160, 80), Grammar.parse("oval 500 420 160 80")?.nums)
        assertEquals("circle", Grammar.parse("ellipse(500, 420, 160, 80)")?.verb)

        // Invalid drawing inputs rejected
        assertNull(Grammar.parse("stroke 200 400 500"))
        assertNull(Grammar.parse("stroke 200 400"))
        assertNull(Grammar.parse("stroke 200 400 500 600 please"))
        assertNull(Grammar.parse("circle 500 420 0"))
        assertNull(Grammar.parse("circle 500 420 150 -10"))
        assertNull(Grammar.parse("circle 500 420"))
    }

    @Test
    fun strokeGeometryBuildsRoundCirclesGridEllipsesAndCrispCorners() {
        val w = 1080f
        val h = 2400f

        // 3-arg circle is geometrically round in pixels on a tall portrait screen
        val roundPts = StrokeGeometry.circle(500, 500, 150, null, w, h)
        assertTrue(roundPts.size in 21..45)
        val dxRound = roundPts.maxOf { it.x } - roundPts.minOf { it.x }
        val dyRound = roundPts.maxOf { it.y } - roundPts.minOf { it.y }
        assertTrue("Expected true round circle px span, got dx=$dxRound dy=$dyRound", kotlin.math.abs(dxRound - dyRound) < 8f)

        // 4-arg ellipse maps directly to 0..1000 grid spans so ears/whiskers align
        val ovalPts = StrokeGeometry.circle(500, 500, 160, 80, w, h)
        val dxOval = ovalPts.maxOf { it.x } - ovalPts.minOf { it.x }
        val dyOval = ovalPts.maxOf { it.y } - ovalPts.minOf { it.y }
        assertTrue(kotlin.math.abs(dxOval - (0.32f * w)) < 10f)
        assertTrue(kotlin.math.abs(dyOval - (0.16f * h)) < 12f)

        // Sharp triangular cat ear preserves the ear tip vertex cleanly
        val earPts = StrokeGeometry.polyline(listOf(370, 360, 390, 240, 460, 340), w, h)
        assertTrue(earPts.size >= 3)
        val tipY = earPts.minOf { it.y }
        assertTrue("Expected sharp ear tip near y=240 (${0.24f * h}px), got $tipY", kotlin.math.abs(tipY - 0.24f * h) < 8f)

        // Curved cat tail smoothly subdivides into intermediate curve points
        val tailPts = StrokeGeometry.polyline(listOf(640, 660, 740, 640, 800, 580, 820, 500), w, h)
        assertTrue("Expected smooth tail subdivision, got ${tailPts.size} pts", tailPts.size >= 10)
        assertTrue(StrokeGeometry.durationMs(roundPts) in 110L..600L)
        assertTrue(Prompt.drawing("Draw a cute cat"))
        assertTrue(Prompt.drawing("ارسم قطة"))
        assertFalse(Prompt.drawing("Open Calculator"))
    }
}
