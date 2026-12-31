package com.openminis.app.live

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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertRightPositionInRootIsEqualTo
import androidx.compose.ui.test.assertTopPositionInRootIsEqualTo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.ui.theme.MinisTheme
import io.github.nanomuse.ui.onboarding.FirstRunSetupScreen
import java.io.File
import java.io.FileOutputStream
import org.junit.Rule
import org.junit.Test

/** Compose screenshots for the four Live UI regressions; files are pulled by android.yml. */
class LiveVisualArtifactsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun captureFourArabicDarkScenarios() {
        val outputDir = File(
            InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),
            "live-visual-artifacts",
        ).apply { mkdirs() }

        compose.setContent {
            MinisTheme(darkTheme = true) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    FirstRunSetupScreen(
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
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("جيمني لايف").assertDoesNotExist()
        saveScreenshot(outputDir, "01-onboarding-login.png")

        compose.setContent {
            MinisTheme(darkTheme = true) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                        Row(
                            Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets(0.dp, 24.dp, 0.dp, 0.dp)).testTag("rtl-header"),
                            horizontalArrangement = Arrangement.Start,
                        ) {
                            LiveHeaderButton(onClick = {}, modifier = Modifier.testTag("live-header-button"))
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        val screenWidth = compose.activity.resources.configuration.screenWidthDp.dp
        compose.onNodeWithTag("live-header-button").assertRightPositionInRootIsEqualTo(screenWidth)
        compose.onNodeWithTag("live-header-button").assertTopPositionInRootIsEqualTo(24.dp)
        saveScreenshot(outputDir, "02-main-header-rtl.png")

        LiveRegistry.controller?.stop()
        LiveRegistry.controller = null
        compose.setContent {
            MinisTheme(darkTheme = true) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    LivePanel(activity = compose.activity, onDismiss = {})
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("مفتاح Gemini Live المستقل").assertExists()
        compose.onNodeWithText("صوت + شاشة").assertExists()
        compose.onNodeWithText("نص + شاشة فقط").assertExists()
        saveScreenshot(outputDir, "03-live-panel-key-permissions.png")

        compose.setContent {
            MinisTheme(darkTheme = true) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(16.dp)) {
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
