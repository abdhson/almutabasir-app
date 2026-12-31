package com.openminis.app.live

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import com.openminis.app.accessibility.MinisAccessibilityService
import org.json.JSONObject

/** Thin adapter over the already-installed AccessibilityService; it owns no second action path. */
class LiveAccessibilityAdapter(private val context: Context) {
    private fun service(): MinisAccessibilityService? = MinisAccessibilityService.getInstance()
    private fun point(value: JSONObject, key: String): Pair<Float, Float> {
        val dm = context.resources.displayMetrics
        return (value.optDouble("x", 500.0).toFloat() / 1000f * dm.widthPixels) to
            (value.optDouble("y", 500.0).toFloat() / 1000f * dm.heightPixels)
    }
    fun execute(name: String, args: JSONObject, afterAction: () -> Unit = {}): JSONObject {
        val svc = service() ?: return JSONObject().put("ok", false).put("error", "AccessibilityService غير متصل")
        val ok = when (name) {
            "tap", "click" -> { val (x, y) = point(args, "point"); svc.dispatchSimpleGesture(Path().apply { moveTo(x, y) }, 0L, 80L) }
            "swipe", "drag" -> { val from = args.optJSONObject("from") ?: JSONObject(); val to = args.optJSONObject("to") ?: JSONObject(); val (x1, y1) = point(from, "point"); val (x2, y2) = point(to, "point"); svc.dispatchSimpleGesture(Path().apply { moveTo(x1, y1); lineTo(x2, y2) }, 0L, args.optLong("durationMs", 450L).coerceIn(100L, 1500L)) }
            "back" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            "home" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            "write", "type" -> writeFocused(svc, args.optString("text"))
            "open_app" -> openApp(args.optString("packageName").ifBlank { args.optString("app") })
            "read" -> true
            "capture_screen" -> true
            else -> false
        }
        if (ok) afterAction()
        val response = JSONObject().put("ok", ok).put("action", name)
        if (name == "read") response.put("windows", svc.windowInfos()).put("events", svc.snapshotEvents().takeLast(20).map { it.type })
        if (name == "capture_screen") response.put("available", Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        return response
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
