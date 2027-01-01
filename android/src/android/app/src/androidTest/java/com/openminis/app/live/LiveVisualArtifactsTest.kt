package com.openminis.app.live

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.db.ChatSessionEntity
import com.openminis.app.data.repository.ChatRepository
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.ui.chat.ChatScreen
import com.openminis.app.ui.chat.ChatViewModelStore
import com.openminis.app.ui.theme.MinisTheme
import io.github.nanomuse.ui.chat.NmHomeChrome
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Compose screenshots for Gemini Live UI regressions; artifacts are pulled by android.yml. */
class LiveVisualArtifactsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    companion object {
        @AfterClass
        @JvmStatic
        fun markScreenshotSuiteComplete() {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            File(File(base, "live-visual-artifacts").apply { mkdirs() }, ".complete").writeText("complete")
        }
    }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val dbDelegate = lazy { Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build() }
    private val db by dbDelegate
    private val sessionId = "live-visual-${UUID.randomUUID()}"
    private val scenario = mutableIntStateOf(0)
    private val apiStatus = AtomicInteger(200)
    private var previewController: LiveController? = null

    private fun makePreviewController(): LiveController {
        val fixture = """{"models":[
          {"name":"models/gemini-live-1","displayName":"Gemini Live 1","inputTokenLimit":100000,"outputTokenLimit":8000},
          {"name":"models/gemini-transcribe-live-1","displayName":"Gemini Transcribe Live","supportedGenerationMethods":["bidiGenerateContent"]},
          {"name":"models/gemini-3.5-live-translate-preview","displayName":"Gemini Translate","supportedGenerationMethods":["bidiGenerateContent"]},
          {"name":"models/gemini-robotics-er-2-streaming-preview","displayName":"Gemini Robotics ER 2","supportedGenerationMethods":["generateContent"]},
          {"name":"models/gemini-live-duplex-1","displayName":"Gemini Live Duplex","supportedGenerationMethods":["bidiGenerateContent"]},
          {"name":"models/gemini-2.5-flash","displayName":"Gemini 2.5 Flash","supportedGenerationMethods":["generateContent"]}
        ]}"""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val code = apiStatus.get()
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message(if (code == 200) "OK" else "Forbidden")
                .body((if (code == 200) fixture else "fixture failure body must not surface").toResponseBody("application/json".toMediaTypeOrNull()))
                .build()
        }.build()
        return LiveController(context, modelRepository = GeminiModelRepository(client = client))
    }

    private fun preparePreviewController() {
        apiStatus.set(200)
        previewController = makePreviewController()
        LiveRegistry.controller = previewController
        runBlocking { previewController!!.loadSettings() }
        assertTrue("Encrypted preference fixture must initialize", runBlocking { previewController!!.saveIndependentKey("visual-test-placeholder") })
        previewController!!.inactivityMs = 120_000L
        previewController!!.askFirst = false
            previewController!!.echoMuteDuringModelSpeech = false
            runBlocking {
                previewController!!.persistSettings()
                LiveSettingsStore(context).saveSetOfMark(true)
                LiveSettingsStore(context).saveShowGeminiLiveButton(true)
                LiveSettingsStore(context).saveMuteModelReply(false)
                LiveSettingsStore(context).saveCaptionDisplay(LIVE_CAPTION_FLOATING)
            }
    }

    private fun arabicContext() = context.createConfigurationContext(
        Configuration(context.resources.configuration).apply {
            setLocale(Locale.forLanguageTag("ar"))
            setLayoutDirection(Locale.forLanguageTag("ar"))
        },
    )

    private fun outputDirectory(): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, "live-visual-artifacts").apply { mkdirs() }
    }

    @After fun cleanUp() {
        compose.runOnIdle { scenario.intValue = 0 }
        compose.waitForIdle()
        compose.runOnIdle {
            LiveRegistry.controller?.stop()
            ChatViewModelStore.release(sessionId)
        }
        runBlocking { previewController?.clearIndependentKey() }
        compose.runOnIdle { LiveRegistry.controller = null }
        previewController = null
        if (dbDelegate.isInitialized() && db.isOpen) db.close()
    }

    @Test fun captureMainDrawerAndLiveModelPicker() {
        var diagnosticPhase = "prepare fixtures"
        try {
            val outputDir = outputDirectory()
            val localizedContext = arabicContext()
            val chatRepository = ChatRepository(db.chatDao())
            val providerRepository = ProviderRepository(context)
            preparePreviewController()
            runBlocking {
                db.chatDao().insertSession(
                    ChatSessionEntity(sessionId, modelId = "fixture", createdAt = 0, updatedAt = 0),
                )
            }

            diagnosticPhase = "install UI without rendering onboarding or login"
            compose.setContent {
                CompositionLocalProvider(
                    LocalContext provides localizedContext,
                    LocalActivityResultRegistryOwner provides compose.activity,
                ) {
                    MinisTheme(darkTheme = true) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                            when (scenario.intValue) {
                                1 -> ChatScreen(
                                    sessionId = sessionId,
                                    chatRepository = chatRepository,
                                    providerRepository = providerRepository,
                                    onBack = {},
                                    nmHome = NmHomeChrome(isMainChat = true, onOpenDrawer = {}, onOpenLive = {}),
                                )
                                2 -> LivePanel(activity = compose.activity, onDismiss = {})
                                4 -> io.github.nanomuse.ui.home.SideChatDrawer(
                                    agentName = "المتبصر",
                                    chatRepository = chatRepository,
                                    providerRepository = providerRepository,
                                    mainSessionId = sessionId,
                                    currentSessionId = sessionId,
                                    onOpenMain = {},
                                    onOpenSession = {},
                                    onNewChat = {},
                                    onSettings = {},
                                    onSetMain = {},
                                    onOpenLive = {},
                                )
                                5 -> LiveOverlayShowcase()
                                else -> Box(Modifier.fillMaxSize())
                            }
                        }
                    }
                }
            }

            diagnosticPhase = "switch to main chat and verify physical-right Live button"
            compose.runOnIdle { scenario.intValue = 1 }
            compose.waitUntil(30_000) {
                compose.onAllNodesWithText("جيمني لايف").fetchSemanticsNodes().isNotEmpty()
            }
            val rootBounds = compose.onRoot().fetchSemanticsNode().boundsInRoot
            val buttonBounds = compose.onNodeWithText("جيمني لايف").fetchSemanticsNode().boundsInRoot
            val rightInsetTolerancePx = 32f * compose.activity.resources.displayMetrics.density
            assertTrue("Live button must be at the physical right in RTL", buttonBounds.left > rootBounds.right / 2f)
            val statusBarInsetPx = 24f * compose.activity.resources.displayMetrics.density
            assertTrue("Live button must respect the status-bar inset", buttonBounds.top >= statusBarInsetPx - 1f)
            assertTrue("Live button should remain near the right screen edge", buttonBounds.right >= rootBounds.right - rightInsetTolerancePx)
            saveScreenshot(outputDir, "02-main-chat-rtl.png")

            diagnosticPhase = "verify Live entry is directly below Supervisor in the RTL drawer"
            compose.runOnIdle { scenario.intValue = 4 }
            compose.waitForIdle()
            compose.onNodeWithText("المشرف").assertExists()
            compose.onNodeWithTag("live-drawer-entry").assertExists()
            compose.onNodeWithTag("live-visibility-toggle").assertIsOn()
            val supervisorBounds = compose.onNodeWithText("المشرف").fetchSemanticsNode().boundsInRoot
            val liveDrawerBounds = compose.onNodeWithTag("live-drawer-entry").fetchSemanticsNode().boundsInRoot
            val liveVisibilityBounds = compose.onNodeWithTag("live-visibility-setting").fetchSemanticsNode().boundsInRoot
            assertTrue("Live visibility switch must be laid out below Supervisor", liveVisibilityBounds.top >= supervisorBounds.bottom)
            assertTrue("Live entry must be laid out below Supervisor", liveDrawerBounds.top >= supervisorBounds.bottom)
            saveScreenshot(outputDir, "02b-rtl-drawer-live-entry.png")

            diagnosticPhase = "disable the home-header Live button and persist the drawer setting"
            compose.onNodeWithTag("live-visibility-toggle").performClick().assertIsOff()
            compose.waitUntil(5_000) { !runBlocking { LiveSettingsStore(context).uiPreferences().showGeminiLiveButton } }
            compose.runOnIdle { scenario.intValue = 1 }
            compose.waitForIdle()
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("live-header-button").fetchSemanticsNodes().isEmpty() }
            saveScreenshot(outputDir, "02c-home-header-live-hidden.png")
            compose.runOnIdle { scenario.intValue = 4 }
            compose.waitForIdle()
            compose.onNodeWithTag("live-visibility-toggle").assertIsOff()
            compose.onNodeWithTag("live-visibility-toggle").performClick().assertIsOn()
            compose.waitUntil(5_000) { runBlocking { LiveSettingsStore(context).uiPreferences().showGeminiLiveButton } }

            diagnosticPhase = "render Live panel and verify key and mode controls"
            compose.runOnIdle { scenario.intValue = 2 }
            compose.waitForIdle()
            compose.onNodeWithText("مفتاح Gemini Live المستقل").assertExists()
            compose.onNodeWithText("صوت + شاشة").assertExists()
            compose.onNodeWithText("نص + شاشة فقط").assertExists()
            val replyMute = compose.onNodeWithTag("live-mute-model-reply").performScrollTo()
            replyMute.assertIsOff()
            listOf("live-caption-floating", "live-caption-notification", "live-caption-both", "live-caption-off").forEach { tag ->
                compose.onNodeWithTag(tag).performScrollTo().assertExists()
            }
            compose.onNodeWithTag("live-clear-speaker").performScrollTo().assertIsOn()
            compose.onNodeWithTag("live-response-gain").performScrollTo().assertExists()
            saveScreenshot(outputDir, "03i-live-response-caption-settings.png")
            compose.onNodeWithTag("live-mute-model-reply").performScrollTo().performClick().assertIsOn()
            compose.waitUntil(5_000) { runBlocking { LiveSettingsStore(context).uiPreferences().muteModelReply } }
            compose.onNodeWithTag("live-caption-notification").performScrollTo().performClick()
            compose.waitUntil(5_000) { runBlocking { LiveSettingsStore(context).uiPreferences().captionDisplay == LIVE_CAPTION_NOTIFICATION } }
            compose.onNodeWithTag("live-caption-floating").performScrollTo().performClick()
            compose.waitUntil(5_000) { runBlocking { LiveSettingsStore(context).uiPreferences().captionDisplay == LIVE_CAPTION_FLOATING } }
            compose.onNodeWithTag("live-mute-model-reply").performScrollTo().performClick()
            compose.waitUntil(5_000) { !runBlocking { LiveSettingsStore(context).uiPreferences().muteModelReply } }
            compose.waitUntil(15_000) { previewController?.keyStatusText == "المفتاح صالح (HTTP) — WebSocket لم يُفحص" }
            saveScreenshot(outputDir, "03-live-panel-key-permissions.png")

            diagnosticPhase = "open model picker and verify catalog sections"
            compose.onNodeWithTag("live-model-picker").performScrollTo().performClick()
            compose.onNodeWithText("اختيار نموذج Gemini").assertExists()
            compose.onNodeWithText("نماذج Live المتوافقة مع BidiGenerateContent (1)").assertExists()
            compose.onNodeWithText("نماذج الروبوتات والنص فقط (1)").assertExists()
            compose.onNodeWithText("نماذج التفريغ الصوتي فقط (1)").assertExists()
            compose.onNodeWithText("نماذج الترجمة الصوتية فقط (1)").assertExists()
            compose.onNodeWithText("نماذج Live Interactions فقط — لا تدعم BidiGenerateContent (1)").assertExists()
            compose.onNodeWithText("Gemini Live 1").assertExists()
            saveScreenshot(outputDir, "03c-live-model-picker-open.png", includeSystemWindows = true)
        } catch (failure: Throwable) {
            val causeType = failure.cause?.javaClass?.simpleName ?: "none"
            throw AssertionError("Live welcome/model-picker screenshot failed during: $diagnosticPhase (cause=$causeType)", failure)
        }
    }

    @Test fun captureLiveModeDiagnosticsAndActiveState() {
        var diagnosticPhase = "prepare Live panel fixtures"
        try {
            val outputDir = outputDirectory()
            val localizedContext = arabicContext()
            preparePreviewController()

            diagnosticPhase = "install Live panel Compose content"
            compose.setContent {
                CompositionLocalProvider(
                    LocalContext provides localizedContext,
                    LocalActivityResultRegistryOwner provides compose.activity,
                ) {
                    MinisTheme(darkTheme = true) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                            when (scenario.intValue) {
                                2 -> LivePanel(activity = compose.activity, onDismiss = {})
                                3 -> Column(
                                    Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    LiveActiveStateCard(
                                        audioEnabled = true,
                                        microphoneMuted = false,
                                        onStop = {},
                                        onToggleMicrophone = {},
                                    )
                                }
                                5 -> LiveOverlayShowcase()
                                else -> Box(Modifier.fillMaxSize())
                            }
                        }
                    }
                }
            }
            diagnosticPhase = "select Live panel scenario"
            compose.runOnIdle { scenario.intValue = 2 }
            diagnosticPhase = "wait for Live panel Compose"
            compose.waitForIdle()
            diagnosticPhase = "assert Live panel title and mode controls"
            compose.onNodeWithText("مفتاح Gemini Live المستقل").assertExists()
            compose.onNodeWithText("صوت + شاشة").assertExists()
            compose.onNodeWithText("نص + شاشة فقط").assertExists()
            compose.waitUntil(15_000) { previewController?.keyStatusText == "المفتاح صالح (HTTP) — WebSocket لم يُفحص" }
            saveScreenshot(outputDir, "03-live-panel-key-permissions.png")
            compose.onNodeWithTag("live-accessibility-test").performScrollTo().performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithText("اختبار التحكم نجح", substring = true).fetchSemanticsNodes().isNotEmpty() ||
                    compose.onAllNodesWithText("فشل اختبار التحكم", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("live-accessibility-test-result").assertExists()
            compose.onNodeWithText("تلقائي (مستحسن) · بلا thinkingConfig").performScrollTo().assertExists()
            compose.onNodeWithText("مهلة الخمول: 120 ثانية").performScrollTo().assertExists()
            compose.onNodeWithText("MEDIUM · تفكير متوازن").performScrollTo().assertExists()
            compose.onNodeWithText("HIGH · تفكير أعمق").performScrollTo().assertExists()
            assertFalse("Ask-first must be disabled by default", previewController?.askFirst ?: true)
            assertFalse("Echo-mute must be optional by default", previewController?.echoMuteDuringModelSpeech ?: true)
            compose.onNodeWithText("قد ينفذ النموذج الأفعال مباشرةً دون طلب موافقة").performScrollTo().assertExists()
            val setOfMarkToggle = compose.onNodeWithTag("live-set-of-mark-toggle").performScrollTo()
            setOfMarkToggle.assertIsOn()
            assertTrue("setOfMark defaults to true", runBlocking { LiveSettingsStore(context).snapshot().setOfMark })
            listOf("20 RPD", "65,000 TPM", "5 RPM", "5 جلسات متزامنة").forEach { badge ->
                compose.onNodeWithText(badge, useUnmergedTree = true).performScrollTo().assertExists()
            }
            val timeoutTicks = listOf(
                "live-timeout-min" to "30 ث",
                "live-timeout-tick-60" to "60 ث",
                "live-timeout-tick-120" to "120 ث",
                "live-timeout-tick-180" to "180 ث",
                "live-timeout-tick-300" to "300 ث",
                "live-timeout-max" to "600 ث",
            )
            val timeoutCenters = timeoutTicks.map { (tag, label) ->
                val node = compose.onNodeWithTag(tag).performScrollTo()
                node.assertTextEquals(label)
                node.fetchSemanticsNode().boundsInRoot.center.x
            }
            timeoutCenters.zipWithNext().forEachIndexed { index, (right, left) ->
                assertTrue("Timeout $index labels must proceed physically right-to-left in RTL", right > left)
            }
            val slider = compose.onNodeWithTag("live-inactivity-slider").performScrollTo()
            slider.assertExists()
            val rangeInfo = slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
            assertEquals("Six timeout choices must render five intervals/four intermediate ticks", 4, rangeInfo.steps)
            val sliderBounds = slider.fetchSemanticsNode().boundsInRoot
            val currentFraction = 2f / 5f
            val currentThumbX = sliderBounds.width * (1f - currentFraction)
            val sliderCenterY = sliderBounds.height / 2f
            diagnosticPhase = "drag slider to physical left endpoint"
            slider.performTouchInput {
                swipe(
                    start = androidx.compose.ui.geometry.Offset(currentThumbX, sliderCenterY),
                    end = androidx.compose.ui.geometry.Offset(sliderBounds.width * 0.08f, sliderCenterY),
                    durationMillis = 400,
                )
            }
            compose.waitForIdle()
            val leftValue = previewController?.inactivityMs ?: 0L
            assertEquals("Physical left of RTL slider must select exactly 600 seconds", 600_000L, leftValue)
            compose.onNodeWithText("مهلة الخمول: 600 ثانية").performScrollTo().assertExists()
            diagnosticPhase = "drag slider to physical right endpoint"
            slider.performTouchInput {
                swipe(
                    start = androidx.compose.ui.geometry.Offset(sliderBounds.width * 0.08f, sliderCenterY),
                    end = androidx.compose.ui.geometry.Offset(sliderBounds.width * 0.92f, sliderCenterY),
                    durationMillis = 400,
                )
            }
            compose.waitForIdle()
            val rightValue = previewController?.inactivityMs ?: Long.MAX_VALUE
            assertEquals("Physical right of RTL slider must select exactly 30 seconds", 30_000L, rightValue)
            compose.onNodeWithText("مهلة الخمول: 30 ثانية").performScrollTo().assertExists()
            saveScreenshot(outputDir, "03g-live-settings-direction-quota.png")

            diagnosticPhase = "persist and restore the setOfMark toggle"
            compose.onNodeWithTag("live-set-of-mark-toggle").performScrollTo().performClick()
            compose.waitUntil(5_000) { !runBlocking { LiveSettingsStore(context).snapshot().setOfMark } }
            compose.runOnIdle { scenario.intValue = 0 }
            compose.waitForIdle()
            compose.runOnIdle { scenario.intValue = 2 }
            compose.waitForIdle()
            compose.onNodeWithTag("live-set-of-mark-toggle").performScrollTo().assertIsOff()
            saveScreenshot(outputDir, "03h-live-set-of-mark-restored.png")
            compose.onNodeWithTag("live-set-of-mark-toggle").performClick()
            compose.waitUntil(5_000) { runBlocking { LiveSettingsStore(context).snapshot().setOfMark } }

            diagnosticPhase = "select audio and LOW thinking settings"
            compose.onNodeWithText("صوت + شاشة").performScrollTo().performClick()
            compose.onNodeWithText("LOW · أدوات أدق").performScrollTo().performClick()
            compose.waitForIdle()
            assertTrue("Audio mode should be selected", previewController?.audioEnabled == true)
            assertTrue("LOW thinking level should be selected", previewController?.thinkingLevel == "LOW")
            saveScreenshot(outputDir, "03d-live-mode-thinking-contrast.png")
            compose.onNodeWithText("اسألني أولاً للأفعال الحساسة").performScrollTo().assertExists()
            saveScreenshot(outputDir, "03b-live-panel-modes-settings.png")

            diagnosticPhase = "capture ready and 403 diagnostic states"
            compose.onNodeWithText("آخر أحداث الاتصال").performScrollTo()
            compose.onNodeWithText("عرض").performClick()
            compose.onNodeWithText("الحالة: المفتاح صالح (HTTP) — WebSocket لم يُفحص", substring = true).performScrollTo()
            compose.onNodeWithText("الحالة: المفتاح صالح (HTTP) — WebSocket لم يُفحص", substring = true).assertExists()
            saveScreenshot(outputDir, "03e-live-diagnostics-ready.png")
            apiStatus.set(403)
            runBlocking { previewController!!.refreshModels() }
            compose.waitUntil(15_000) { previewController?.keyStatusText == "غير صالح (401/403)" }
            compose.waitForIdle()
            compose.onNodeWithText("الحالة: غير صالح (401/403)", substring = true).performScrollTo()
            compose.onNodeWithText("الحالة: غير صالح (401/403)", substring = true).assertExists()
            saveScreenshot(outputDir, "03f-live-diagnostics-error.png")

            diagnosticPhase = "render active session controls"
            compose.runOnIdle { scenario.intValue = 3 }
            compose.waitForIdle()
            compose.onNodeWithText("● مباشر").assertExists()
            compose.onNodeWithText("إيقاف").assertExists()
            saveScreenshot(outputDir, "04-live-active-controls.png")
            diagnosticPhase = "capture orb states and the quick-control popover"
            compose.runOnIdle { scenario.intValue = 5 }
            compose.waitForIdle()
            listOf("استماع", "تفكير", "تنفيذ · فتح واتساب", "كتم الميكروفون", "كتم صوت الرد", "فتح الإعدادات", "إيقاف الجلسة").forEach {
                compose.onNodeWithText(it).assertExists()
            }
            saveScreenshot(outputDir, "05-live-floating-orb-states-popover.png")
        } catch (failure: Throwable) {
            val causeType = failure.cause?.javaClass?.simpleName ?: "none"
            val failureDetail = failure.message?.take(240) ?: "no message"
            throw AssertionError("Live modes/diagnostics screenshot failed during: $diagnosticPhase (cause=$causeType, detail=$failureDetail)", failure)
        }
    }

    private fun saveScreenshot(directory: File, name: String, includeSystemWindows: Boolean = false) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = if (includeSystemWindows) {
            checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "تعذر التقاط شاشة المحاكي" }
        } else {
            val decorView = compose.activity.window.decorView
            check(decorView.width > 0 && decorView.height > 0) { "نافذة المحاكي لم تُرسم بعد" }
            Bitmap.createBitmap(decorView.width, decorView.height, Bitmap.Config.ARGB_8888).also { capture ->
                instrumentation.runOnMainSync { decorView.draw(Canvas(capture)) }
            }
        }
        check(bitmap.width > 0 && bitmap.height > 0) { "لقطة شاشة المحاكي فارغة" }
        FileOutputStream(File(directory, name)).use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        }
        bitmap.recycle()
    }
}

