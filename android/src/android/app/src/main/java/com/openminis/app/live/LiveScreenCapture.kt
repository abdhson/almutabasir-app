package com.openminis.app.live

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/** User-consented screen capture. Frames are compressed in memory and never written to disk. */
class LiveScreenCapture(
    private val context: Context,
    resultCode: Int,
    data: Intent,
    private val onFrame: (ByteArray, changed: Boolean) -> Unit,
    private val onStopped: () -> Unit = {},
) {
    private val worker = HandlerThread("GeminiLiveScreenCapture").apply { start() }
    private val handler = Handler(worker.looper)
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    @Volatile private var virtualDisplay: VirtualDisplay? = null
    private var lastAt = 0L
    private var lastDigest: ByteArray? = null
    private var forceNext = false
    private val closed = AtomicBoolean(false)

    init {
        try {
            val manager = requireNotNull(context.getSystemService(MediaProjectionManager::class.java))
            val activeProjection = requireNotNull(manager.getMediaProjection(resultCode, data))
            projection = activeProjection
            val metrics = DisplayMetrics().also {
                @Suppress("DEPRECATION")
                context.getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(it)
            }
            val width = metrics.widthPixels.coerceAtMost(1280).coerceAtLeast(1)
            val height = (metrics.heightPixels * width.toFloat() / metrics.widthPixels.coerceAtLeast(1)).toInt().coerceAtLeast(1)
            val imageReader = ImageReader.newInstance(width, height, android.graphics.PixelFormat.RGBA_8888, 2)
            reader = imageReader
            // Android 14+ requires the callback to be registered before createVirtualDisplay().
            activeProjection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    if (!closed.get()) {
                        runCatching(onStopped)
                        close()
                    }
                }
            }, handler)
            imageReader.setOnImageAvailableListener({ consume() }, handler)
            virtualDisplay = activeProjection.createVirtualDisplay(
                "GeminiLive",
                width,
                height,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.surface,
                null,
                handler,
            ) ?: throw IllegalStateException("MediaProjection did not create a virtual display")
        } catch (failure: Throwable) {
            closed.set(true)
            releaseResources()
            throw failure
        }
    }

    fun requestFrameAfterAction() {
        if (!closed.get()) handler.post { forceNext = true }
    }

    private fun consume() {
        if (closed.get()) return
        val image = runCatching { reader?.acquireLatestImage() }.getOrNull() ?: return
        var padded: Bitmap? = null
        var cropped: Bitmap? = null
        try {
            val plane = image.planes[0]
            val paddedWidth = image.width + (plane.rowStride - plane.pixelStride * image.width) / plane.pixelStride
            padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
            padded.copyPixelsFromBuffer(plane.buffer)
            val bitmap = if (paddedWidth == image.width) padded else {
                Bitmap.createBitmap(padded, 0, 0, image.width, image.height).also { cropped = it }
            }
            val out = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 55, out)) return
            val bytes = out.toByteArray()
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val now = System.currentTimeMillis()
            val changed = lastDigest?.contentEquals(digest) != true
            if ((changed || forceNext) && now - lastAt >= MIN_FRAME_INTERVAL_MS && !closed.get()) {
                lastAt = now
                lastDigest = digest
                forceNext = false
                onFrame(bytes, changed)
            }
        } catch (_: Exception) {
            // A bad frame is dropped; image and bitmaps are still released below.
        } finally {
            runCatching { cropped?.recycle() }
            runCatching { padded?.recycle() }
            runCatching { image.close() }
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        val release = { releaseResources() }
        if (Looper.myLooper() == worker.looper) release() else handler.post(release)
    }

    private fun releaseResources() {
        runCatching { reader?.setOnImageAvailableListener(null, null) }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { reader?.close() }
        reader = null
        runCatching { projection?.stop() }
        projection = null
        worker.quitSafely()
    }

    companion object { private const val MIN_FRAME_INTERVAL_MS = 1_000L }
}
