package com.openminis.app.live

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/** User-consented screen capture. Frames are compressed in memory and never written to disk. */
class LiveScreenCapture(
    private val context: Context,
    resultCode: Int,
    data: Intent,
    private val onFrame: (ByteArray, changed: Boolean) -> Unit,
) {
    private val projection: MediaProjection
    private val reader: ImageReader
    private val handler = Handler(Looper.getMainLooper())
    private var lastAt = 0L
    private var lastDigest: String? = null
    private var forceNext = false

    init {
        val manager = context.getSystemService(MediaProjectionManager::class.java)
        projection = requireNotNull(manager.getMediaProjection(resultCode, data))
        val metrics = DisplayMetrics().also { context.getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(it) }
        val width = metrics.widthPixels.coerceAtMost(1280)
        val height = (metrics.heightPixels * width.toFloat() / metrics.widthPixels).toInt().coerceAtLeast(1)
        reader = ImageReader.newInstance(width, height, android.graphics.PixelFormat.RGBA_8888, 2)
        projection.registerCallback(object : MediaProjection.Callback() { override fun onStop() { close() } }, handler)
        reader.setOnImageAvailableListener({ consume() }, handler)
        projection.createVirtualDisplay("GeminiLive", width, height, metrics.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, handler)
    }

    fun requestFrameAfterAction() { forceNext = true }

    private fun consume() {
        val image = reader.acquireLatestImage() ?: return
        try {
            val plane = image.planes[0]
            val bitmap = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
            bitmap.copyPixelsFromBuffer(plane.buffer)
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 55, out)
            bitmap.recycle()
            val bytes = out.toByteArray()
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val now = System.currentTimeMillis()
            val changed = digest != lastDigest
            if ((changed || forceNext) && now - lastAt >= 1000L) {
                lastAt = now; lastDigest = digest; forceNext = false; onFrame(bytes, changed)
            }
        } finally { image.close() }
    }

    fun close() { runCatching { reader.close() }; runCatching { projection.stop() } }
}
