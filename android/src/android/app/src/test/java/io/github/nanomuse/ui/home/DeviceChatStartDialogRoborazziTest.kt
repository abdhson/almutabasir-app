package io.github.nanomuse.ui.home

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.openminis.app.ui.theme.MinisTheme
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.nanomuse.hub.Device
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceChatStartDialogRoborazziTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun deviceChatStartDialog() {
        val devices = listOf(
            device("desk-a1b2c3", "Office desktop"),
            device("phone-d4e5f6", "Pixel phone", kind = "computer"),
        )

        compose.setContent {
            MinisTheme(darkTheme = false) {
                DeviceChatStartDialog(
                    devices = devices,
                    onLocal = {},
                    onDevice = {},
                    onDismiss = {},
                )
            }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage()
    }

    private fun device(id: String, name: String, kind: String = "computer") = Device(
        id = id,
        name = name,
        kind = kind,
        os = "",
        version = "",
        online = true,
        actions = listOf("task", "task.status"),
        lastSeen = 0,
    )
}
