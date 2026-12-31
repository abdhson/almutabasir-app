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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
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
import io.github.nanomuse.ui.onboarding.FirstRunSetupScreen
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import java.util.concurrent.atomic.AtomicInteger
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Compose screenshots for the four Live UI regressions; files are pulled by android.yml. */
class LiveVisualArtifactsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val db by lazy { Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build() }
    private val sessionId = "live-visual-${UUID.randomUUID()}"
    private val scenario = mutableIntStateOf(0)
    private val apiStatus = AtomicInteger(200)
    private var previewController: LiveController? = null

    private fun makePreviewController(): LiveController {
        val fixture = """{"models":[
          {"name":"models/gemini-live-1","displayName":"Gemini Live 1","inputTokenLimit":100000,"outputTokenLimit":8000,"supportedGenerationMethods":["bidiGenerateContent"]},
          {"name":"models/gemini-transcribe-live-1","displayName":"Gemini Transcribe Live","supportedGenerationMethods":["bidiGenerateContent"]},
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
        if (db.isOpen) db.close()
    }

    @Test fun captureFourArabicDarkScenarios() {
        var diagnosticPhase = "prepare test fixtures"
        try {
        val arabic = Locale.forLanguageTag("ar")
        val arabicConfiguration = Configuration(context.resources.configuration).apply {
            setLocale(arabic)
            setLayoutDirection(arabic)
        }
        val arabicContext = context.createConfigurationContext(arabicConfiguration)
        val artifactBase = InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null)
            ?: InstrumentationRegistry.getInstrumentation().targetContext.filesDir
        val outputDir = File(artifactBase, "live-visual-artifacts").apply { mkdirs() }
        val chatRepository = ChatRepository(db.chatDao())
        val providerRepository = ProviderRepository(context)
        previewController = makePreviewController()
        LiveRegistry.controller = previewController
        runBlocking { previewController!!.loadSettings() }
        assertTrue("Encrypted preference fixture must initialize", runBlocking { previewController!!.saveIndependentKey("visual-test-placeholder") })
        runBlocking {
            db.chatDao().insertSession(
                ChatSessionEntity(sessionId, modelId = "fixture", createdAt = 0, updatedAt = 0),
            )
        }

        diagnosticPhase = "set Compose content and render welcome screen"
        compose.setContent {
            CompositionLocalProvider(
                LocalContext provides arabicContext,
                LocalActivityResultRegistryOwner provides compose.activity,
            ) {
                MinisTheme(darkTheme = true) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    when (scenario.intValue) {
                        0 -> FirstRunSetupScreen(
                            agentName = "المتبصر",
                            signedIn = false,
                            hasGroups = false,
                            onSignIn = {},
                            onAddProvider = {},
                            onSelectModels = {},
                            onStart = {},
                            onSettings = {},
                            hasProviders = false,
                        )

                        1 -> ChatScreen(
                            sessionId = sessionId,
                            chatRepository = chatRepository,
                            providerRepository = providerRepository,
                            onBack = {},
                            nmHome = NmHomeChrome(isMainChat = true, onOpenDrawer = {}, onOpenLive = {}),
                        )

                        2 -> LivePanel(activity = compose.activity, onDismiss = {})

                        3 -> Column(
                            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(16.dp),
                        ) {
                            LiveActiveStateCard(
                                audioEnabled = true,
                                microphoneMuted = false,
                                onStop = {},
                                onToggleMicrophone = {},
                            )
                        }
                    }
                    }
                }
            }
        }

        compose.waitForIdle()
        compose.onNodeWithText("مرحبًا بك في ALMUTABASIR").assertExists()
        compose.onNodeWithText("جيمني لايف").assertDoesNotExist()
        saveScreenshot(outputDir, "01-onboarding-login.png")

        diagnosticPhase = "switch to main chat and find Live header button"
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

        diagnosticPhase = "switch to Live panel and verify initial controls"
        compose.runOnIdle { scenario.intValue = 2 }
        compose.waitForIdle()
        compose.onNodeWithText("مفتاح Gemini Live المستقل").assertExists()
        compose.onNodeWithText("صوت + شاشة").assertExists()
        compose.onNodeWithText("نص + شاشة فقط").assertExists()
        compose.waitUntil(15_000) { previewController?.keyStatusText == "صالح ومرتبط" }
        saveScreenshot(outputDir, "03-live-panel-key-permissions.png")

        diagnosticPhase = "open model picker and capture it"
        compose.onNodeWithTag("live-model-picker").performScrollTo().performClick()
        compose.onNodeWithText("اختيار نموذج Gemini").assertExists()
        compose.onNodeWithText("نماذج Live المتوافقة مع BidiGenerateContent (1)").assertExists()
        compose.onNodeWithText("نماذج التفريغ الصوتي فقط (1)").assertExists()
        compose.onNodeWithText("نماذج Live Interactions فقط — لا تدعم BidiGenerateContent (1)").assertExists()
        compose.onNodeWithText("Gemini Live 1").assertExists()
        saveScreenshot(outputDir, "03c-live-model-picker-open.png")
        diagnosticPhase = "select Bidi model to close model picker normally"
        compose.onNodeWithText("Gemini Live 1").performClick()
        compose.waitForIdle()
        diagnosticPhase = "verify Compose root after model selection"
        compose.onRoot().assertExists()
        diagnosticPhase = "verify selected Bidi model state"
        assertTrue("Bidi model selection must update the controller", previewController?.model?.removePrefix("models/") == "gemini-live-1")

        diagnosticPhase = "scroll to LOW thinking chip"
        compose.onNodeWithText("LOW · أدوات أدق").performScrollTo()
        diagnosticPhase = "toggle audio and screen mode"
        compose.onNodeWithText("صوت + شاشة").performScrollTo().performClick()
        diagnosticPhase = "select LOW thinking level"
        compose.onNodeWithText("LOW · أدوات أدق").performScrollTo().performClick()
        diagnosticPhase = "capture mode and thinking contrast"
        saveScreenshot(outputDir, "03d-live-mode-thinking-contrast.png")
        compose.waitForIdle()
        diagnosticPhase = "verify sensitive-action prompt"
        compose.onNodeWithText("اسألني أولاً للأفعال الحساسة").assertExists()
        saveScreenshot(outputDir, "03b-live-panel-modes-settings.png")

        diagnosticPhase = "expand diagnostics and capture ready/error states"
        compose.onNodeWithText("آخر أحداث الاتصال").performScrollTo()
        compose.onNodeWithText("عرض").performClick()
        saveScreenshot(outputDir, "03e-live-diagnostics-ready.png")
        apiStatus.set(403)
        runBlocking { previewController!!.refreshModels() }
        compose.waitUntil(15_000) { previewController?.keyStatusText == "غير صالح (401/403)" }
        compose.waitForIdle()
        saveScreenshot(outputDir, "03f-live-diagnostics-error.png")

        diagnosticPhase = "switch to active-session controls"
        compose.runOnIdle { scenario.intValue = 3 }
        compose.waitForIdle()
        compose.onNodeWithText("● مباشر").assertExists()
        compose.onNodeWithText("إيقاف").assertExists()
        saveScreenshot(outputDir, "04-live-active-controls.png")
        } catch (failure: Throwable) {
            val causeType = failure.cause?.javaClass?.simpleName ?: "none"
            throw AssertionError("Live visual artifact test failed during: $diagnosticPhase (cause=$causeType)", failure)
        }
    }

    private fun saveScreenshot(directory: File, name: String) {
        compose.waitForIdle()
        val decorView = compose.activity.window.decorView
        check(decorView.width > 0 && decorView.height > 0) { "نافذة المحاكي لم تُرسم بعد" }
        val bitmap = Bitmap.createBitmap(decorView.width, decorView.height, Bitmap.Config.ARGB_8888)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            decorView.draw(Canvas(bitmap))
        }
        FileOutputStream(File(directory, name)).use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        }
        bitmap.recycle()
    }
}
