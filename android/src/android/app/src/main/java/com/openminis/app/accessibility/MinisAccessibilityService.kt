package com.openminis.app.accessibility

import com.openminis.app.BuildConfig
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.Path
import android.hardware.HardwareBuffer
import android.os.Build
import android.os.Bundle
import android.os.DeadObjectException
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.content.Context
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo // nanoMuse: default-display windows for wireless pairing code reader
import androidx.annotation.RequiresApi
import com.openminis.app.logging.AppLogger
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow // nanoMuse: observe accessibility connection state
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import io.github.nanomuse.accessibility.AccessibilityServiceDiagnostics
import io.github.nanomuse.accessibility.AccessibilityServiceEndReason

// nanoMuse: persist only the exception class, never Binder text or screen content.
@PublishedApi
internal fun recordAccessibilityDiagnosticException(failure: Throwable) {
    runCatching { MinisAccessibilityService.recordDiagnosticException(failure) }
}

/**
 * MinisAccessibilityService — host-side AccessibilityService backing the
 * `android-a11y-cli` offload command. The user must enable it manually
 * under Settings → Accessibility; we never start it programmatically.
 */
// nanoMuse: contain stale Binder and OEM failures at the service boundary.
internal enum class AccessibilityConnection { CONNECTED, DISCONNECTED }

// nanoMuse: reject and release callback-owned results that arrive after timeout wins.
internal class OneShotCallbackResult<T>(initialValue: T) {
    private val lock = Any()
    private var completed = false
    private var value = initialValue

    fun complete(next: T, onRejected: (T) -> Unit = {}) {
        val accepted = synchronized(lock) {
            if (completed) false else {
                value = next
                completed = true
                true
            }
        }
        if (!accepted) onRejected(next)
    }

    fun get(): T = synchronized(lock) { value }
}

/** Catch Binder/OEM accessibility failures at the boundary instead of letting the service crash. */
internal inline fun <T> safeAccessibilityCall(defaultValue: T, block: () -> T): T = try {
    block()
} catch (failure: DeadObjectException) {
    recordAccessibilityDiagnosticException(failure)
    defaultValue
} catch (failure: SecurityException) {
    recordAccessibilityDiagnosticException(failure)
    defaultValue
} catch (failure: IllegalStateException) {
    recordAccessibilityDiagnosticException(failure)
    defaultValue
} catch (failure: OutOfMemoryError) {
    recordAccessibilityDiagnosticException(failure)
    defaultValue
} catch (failure: Exception) {
    recordAccessibilityDiagnosticException(failure)
    defaultValue
}

class MinisAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "MinisA11y"
        val SERVICE_ID = "${BuildConfig.APPLICATION_ID}/com.openminis.app.accessibility.MinisAccessibilityService" // nanoMuse: the applicationId is not the package
        private const val EVENT_RING_CAP = 1024
        // nanoMuse: keep accepting late callbacks so their HardwareBuffers can always be released.
        private val screenshotCallbackExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
            Thread(task, "MinisA11yScreenshotCallback").apply { isDaemon = true }
        }

        @Volatile
        private var _instance: MinisAccessibilityService? = null
        // nanoMuse: retain only application context so safe-call failures survive service rebinding.
        @Volatile private var diagnosticContext: Context? = null

        // nanoMuse: publish availability only after a real framework connection.
        private val _instanceFlow = MutableStateFlow<MinisAccessibilityService?>(null)
        val instanceFlow: StateFlow<MinisAccessibilityService?> = _instanceFlow.asStateFlow()
        private val _connection = MutableStateFlow(AccessibilityConnection.DISCONNECTED)
        internal val connection: StateFlow<AccessibilityConnection> = _connection.asStateFlow()

        fun getInstance(): MinisAccessibilityService? = _instance
            ?.takeIf { _connection.value == AccessibilityConnection.CONNECTED }

        internal fun recordDiagnosticException(failure: Throwable) {
            diagnosticContext?.let { context ->
                AccessibilityServiceDiagnostics.record(
                    context,
                    AccessibilityServiceEndReason.EXCEPTION,
                    failure.javaClass.simpleName,
                )
            }
        }
    }

    data class RecordedEvent(
        val type: String,
        val packageName: String?,
        val className: String?,
        val text: String?,
        val timestamp: Long,
    )

    private val eventRing = ConcurrentLinkedQueue<RecordedEvent>()
    private val eventListeners = CopyOnWriteArrayList<(RecordedEvent) -> Unit>()

    val nodeRegistry: NodeRegistry = NodeRegistry()

    // nanoMuse: track framework lifecycle rather than treating object creation as a connection.
    override fun onCreate() {
        super.onCreate()
        diagnosticContext = applicationContext
        AppLogger.info(TAG, "service created; awaiting framework connection")
    }

    private fun markConnection(state: AccessibilityConnection) {
        if (state == AccessibilityConnection.CONNECTED) {
            _connection.value = state
            _instance = this
            _instanceFlow.value = this
        } else if (_instance === this) {
            _connection.value = state
            _instanceFlow.value = null
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        markConnection(AccessibilityConnection.CONNECTED)
        // [T-android-a11y-miui-service-failure] Breadcrumb on (re)bind. On OEM
        // ROMs (MIUI etc.) the system kills + rebinds this service repeatedly,
        // surfacing "此服务出现故障"; a connect log lets us correlate a degraded
        // window in stall/diag logs with a kill/rebind. No self-restart logic —
        // remediation is the user whitelisting autostart + battery (see
        // SystemPermissionsScreen OEM guidance).
        AppLogger.info(TAG, "service connected (manufacturer=${android.os.Build.MANUFACTURER})")
        // [T-android-a11y-force-stop-recovery] Latch that the grant existed, so
        // a later absence can be recognized as a revocation rather than a
        // never-configured service. This is the one callback that only fires
        // when the user has genuinely granted it.
        try {
            AccessibilityRecoveryManager.markGranted(this)
            AccessibilityRecoveryManager.refreshRevokedState(this)
        } catch (t: Throwable) {
            AppLogger.warning(TAG, "markGranted failed: ${t.message}")
        }
    }

    // nanoMuse: contain event and listener failures so callbacks cannot crash the service.
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        safeAccessibilityCall(Unit) {
            val rec = RecordedEvent(
                type = AccessibilityEvent.eventTypeToString(event.eventType),
                packageName = event.packageName?.toString(),
                className = event.className?.toString(),
                text = event.text?.joinToString(" ") { it?.toString() ?: "" }?.takeIf { it.isNotBlank() },
                timestamp = System.currentTimeMillis(),
            )
            eventRing.offer(rec)
            while (eventRing.size > EVENT_RING_CAP) eventRing.poll()
            for (listener in eventListeners) safeAccessibilityCall(Unit) { listener(rec) }
        }
    }

    // nanoMuse: an interrupt pauses callbacks but does not mean Android unbound the service.
    override fun onInterrupt() {
        AppLogger.info(TAG, "service interrupted by framework; connection state unchanged")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        // nanoMuse: record the framework lifecycle reason before publishing disconnection.
        AccessibilityServiceDiagnostics.record(this, AccessibilityServiceEndReason.ON_UNBIND)
        markConnection(AccessibilityConnection.DISCONNECTED)
        AppLogger.warning(TAG, "service unbound by framework")
        // Returning true keeps the framework's rebind path available after an OEM
        // task-removal/unbind cycle (notably when the app is swiped from Recents).
        return safeAccessibilityCall(true) {
            super.onUnbind(intent)
            true
        }
    }

    override fun onRebind(intent: Intent?) {
        super.onRebind(intent)
        markConnection(AccessibilityConnection.CONNECTED)
        AppLogger.info(TAG, "service rebound by framework")
    }

    override fun onDestroy() {
        // nanoMuse: retain the last terminal lifecycle event without storing app screen data.
        AccessibilityServiceDiagnostics.record(this, AccessibilityServiceEndReason.ON_DESTROY)
        markConnection(AccessibilityConnection.DISCONNECTED)
        if (_instance === this) _instance = null
        super.onDestroy()
        eventRing.clear()
        nodeRegistry.clear()
        eventListeners.clear()
        AppLogger.info(TAG, "service destroyed")
    }

    // nanoMuse: read only default-display windows so pairing auto-read never mixes secondary displays.
    fun defaultDisplayWindows(): List<AccessibilityWindowInfo> = safeAccessibilityCall(emptyList()) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowsOnAllDisplays.get(Display.DEFAULT_DISPLAY)?.toList() ?: windows.orEmpty()
        } else {
            windows.orEmpty()
        }
    }

    fun snapshotEvents(): List<RecordedEvent> = eventRing.toList()

    fun addEventListener(listener: (RecordedEvent) -> Unit) {
        eventListeners.add(listener)
    }

    fun removeEventListener(listener: (RecordedEvent) -> Unit) {
        eventListeners.remove(listener)
    }

    // nanoMuse: guard every root lookup against stale accessibility nodes.
    fun rootNodes(): List<AccessibilityNodeInfo> = safeAccessibilityCall(emptyList()) {
        if (_connection.value != AccessibilityConnection.CONNECTED) return@safeAccessibilityCall emptyList()
        val out = ArrayList<AccessibilityNodeInfo>()
        safeAccessibilityCall(emptyList()) { windows?.toList().orEmpty() }.forEach { window ->
            safeAccessibilityCall<AccessibilityNodeInfo?>(null) { window.root }?.let(out::add)
        }
        if (out.isEmpty()) safeAccessibilityCall<AccessibilityNodeInfo?>(null) { rootInActiveWindow }?.let(out::add)
        out
    }

    /** Read-only local health check; counts nodes but never reads or logs their text/content. */
    fun countVisibleTreeNodes(maxNodes: Int = 500): Int {
        if (_connection.value != AccessibilityConnection.CONNECTED || maxNodes <= 0) return 0
        val pending = java.util.ArrayDeque<AccessibilityNodeInfo>()
        rootNodes().forEach(pending::addLast)
        var count = 0
        while (pending.isNotEmpty() && count < maxNodes) {
            val node = pending.removeFirst()
            count++
            val children = safeAccessibilityCall(0) { node.childCount }.coerceAtMost(maxNodes - count)
            for (index in 0 until children) {
                safeAccessibilityCall<AccessibilityNodeInfo?>(null) { node.getChild(index) }?.let(pending::addLast)
            }
            safeAccessibilityCall(Unit) { node.recycle() }
        }
        while (pending.isNotEmpty()) safeAccessibilityCall(Unit) { pending.removeFirst().recycle() }
        return count
    }

    // nanoMuse: guard window metadata reads against OEM and Binder failures.
    fun windowInfos(): List<Map<String, Any?>> {
        val out = ArrayList<Map<String, Any?>>()
        safeAccessibilityCall(Unit) {
            for (w in windows ?: emptyList()) {
                safeAccessibilityCall(Unit) { out.add(mapOf(
                    "windowId" to w.id,
                    "type" to when (w.type) {
                        android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION -> "application"
                        android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM -> "system"
                        android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "input_method"
                        android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "overlay"
                        else -> "other"
                    },
                    "title" to (w.title?.toString() ?: ""),
                    "focused" to w.isFocused,
                    "active" to w.isActive,
                )) }
            }
        }
        return out
    }

    // nanoMuse: return a safe empty foreground result when the service is unavailable.
    fun foregroundPackage(): Pair<String?, String?> = safeAccessibilityCall(null to null) {
        if (_connection.value != AccessibilityConnection.CONNECTED) return@safeAccessibilityCall null to null
        val r = rootInActiveWindow
        safeAccessibilityCall(null to null) { (r?.packageName?.toString()) to (r?.className?.toString()) }
    }

    // nanoMuse: fail gestures safely when the accessibility binder is stale.
    fun dispatchSimpleGesture(path: Path, startTime: Long, durationMs: Long, timeoutMs: Long = 5000): Boolean {
        if (_connection.value != AccessibilityConnection.CONNECTED) return false
        val stroke = safeAccessibilityCall<GestureDescription.StrokeDescription?>(null) {
            GestureDescription.StrokeDescription(path, startTime, durationMs)
        } ?: return false
        val gesture = safeAccessibilityCall<GestureDescription?>(null) {
            GestureDescription.Builder().addStroke(stroke).build()
        } ?: return false
        val done = java.util.concurrent.CountDownLatch(1)
        val ok = booleanArrayOf(false)
        val callback = object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { safeAccessibilityCall(Unit) { ok[0] = true; done.countDown() } }
            override fun onCancelled(g: GestureDescription?) { safeAccessibilityCall(Unit) { ok[0] = false; done.countDown() } }
        }
        safeAccessibilityCall(Unit) { Handler(Looper.getMainLooper()).post {
            val accepted = safeAccessibilityCall(false) { dispatchGesture(gesture, callback, null) }
            if (!accepted) done.countDown()
        } }
        return safeAccessibilityCall(false) { done.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS) && ok[0] }
    }

    // nanoMuse: guard multi-touch gesture dispatch and completion callbacks.
    fun dispatchPinch(cx: Float, cy: Float, scale: Float, durationMs: Long): Boolean = safeAccessibilityCall(false) {
        if (_connection.value != AccessibilityConnection.CONNECTED) return@safeAccessibilityCall false
        val initialOffset = 200f
        val finalOffset = (initialOffset * scale).coerceAtLeast(20f)
        val (s0, e0) = if (scale > 1f) {
            (cx - finalOffset to cy) to (cx - initialOffset to cy)
        } else {
            (cx - initialOffset to cy) to (cx - finalOffset to cy)
        }
        val (s1, e1) = if (scale > 1f) {
            (cx + finalOffset to cy) to (cx + initialOffset to cy)
        } else {
            (cx + initialOffset to cy) to (cx + finalOffset to cy)
        }
        val p0 = Path().apply { moveTo(s0.first, s0.second); lineTo(e0.first, e0.second) }
        val p1 = Path().apply { moveTo(s1.first, s1.second); lineTo(e1.first, e1.second) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p0, 0, durationMs))
            .addStroke(GestureDescription.StrokeDescription(p1, 0, durationMs))
            .build()
        val done = CountDownLatch(1)
        val ok = booleanArrayOf(false)
        val callback = object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { safeAccessibilityCall(Unit) { ok[0] = true; done.countDown() } }
            override fun onCancelled(g: GestureDescription?) { safeAccessibilityCall(Unit) { ok[0] = false; done.countDown() } }
        }
        safeAccessibilityCall(Unit) { Handler(Looper.getMainLooper()).post {
            val accepted = safeAccessibilityCall(false) { dispatchGesture(gesture, callback, null) }
            if (!accepted) done.countDown()
        } }
        safeAccessibilityCall(false) { done.await(durationMs + 2_000, TimeUnit.MILLISECONDS) && ok[0] }
    }

    /**
     * Result of [captureScreenshot]. On success [bitmap] is non-null and
     * caller is responsible for `bitmap.recycle()`.
     */
    data class ShotResult(
        val bitmap: Bitmap?,
        val errorCode: String? = null,
        val errorMessage: String? = null,
    )

    /**
     * Synchronously captures a system-wide screenshot via
     * `AccessibilityService.takeScreenshot` (API 30+). Blocks the calling
     * thread up to [timeoutMs]. Caller must check `Build.VERSION.SDK_INT`
     * before invoking — annotated `@RequiresApi(R)`.
     */
    // nanoMuse: close screenshot buffers and contain allocation failures.
    @RequiresApi(Build.VERSION_CODES.R)
    fun captureScreenshot(displayId: Int = Display.DEFAULT_DISPLAY, timeoutMs: Long = 5_000): ShotResult {
        if (_connection.value != AccessibilityConnection.CONNECTED) return ShotResult(null, "DISCONNECTED", "Accessibility service is not connected")
        val done = CountDownLatch(1)
        val resultGate = OneShotCallbackResult(
            ShotResult(null, "TIMEOUT", "takeScreenshot timed out")
        )
        try {
            takeScreenshot(displayId, screenshotCallbackExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    try {
                        val hwBuffer: HardwareBuffer = screenshot.hardwareBuffer
                        var bmp: Bitmap? = null
                        try {
                            val cs: ColorSpace? = screenshot.colorSpace
                            bmp = Bitmap.wrapHardwareBuffer(hwBuffer, cs)
                            val copied = bmp?.copy(Bitmap.Config.ARGB_8888, false)
                            val result = if (copied == null) {
                                ShotResult(null, "DECODE_FAILED", "wrapHardwareBuffer returned null or copy failed")
                            } else {
                                ShotResult(copied)
                            }
                            resultGate.complete(result) { late -> safeAccessibilityCall(Unit) { late.bitmap?.recycle() } }
                        } finally {
                            safeAccessibilityCall(Unit) { hwBuffer.close() }
                            safeAccessibilityCall(Unit) { bmp?.recycle() }
                        }
                    } catch (oom: OutOfMemoryError) {
                        resultGate.complete(ShotResult(null, "OUT_OF_MEMORY", "Not enough memory to copy the accessibility screenshot"))
                    } catch (t: Throwable) {
                        resultGate.complete(ShotResult(null, "DECODE_FAILED", "${t.javaClass.simpleName}: ${t.message ?: ""}"))
                    } finally {
                        done.countDown()
                    }
                }

                override fun onFailure(errorCode: Int) {
                    safeAccessibilityCall(Unit) { resultGate.complete(ShotResult(null, "TAKE_SCREENSHOT_FAILED", "takeScreenshot error code=$errorCode")) }
                    done.countDown()
                }
            })
            if (!done.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                resultGate.complete(ShotResult(null, "TIMEOUT", "takeScreenshot timed out")) { late ->
                    safeAccessibilityCall(Unit) { late.bitmap?.recycle() }
                }
                AppLogger.warning(TAG, "takeScreenshot timed out after ${timeoutMs}ms")
            }
        } catch (oom: OutOfMemoryError) {
            resultGate.complete(ShotResult(null, "OUT_OF_MEMORY", "Not enough memory to capture the accessibility screenshot"))
        } catch (t: Throwable) {
            resultGate.complete(ShotResult(null, "INTERNAL", "${t.javaClass.simpleName}: ${t.message ?: ""}"))
        }
        return resultGate.get()
    }

    // nanoMuse: contain stale-node errors when setting text.
    fun setNodeText(node: AccessibilityNodeInfo, text: String): Boolean = safeAccessibilityCall(false) {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }
}
