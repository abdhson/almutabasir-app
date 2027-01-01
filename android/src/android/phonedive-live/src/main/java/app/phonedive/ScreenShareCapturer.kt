package app.phonedive

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.view.Surface
import org.webrtc.CapturerObserver
import org.webrtc.SurfaceTextureHelper
import org.webrtc.ThreadUtils
import java.util.concurrent.Callable

/**
 * Sends the shared screen to WebRTC through one [VirtualDisplay] for the whole session.
 *
 * Android 14 and later stop a [MediaProjection] when an app creates a second virtual display on it.
 * `org.webrtc.ScreenCapturerAndroid.changeCaptureFormat` does exactly that, so [resize] changes the
 * size of the display that already exists.
 */
class ScreenShareCapturer(
    private val context: Context,
    private val permission: Intent,
    private val helper: SurfaceTextureHelper,
    private val observer: CapturerObserver,
    private val callback: MediaProjection.Callback,
) {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var surface: Surface? = null
    private var size = 0 to 0

    fun start(width: Int, height: Int) = onCaptureThread {
        val shared = checkNotNull(
            context.getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, permission)
        ) { "Android gave no screen share" }
        projection = shared
        shared.registerCallback(callback, helper.handler)
        helper.setTextureSize(width, height)
        val target = Surface(helper.surfaceTexture)
        surface = target
        size = width to height
        display = checkNotNull(
            shared.createVirtualDisplay(
                "PhoneDive-Skydive", width, height, DPI,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION,
                target, null, null,
            )
        ) { "Android gave no virtual display" }
        observer.onCapturerStarted(true)
        helper.startListening(observer::onFrameCaptured)
    }

    /** Returns false when the size is the same or nothing is shared. */
    fun resize(width: Int, height: Int): Boolean = onCaptureThread {
        val current = display
        if (current == null || size == width to height) return@onCaptureThread false
        size = width to height
        helper.setTextureSize(width, height)
        current.resize(width, height, DPI)
        true
    }

    /** Sends the current picture again. A still screen gives no new pictures by itself. */
    fun repeatFrame() = helper.forceFrame()

    fun stop() = onCaptureThread {
        helper.stopListening()
        if (display != null) observer.onCapturerStopped()
        display?.release()
        display = null
        surface?.release()
        surface = null
        projection?.let {
            it.unregisterCallback(callback)
            it.stop()
        }
        projection = null
    }

    private fun <T> onCaptureThread(block: () -> T): T =
        ThreadUtils.invokeAtFrontUninterruptibly(helper.handler, Callable { block() })

    private companion object {
        const val DPI = 400
    }
}
