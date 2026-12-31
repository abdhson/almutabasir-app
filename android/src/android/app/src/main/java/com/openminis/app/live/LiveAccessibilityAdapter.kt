package com.openminis.app.live

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import com.openminis.app.accessibility.GestureDispatchResult
import com.openminis.app.accessibility.MinisAccessibilityService
import org.json.JSONObject
import java.util.ArrayDeque

internal fun gestureResultError(result: GestureDispatchResult?): String? = when (result) {
    GestureDispatchResult.COMPLETED -> null
    GestureDispatchResult.CANCELLED -> "gesture_cancelled"
    GestureDispatchResult.TIMEOUT -> "gesture_timeout"
    GestureDispatchResult.REJECTED -> "gesture_rejected"
    GestureDispatchResult.DISCONNECTED -> "gesture_disconnected"
    null -> "gesture_rejected"
}

/** Coordinates in tool requests are normalized 0..1000, never pixels from a JPEG. */
object LiveCoordinateMapper {
    data class PixelPoint(val x: Float, val y: Float)

    fun map(normalizedX: Double, normalizedY: Double, displayWidthPx: Int, displayHeightPx: Int): PixelPoint {
        require(displayWidthPx > 0 && displayHeightPx > 0) { "Display dimensions must be positive" }
        val x = normalizedX.coerceIn(0.0, 1000.0) / 1000.0 * (displayWidthPx - 1).coerceAtLeast(0)
        val y = normalizedY.coerceIn(0.0, 1000.0) / 1000.0 * (displayHeightPx - 1).coerceAtLeast(0)
        return LiveCoordinateMapper.PixelPoint(x.toFloat(), y.toFloat())
    }
}

/** Thin adapter over the already-installed AccessibilityService; it owns no second action path. */
class LiveAccessibilityAdapter(private val context: Context) {
    private fun service(): MinisAccessibilityService? = MinisAccessibilityService.getInstance()

    private fun displaySizePx(): Pair<Int, Int> {
        val metrics = DisplayMetrics()
        val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        return metrics.widthPixels.coerceAtLeast(1) to metrics.heightPixels.coerceAtLeast(1)
    }

    private fun point(value: JSONObject, svc: MinisAccessibilityService): LiveCoordinateMapper.PixelPoint? {
        val point = value.optJSONObject("point") ?: value
        if (point.has("x") && point.has("y")) {
            val (width, height) = displaySizePx()
            return LiveCoordinateMapper.map(point.optDouble("x", 500.0), point.optDouble("y", 500.0), width, height)
        }
        val target = value.optJSONObject("target") ?: value
        val text = target.optString("text").takeIf(String::isNotBlank)
        val description = target.optString("contentDescription").takeIf(String::isNotBlank)
        if (text == null && description == null) return null
        val bounds = findTargetBounds(svc, text, description) ?: return null
        return LiveCoordinateMapper.PixelPoint((bounds.left + bounds.right) / 2f, (bounds.top + bounds.bottom) / 2f)
    }

    /** Selection is local to the current accessibility tree; no matched labels or bounds are logged. */
    private fun findTargetBounds(
        svc: MinisAccessibilityService,
        text: String?,
        description: String?,
    ): Rect? {
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        svc.rootNodes().forEach(pending::addLast)
        var match: Rect? = null
        while (pending.isNotEmpty()) {
            val node = pending.removeFirst()
            try {
                val nodeText = node.text?.toString()
                val nodeDescription = node.contentDescription?.toString()
                val matches = (text != null && nodeText.equals(text, ignoreCase = true)) ||
                    (description != null && nodeDescription.equals(description, ignoreCase = true))
                if (matches) {
                    val bounds = Rect()
                    node.getBoundsInScreen(bounds)
                    if (!bounds.isEmpty) {
                        match = bounds
                        break
                    }
                }
                for (index in 0 until node.childCount) node.getChild(index)?.let(pending::addLast)
            } catch (_: Exception) {
                // OEM accessibility nodes can become stale while traversing; skip safely.
            } finally {
                runCatching { node.recycle() }
            }
        }
        while (pending.isNotEmpty()) runCatching { pending.removeFirst().recycle() }
        return match
    }