@androidx.compose.runtime.Composable
private fun LiveOverlayShowcase() {
    Column(
        Modifier.fillMaxSize().background(Color(0xFF101722)).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("حالات الأيقونة العائمة", color = Color.White, style = MaterialTheme.typography.titleLarge)
        listOf(
            Triple("استماع", "≈", Color(0xFF168FD3)),
            Triple("تفكير", "◌", Color(0xFFD79B27)),
            Triple("تنفيذ · فتح واتساب", "✓", Color(0xFF15976C)),
        ).forEach { (label, glyph, color) ->
            Row(
                Modifier.fillMaxWidth().background(Color(0xFF1A2636), RoundedCornerShape(22.dp)).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(label, color = Color.White, fontSize = 14.sp)
                    if (label == "استماع") Text("أنت: افتح واتساب", color = Color(0xFFD0DAE7), fontSize = 12.sp)
                    if (label == "تفكير") Text("كبسولة شفافة تتلاشى تلقائياً", color = Color(0xFFD0DAE7), fontSize = 12.sp)
                }
                Box(Modifier.size(50.dp).background(color, CircleShape), contentAlignment = Alignment.Center) {
                    Text(glyph, color = Color.White, fontSize = 23.sp)
                }
            }
        }
        Spacer(Modifier.height(2.dp))
        Column(
            Modifier.fillMaxWidth().background(Color(0xFF172235), RoundedCornerShape(20.dp)).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf("كتم الميكروفون", "كتم صوت الرد", "فتح الإعدادات", "إيقاف الجلسة").forEach { label ->
                Text(label, Modifier.fillMaxWidth().background(Color(0xFF223149), RoundedCornerShape(13.dp)).padding(horizontal = 14.dp, vertical = 10.dp), color = Color.White)
            }
        }
    }
}
