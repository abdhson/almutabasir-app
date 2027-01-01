package com.openminis.app.live

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import com.openminis.app.accessibility.MinisAccessibilityService
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/** Accessibility-first capture. Frames stay in memory and never touch persistent storage. */
class LiveScreenCapture internal constructor(
    private val context: Context,
    private val resultCode: Int? = null,
    private val data: Intent? = null,
    private val onFrame: (ByteArray, Boolean) -> Unit,
    private val onStopped: () -> Unit = {},
    private val uiTreeProvider: () -> UiTreeSnapshot? = { null },
    private val setOfMarkEnabled: () -> Boolean = { true },
    private val onDiagnostic: (String) -> Unit = {},
    private val onBeforeCapture: () -> Unit = {},
) {
    private val worker = HandlerThread("GeminiLiveScreenCapture").apply { start() }
    private val handler = Handler(worker.looper)
    private val accessibility = MinisAccessibilityService.getInstance()
    @Volatile private var projection: MediaProjection? = null
    @Volatile private var reader: ImageReader? = null
    @Volatile private var virtualDisplay: VirtualDisplay? = null
    private val closed = AtomicBoolean(false)
    private var forceNext = true
    private var lastCaptureAt = 0L
    private var lastFrameAt = 0L
    private var lastDigest: ByteArray? = null
    private var lastFrame: ByteArray? = null
    private var rateLimitFailures = 0
    private val pendingFrameCallbacks = ArrayList<(Long, String) -> Unit>()
    private var projectionCallback: MediaProjection.Callback? = null
    private var projectionDensityDpi = 0
    private var projectionWidth = 0
    private var projectionHeight = 0

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && accessibility != null) {
            onDiagnostic("التقاط الشاشة: a11y أساسي")
            scheduleAccessibilityCapture(0L)
        } else {
            startProjectionFallback()
        }
    }

    /** Schedule an immediate post-action frame, still subject to the hard 1 FPS cap. */
    fun requestFrameAfterAction(onComplete: ((Long, String) -> Unit)? = null) {
        if (closed.get()) {
            onComplete?.invoke(0L, "unavailable")
            return
        }
        handler.post {
            onComplete?.let(pendingFrameCallbacks::add)
            forceNext = true
            if (projection != null) consumeProjectionFrame() else scheduleAccessibilityCapture(0L)
        }
    }

    private fun scheduleAccessibilityCapture(delayMs: Long) {
        if (closed.get() || projection != null) return
        handler.removeCallbacks(accessibilityCapture)
        handler.postDelayed(accessibilityCapture, delayMs.coerceAtLeast(0L))
    }

    private val accessibilityCapture = Runnable {
        if (closed.get() || projection != null) return@Runnable
        val service = accessibility
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || service == null) {
            startProjectionFallback()
            return@Runnable
        }
        val now = SystemClock.elapsedRealtime()
        val sinceCapture = now - lastCaptureAt
        if (sinceCapture < MIN_FRAME_INTERVAL_MS) {
            scheduleAccessibilityCapture(MIN_FRAME_INTERVAL_MS - sinceCapture)
            return@Runnable
        }
        lastCaptureAt = now
        runCatching { onBeforeCapture() }
        val frameStarted = SystemClock.elapsedRealtime()
        val shot = service.captureScreenshot(timeoutMs = SCREENSHOT_TIMEOUT_MS)
        val bitmap = shot.bitmap
        if (bitmap != null) {
            rateLimitFailures = 0
            try {
                val (bytes, digest) = encodeFrame(bitmap)
                emitFrame(bytes, digest, SystemClock.elapsedRealtime() - frameStarted, "a11y")
            } finally { runCatching { bitmap.recycle() } }
        } else {
            val rateLimited = shot.rateLimited
            if (rateLimited) rateLimitFailures++
            onDiagnostic(if (rateLimited) "takeScreenshot محدود زمنياً؛ إعادة المحاولة مع حفظ آخر إطار" else "takeScreenshot تعذر؛ ${shot.errorCode ?: "unknown"}")
            if (projection != null) {
                consumeProjectionFrame()
            } else if ((rateLimitFailures >= MAX_RATE_LIMIT_FAILURES || !rateLimited) && resultCode != null && data != null) {
                startProjectionFallback()
            } else {
                emitLastFrameIfDue()
                scheduleAccessibilityCapture(if (rateLimited) RATE_LIMIT_RETRY_MS else CAPTURE_RETRY_MS)
            }
        }
        if (bitmap != null && !closed.get() && projection == null) scheduleAccessibilityCapture(POLL_INTERVAL_MS)
    }

    private fun encodeFrame(source: Bitmap): Pair<ByteArray, ByteArray> {
        val target = LiveFrameGeometry.scaledSize(source.width, source.height, MAX_SIDE)
        val targetWidth = target.width
        val targetHeight = target.height
        var scaled: Bitmap? = null
        var marked: Bitmap? = null
        try {
            val base = if (targetWidth == source.width && targetHeight == source.height) source else {
                Bitmap.createScaledBitmap(source, targetWidth, targetHeight, true).also { scaled = it }
            }
            val outputBitmap = if (setOfMarkEnabled()) {
                base.copy(Bitmap.Config.ARGB_8888, true).also { marked = it }
            } else base
            if (outputBitmap !== base) drawSetOfMark(outputBitmap)
            val out = ByteArrayOutputStream()
            check(outputBitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) { "jpeg_compress_failed" }
            val bytes = out.toByteArray()
            return bytes to sampledDigest(outputBitmap)
        } finally {
            runCatching { marked?.recycle() }
            runCatching { scaled?.recycle() }
        }
    }

    private fun drawSetOfMark(bitmap: Bitmap) {
        val snapshot = runCatching(uiTreeProvider).getOrNull() ?: return
        if (snapshot.width <= 0 || snapshot.height <= 0) return
        val target = LiveFrameGeometry.Size(bitmap.width, bitmap.height)
        val sx = bitmap.width / snapshot.width.toFloat()
        val sy = bitmap.height / snapshot.height.toFloat()
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = (13f * density * min(sx, sy)).coerceIn(9f, 17f)
            textAlign = Paint.Align.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(225, 8, 12, 18); style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 193, 54)
            style = Paint.Style.STROKE
            strokeWidth = max(1f, density * min(sx, sy))
        }
        val canvas = Canvas(bitmap)
        snapshot.markedItems.take(MAX_MARKS).forEach { item ->
            val scaled = LiveFrameGeometry.scaleBounds(item.bounds, snapshot.width, snapshot.height, target)
            val left = scaled.left
            val top = scaled.top
            val badgeHeight = max(19f, textPaint.textSize + 7f)
            val badgeWidth = max(24f, textPaint.measureText(item.id) + 12f)
            val x = left.coerceIn(0f, (bitmap.width - badgeWidth).coerceAtLeast(0f))
            val y = top.coerceIn(0f, (bitmap.height - badgeHeight).coerceAtLeast(0f))
            val rect = RectF(x, y, x + badgeWidth, y + badgeHeight)
            canvas.drawRoundRect(rect, badgeHeight * 0.24f, badgeHeight * 0.24f, fill)
            canvas.drawRoundRect(rect, badgeHeight * 0.24f, badgeHeight * 0.24f, stroke)
            val baseline = rect.centerY() - (textPaint.ascent() + textPaint.descent()) / 2f
            canvas.drawText(item.id, rect.centerX(), baseline, textPaint)
        }
    }

    private fun sampledDigest(bitmap: Bitmap): ByteArray {
        val side = 32
        val samples = IntArray(side * side)
        for (row in 0 until side) for (column in 0 until side) {
            val x = (column.toLong() * bitmap.width / side).toInt().coerceAtMost(bitmap.width - 1)
            val y = (row.toLong() * bitmap.height / side).toInt().coerceAtMost(bitmap.height - 1)
            samples[row * side + column] = bitmap.getPixel(x, y)
        }
        val bytes = ByteBuffer.allocate(samples.size * Int.SIZE_BYTES)
        samples.forEach(bytes::putInt)
        return MessageDigest.getInstance("SHA-256").digest(bytes.array())
    }

    private fun emitFrame(bytes: ByteArray, digest: ByteArray, frameMs: Long, source: String) {
        if (closed.get()) return
        val now = SystemClock.elapsedRealtime()
        val changed = lastDigest?.contentEquals(digest) != true
        if ((changed || forceNext) && now - lastFrameAt >= MIN_FRAME_INTERVAL_MS) {
            lastFrameAt = now
            lastDigest = digest
            lastFrame = bytes
            forceNext = false
            onFrame(bytes, changed)
            onDiagnostic("frame=${frameMs}ms ($source)")
            completeFrameCallbacks(frameMs, source)
        } else if (forceNext && now - lastFrameAt < MIN_FRAME_INTERVAL_MS) {
            if (projection == null) scheduleAccessibilityCapture(MIN_FRAME_INTERVAL_MS - (now - lastFrameAt))
        }
    }

    private fun completeFrameCallbacks(frameMs: Long, source: String) {
        val callbacks = pendingFrameCallbacks.toList()
        pendingFrameCallbacks.clear()
        callbacks.forEach { callback -> runCatching { callback(frameMs, source) } }
    }

    private fun emitLastFrameIfDue() {
        val bytes = lastFrame ?: return
        val now = SystemClock.elapsedRealtime()
        if (forceNext && now - lastFrameAt >= MIN_FRAME_INTERVAL_MS && !closed.get()) {
            lastFrameAt = now
            forceNext = false
            onFrame(bytes, false)
            onDiagnostic("أُعيد آخر إطار صالح (a11y)")
            completeFrameCallbacks(0L, "a11y")
        }
    }

    private fun startProjectionFallback() {
        if (closed.get() || projection != null) return
        val code = resultCode
        val intent = data
        if (code == null || intent == null) {
            onDiagnostic("لا يتوفر إذن MediaProjection؛ يستمر انتظار لقطة Accessibility")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && accessibility != null) scheduleAccessibilityCapture(CAPTURE_RETRY_MS)
            else runCatching(onStopped)
            return
        }
        try {
            val manager = requireNotNull(context.getSystemService(MediaProjectionManager::class.java))
            val active = requireNotNull(manager.getMediaProjection(code, intent))
            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    if (!closed.get()) {
                        runCatching(onStopped)
                        close()
                    }
                }
                override fun onCapturedContentResize(width: Int, height: Int) {
                    if (Build.VERSION.SDK_INT >= 34 && width > 0 && height > 0) handler.post { resizeProjection(width, height) }
                }
            }
            // Android 14+ requires a callback to be registered before createVirtualDisplay().
            projection = active
            active.registerCallback(callback, handler)
            projectionCallback = callback
            val metrics = displayMetrics()
            projectionWidth = metrics.widthPixels.coerceAtLeast(1)
            projectionHeight = metrics.heightPixels.coerceAtLeast(1)
            projectionDensityDpi = metrics.densityDpi
            createReaderAndDisplay(projectionWidth, projectionHeight)
            onDiagnostic("التقاط احتياطي: projection")
        } catch (_: Exception) {
            projectionCallback?.let { callback -> runCatching { projection?.unregisterCallback(callback) } }
            projectionCallback = null
            runCatching { virtualDisplay?.release() }
            virtualDisplay = null
            runCatching { reader?.setOnImageAvailableListener(null, null) }
            runCatching { reader?.close() }
            reader = null
            runCatching { projection?.stop() }
            projection = null
            onDiagnostic("تعذر تشغيل MediaProjection الاحتياطي")
            runCatching(onStopped)
        }
    }

    private fun displayMetrics(): DisplayMetrics {
        val manager = context.getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = manager.maximumWindowMetrics.bounds
            return DisplayMetrics().apply {
                widthPixels = bounds.width().coerceAtLeast(1)
                heightPixels = bounds.height().coerceAtLeast(1)
                densityDpi = context.resources.displayMetrics.densityDpi
            }
        }
        return DisplayMetrics().also {
            @Suppress("DEPRECATION")
            manager.defaultDisplay.getRealMetrics(it)
        }
    }

    private fun createReaderAndDisplay(width: Int, height: Int) {
        val active = projection ?: return
        val nextReader = ImageReader.newInstance(width, height, android.graphics.PixelFormat.RGBA_8888, 2)
        nextReader.setOnImageAvailableListener({ consumeProjectionFrame() }, handler)
        val oldReader = reader
        reader = nextReader
        val display = virtualDisplay
        if (display == null) {
            virtualDisplay = active.createVirtualDisplay(
                "GeminiLive", width, height, projectionDensityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, nextReader.surface, null, handler,
            ) ?: throw IllegalStateException("MediaProjection did not create a virtual display")
        } else {
            display.resize(width, height, projectionDensityDpi)
            display.setSurface(nextReader.surface)
        }
        oldReader?.setOnImageAvailableListener(null, null)
        oldReader?.close()
    }

    private fun resizeProjection(width: Int, height: Int) {
        if (closed.get() || projection == null || (width == projectionWidth && height == projectionHeight)) return
        projectionWidth = width
        projectionHeight = height
        try { createReaderAndDisplay(width, height) } catch (_: Exception) { onDiagnostic("تعذر تحديث أبعاد MediaProjection") }
    }

    private fun consumeProjectionFrame() {
        if (closed.get()) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastCaptureAt < MIN_FRAME_INTERVAL_MS) return
        lastCaptureAt = now
        val image = runCatching { reader?.acquireLatestImage() }.getOrNull() ?: return
        var padded: Bitmap? = null
        var cropped: Bitmap? = null
        try {
            val plane = image.planes[0]
            val paddedWidth = image.width + (plane.rowStride - plane.pixelStride * image.width) / plane.pixelStride
            padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
            padded.copyPixelsFromBuffer(plane.buffer)
            val source = if (paddedWidth == image.width) padded else Bitmap.createBitmap(padded, 0, 0, image.width, image.height).also { cropped = it }
            val (bytes, digest) = encodeFrame(source)
            emitFrame(bytes, digest, SystemClock.elapsedRealtime() - lastCaptureAt, "projection")
        } catch (_: Exception) {
            onDiagnostic("تعذر ضغط إطار MediaProjection")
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
        handler.removeCallbacks(accessibilityCapture)
        runCatching { reader?.setOnImageAvailableListener(null, null) }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { reader?.close() }
        reader = null
        projectionCallback?.let { callback -> runCatching { projection?.unregisterCallback(callback) } }
        projectionCallback = null
        runCatching { projection?.stop() }
        projection = null
        lastFrame = null
        lastDigest = null
        pendingFrameCallbacks.clear()
        worker.quitSafely()
    }

    companion object {
        private const val MAX_SIDE = 768
        private const val MAX_MARKS = 32
        private const val JPEG_QUALITY = 60
        private const val MIN_FRAME_INTERVAL_MS = 1_000L
        private const val POLL_INTERVAL_MS = 250L
        private const val RATE_LIMIT_RETRY_MS = 300L
        private const val CAPTURE_RETRY_MS = 700L
        private const val SCREENSHOT_TIMEOUT_MS = 2_500L
        private const val MAX_RATE_LIMIT_FAILURES = 3
    }
}
