package com.openminis.app.live

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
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
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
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
    private val originalLocale = Locale.getDefault()
    private var originalActivityConfiguration: Configuration? = null
    private var originalTargetConfiguration: Configuration? = null

    @Suppress("DEPRECATION")
    private fun forceArabicResources() {
        val arabic = Locale.forLanguageTag("ar")
        Locale.setDefault(arabic)
        val activityResources = compose.activity.resources
        val targetResources = context.resources
        originalActivityConfiguration = Configuration(activityResources.configuration)
        originalTargetConfiguration = Configuration(targetResources.configuration)
        val configuration = Configuration(activityResources.configuration).apply {
            setLocale(arabic)
            setLayoutDirection(arabic)
        }
        activityResources.updateConfiguration(configuration, activityResources.displayMetrics)
        targetResources.updateConfiguration(configuration, targetResources.displayMetrics)
    }

    @After fun cleanUp() {
        compose.runOnIdle { scenario.intValue = 0 }
        compose.waitForIdle()
        compose.runOnIdle {
            LiveRegistry.controller?.stop()
            LiveRegistry.controller = null
            ChatViewModelStore.release(sessionId)
        }
        compose.runOnIdle {
            originalActivityConfiguration?.let {
                compose.activity.resources.updateConfiguration(it, compose.activity.resources.displayMetrics)
            }
            originalTargetConfiguration?.let {
                context.resources.updateConfiguration(it, context.resources.displayMetrics)
            }
        }
        if (db.isOpen) db.close()
        Locale.setDefault(originalLocale)
    }

    @Test fun captureFourArabicDarkScenarios() {
        compose.runOnIdle { forceArabicResources() }
        val outputDir = File(
            InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),
            "live-visual-artifacts",
        ).apply { mkdirs() }
        val chatRepository = ChatRepository(db.chatDao())
        val providerRepository = ProviderRepository(context)
        runBlocking {
            db.chatDao().insertSession(
                ChatSessionEntity(sessionId, modelId = "fixture", createdAt = 0, updatedAt = 0),
            )
        }

        compose.setContent {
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

        compose.waitForIdle()
        compose.onNodeWithText("مرحبًا بك في ALMUTABASIR").assertExists()
        compose.onNodeWithText("جيمني لايف").assertDoesNotExist()
        saveScreenshot(outputDir, "01-onboarding-login.png")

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

        compose.runOnIdle { scenario.intValue = 2 }
        compose.waitForIdle()
        compose.runOnIdle { ChatViewModelStore.release(sessionId) }
        compose.waitForIdle()
        LiveRegistry.controller?.stop()
        LiveRegistry.controller = null
        compose.onNodeWithText("مفتاح Gemini Live المستقل").assertExists()
        compose.onNodeWithText("صوت + شاشة").assertExists()
        compose.onNodeWithText("نص + شاشة فقط").assertExists()
        saveScreenshot(outputDir, "03-live-panel-key-permissions.png")
        compose.onNodeWithText("نص + شاشة فقط").performScrollTo()
        compose.onRoot().performTouchInput { swipeUp() }
        compose.waitForIdle()
        compose.onNodeWithText("اسألني أولاً للأفعال الحساسة").assertExists()
        saveScreenshot(outputDir, "03b-live-panel-modes-settings.png")

        compose.runOnIdle { scenario.intValue = 3 }
        compose.waitForIdle()
        compose.onNodeWithText("● مباشر").assertExists()
        compose.onNodeWithText("إيقاف").assertExists()
        saveScreenshot(outputDir, "04-live-active-controls.png")
    }

    private fun saveScreenshot(directory: File, name: String) {
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        FileOutputStream(File(directory, name)).use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        }
        bitmap.recycle()
    }
}