    fun execute(name: String, args: JSONObject, afterAction: () -> Unit = {}): JSONObject {
        val svc = service() ?: return JSONObject()
            .put("ok", false)
            .put("action", name)
            .put("error", "accessibility_disconnected")
            .put("gestureResult", GestureDispatchResult.DISCONNECTED.name)

        var gestureResult: GestureDispatchResult? = null
        var tapPoint: LiveCoordinateMapper.PixelPoint? = null
        var error: String? = null
        val ok = when (name) {
            "tap", "click" -> {
                val spec = args.optJSONObject("point") ?: args
                tapPoint = point(spec, svc)
                if (tapPoint == null) {
                    error = if (hasTargetSelector(spec)) "target_not_found" else "invalid_point"
                    false
                } else {
                    gestureResult = svc.dispatchSimpleGestureResult(Path().apply { moveTo(tapPoint!!.x, tapPoint!!.y) }, 0L, 80L)
                    error = gestureResultError(gestureResult)
                    gestureResult == GestureDispatchResult.COMPLETED
                }
            }
            "swipe", "drag" -> {
                val from = args.optJSONObject("from") ?: JSONObject()
                val to = args.optJSONObject("to") ?: JSONObject()
                val start = point(from, svc)
                val end = point(to, svc)
                if (start == null || end == null) {
                    error = if (hasTargetSelector(from) || hasTargetSelector(to)) "target_not_found" else "invalid_point"
                    false
                } else {
                    val path = Path().apply { moveTo(start.x, start.y); lineTo(end.x, end.y) }
                    gestureResult = svc.dispatchSimpleGestureResult(path, 0L, args.optLong("durationMs", 450L).coerceIn(100L, 1500L))
                    error = gestureResultError(gestureResult)
                    gestureResult == GestureDispatchResult.COMPLETED
                }
            }
            "back" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            "home" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            "write", "type", "type_text" -> writeFocused(svc, args.optString("text"))
            "open_app" -> openApp(args.optString("packageName").ifBlank { args.optString("app") })
            "read_screen" -> true
            "read" -> true
            "capture_screen", "screenshot" -> true
            else -> false
        }
        // Controller now requests a fresh user-consented frame for every completed tool result.
        // Deliberately do not also invoke afterAction here, which would duplicate that frame.
        @Suppress("UNUSED_VARIABLE")
        val compatibilityCallback = afterAction

        val response = JSONObject().put("ok", ok).put("action", name)
        error?.let { response.put("error", it) }
        gestureResult?.let { response.put("gestureResult", it.name) }
        tapPoint?.let { response.put("xPx", it.x).put("yPx", it.y) }
        if (name == "read_screen") {
            val elements = svc.visibleScreenElements(101)
            val truncated = elements.size > 100
            val boundedElements = elements.take(100)
            response.put("elements", org.json.JSONArray(boundedElements))
                .put("count", boundedElements.size)
                .put("truncated", truncated)
        }
        if (name == "read") response.put("windows", svc.windowInfos()).put("events", svc.snapshotEvents().takeLast(20).map { it.type })
        if (name == "capture_screen" || name == "screenshot") {
            val available = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
            response.put("available", available).put("status", if (available) "frame_requested" else "unsupported")
        }
        return response
    }

    private fun hasTargetSelector(value: JSONObject): Boolean {
        val target = value.optJSONObject("target") ?: value
        return target.optString("text").isNotBlank() || target.optString("contentDescription").isNotBlank()
    }

    private fun writeFocused(svc: MinisAccessibilityService, text: String): Boolean {
        fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.isFocused && node.isEditable) return node
            for (i in 0 until node.childCount) find(node.getChild(i))?.let { return it }
            return null
        }
        return svc.rootNodes().asSequence().mapNotNull(::find).firstOrNull()?.let { node -> svc.setNodeText(node, text).also { node.recycle() } } ?: false
    }

    private fun openApp(packageName: String): Boolean {
        if (packageName.isBlank()) return false
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        return true
    }
}
