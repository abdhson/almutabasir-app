package com.openminis.app.live

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.text.InputType
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.openminis.app.accessibility.GestureDispatchResult
import com.openminis.app.accessibility.MinisAccessibilityService
import com.openminis.app.accessibility.safeAccessibilityCall
import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.max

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
        return PixelPoint(x.toFloat(), y.toFloat())
    }
}

/** Executes local accessibility actions and owns only path-based, short-lived UI snapshots. */
class LiveAccessibilityAdapter(private val context: Context) {
    private val actionLock = ReentrantLock()
    @Volatile private var currentSnapshot: UiTreeSnapshot? = null
    @Volatile private var cachedApps: Map<String, String>? = null

    private fun service(): MinisAccessibilityService? = MinisAccessibilityService.getInstance()

    internal fun lastSnapshot(): UiTreeSnapshot? = currentSnapshot

    internal fun snapshot(): UiTreeSnapshot? = actionLock.withLock {
        val svc = service() ?: return@withLock null
        captureSnapshot(svc)
    }

    /**
     * Runs one action and returns the current compact UI tree as part of the same result.
     * No screen text, target label, typed value, or password content is written to diagnostics.
     */
    @Suppress("UNUSED_PARAMETER")
    fun execute(name: String, args: JSONObject, afterAction: () -> Unit = {}): JSONObject = actionLock.withLock {
        val canonical = LiveProtocol.canonicalToolName(name)
        val svc = service()
        if (svc == null) return@withLock responseEnvelope(
            ok = false,
            action = canonical,
            error = "accessibility_disconnected",
            snapshot = currentSnapshot,
        )
        val before = captureSnapshot(svc)
        if (canonical == "read_screen" || canonical == "read") {
            return@withLock responseEnvelope(true, canonical, snapshot = before)
        }
        if (canonical == "screenshot") {
            return@withLock responseEnvelope(true, canonical, snapshot = before).put("frameRequested", true)
        }

        val expectedSnapshot = args.optString("snapshotId").takeIf(String::isNotBlank)
        if (!LiveAccessibilityActionRules.snapshotMatches(expectedSnapshot, before.snapshotId) && canonical in NODE_ACTIONS) {
            return@withLock responseEnvelope(false, canonical, "stale_snapshot", before)
        }
        val expectedPackage = args.optString("expectedPackage").takeIf(String::isNotBlank)
        if (!LiveAccessibilityActionRules.packageMatches(expectedPackage, before.packageName)) {
            return@withLock responseEnvelope(false, canonical, "package_changed", before)
        }
        if (expectedPackage != null && !LiveAccessibilityActionRules.packageMatches(expectedPackage, foregroundPackage(svc))) {
            return@withLock responseEnvelope(false, canonical, "package_changed", captureSnapshot(svc))
        }

        val result = when (canonical) {
            "tap" -> tap(svc, args, before)
            "swipe" -> swipe(svc, args)
            "click_node" -> clickNode(svc, args, before)
            "set_text" -> setText(svc, args, before)
            "scroll" -> scroll(svc, args, before)
            "type_text" -> writeFocused(svc, args.optString("text"))
            "back" -> ActionResult(svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK), "global")
            "home" -> ActionResult(svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME), "global")
            "open_app" -> openApp(args.optString("name").ifBlank { args.optString("app") }.ifBlank { args.optString("packageName") })
            else -> ActionResult(false, "none", "unsupported_tool")
        }
        val after = if (canonical in STATE_CHANGING_TOOLS) stableSnapshot(svc, before) else before
        responseEnvelope(result.ok, canonical, result.error, after).apply {
            result.method.takeIf(String::isNotBlank)?.let { put("method", it) }
            result.gestureResult?.let { put("gestureResult", it.name) }
            result.xPx?.let { put("xPx", it) }
            result.yPx?.let { put("yPx", it) }
            result.packageName?.let { put("launchedPackage", it) }
        }
    }

    private data class ActionResult(
        val ok: Boolean,
        val method: String,
        val error: String? = null,
        val gestureResult: GestureDispatchResult? = null,
        val xPx: Int? = null,
        val yPx: Int? = null,
        val packageName: String? = null,
    )

    private fun responseEnvelope(ok: Boolean, action: String, error: String? = null, snapshot: UiTreeSnapshot?): JSONObject =
        JSONObject()
            .put("ok", ok)
            .put("action", action)
            .put("packageName", snapshot?.packageName.orEmpty())
            .put("snapshotId", snapshot?.snapshotId.orEmpty())
            .put("uiTree", snapshot?.toJson() ?: emptyTreeJson())
            .also { if (error != null) it.put("reason", error).put("error", error) }

    private fun emptyTreeJson() = JSONObject()
        .put("snapshotId", "")
        .put("packageName", "")
        .put("display", JSONArray().put(0).put(0))
        .put("nodes", JSONArray())

    private fun captureSnapshot(svc: MinisAccessibilityService): UiTreeSnapshot {
        val (width, height) = displaySizePx()
        val candidates = ArrayList<UiTreeCandidate>()
        var foreground = ""
        var visited = 0
        data class Visit(val node: AccessibilityNodeInfo, val path: List<Int>, val depth: Int)
        val windows = safeAccessibilityCall(emptyList()) { svc.defaultDisplayWindows() }
        for (window in windows) {
            if (visited >= MAX_VISITED_NODES) break
            var root: AccessibilityNodeInfo? = null
            val pending = ArrayDeque<Visit>()
            try {
                val windowRoot = safeAccessibilityCall<AccessibilityNodeInfo?>(null) { window.root } ?: continue
                root = windowRoot
                val windowType = safeAccessibilityCall(AccessibilityWindowInfo.TYPE_APPLICATION) { window.type }
                val rootPackage = safeAccessibilityCall("") { windowRoot.packageName?.toString().orEmpty() }
                if (rootPackage.isBlank() || isOwnPackage(rootPackage) ||
                    (windowType == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && rootPackage == context.packageName)
                ) continue
                if (foreground.isBlank() && safeAccessibilityCall(false) { window.isActive || window.isFocused }) foreground = rootPackage

                pending.addLast(Visit(windowRoot, emptyList(), 0))
                root = null // traversal owns and recycles it
                while (pending.isNotEmpty() && visited < MAX_VISITED_NODES) {
                    val visit = pending.removeFirst()
                    val node = visit.node
                    visited++
                    try {
                        if (visit.depth > MAX_DEPTH) continue
                        val pkg = safeAccessibilityCall(rootPackage) { node.packageName?.toString().orEmpty() }
                        if (pkg.isBlank() || isOwnPackage(pkg)) continue
                        val visible = safeAccessibilityCall(false) { node.isVisibleToUser }
                        if (!visible) continue
                        val bounds = Rect()
                        safeAccessibilityCall(Unit) { node.getBoundsInScreen(bounds) }
                        val display = Rect(0, 0, width, height)
                        if (!bounds.intersect(display) || bounds.width() <= 0 || bounds.height() <= 0) continue

                        val password = safeAccessibilityCall(false) { node.isPassword } || isPasswordInputType(safeAccessibilityCall(0) { node.inputType })
                        // Do not access text, hint or contentDescription at all for a password-like node.
                        val text = if (password) null else safeAccessibilityCall("") { node.text?.toString().orEmpty() }.takeIf(String::isNotBlank)
                        val description = if (password) null else safeAccessibilityCall("") { node.contentDescription?.toString().orEmpty() }.takeIf(String::isNotBlank)
                        val viewId = if (password) null else safeAccessibilityCall("") { node.viewIdResourceName.orEmpty() }.takeIf(String::isNotBlank)
                        val clickable = safeAccessibilityCall(false) { node.isClickable }
                        val editable = safeAccessibilityCall(false) { node.isEditable }
                        val scrollable = safeAccessibilityCall(false) { node.isScrollable }
                        candidates += UiTreeCandidate(
                            packageName = pkg,
                            windowId = safeAccessibilityCall(window.id) { window.id },
                            path = visit.path,
                            className = safeAccessibilityCall("") { node.className?.toString().orEmpty() },
                            viewId = viewId,
                            text = text,
                            contentDescription = description,
                            visible = true,
                            clickable = clickable,
                            editable = editable,
                            scrollable = scrollable,
                            password = password,
                            left = bounds.left,
                            top = bounds.top,
                            right = bounds.right,
                            bottom = bounds.bottom,
                        )
                        if (!password && visit.depth < MAX_DEPTH) {
                            val children = safeAccessibilityCall(0) { node.childCount }.coerceAtMost(MAX_VISITED_NODES - visited)
                            for (index in 0 until children) {
                                safeAccessibilityCall<AccessibilityNodeInfo?>(null) { node.getChild(index) }
                                    ?.let { pending.addLast(Visit(it, visit.path + index, visit.depth + 1)) }
                            }
                        }
                    } finally {
                        safeAccessibilityCall(Unit) { node.recycle() }
                    }
                }
            } catch (_: Exception) {
                // OEM windows may be detached during traversal; retain only the safe partial tree.
            } finally {
                while (pending.isNotEmpty()) safeAccessibilityCall(Unit) { pending.removeFirst().node.recycle() }
                safeAccessibilityCall(Unit) { root?.recycle() }
            }
        }
        if (candidates.isEmpty() && visited < MAX_VISITED_NODES) {
            var activeRoot: AccessibilityNodeInfo? = null
            val pending = ArrayDeque<Visit>()
            try {
                activeRoot = safeAccessibilityCall<AccessibilityNodeInfo?>(null) { svc.rootInActiveWindow }
                val root = activeRoot
                if (root != null) {
                    val rootPackage = safeAccessibilityCall("") { root.packageName?.toString().orEmpty() }
                    if (rootPackage.isNotBlank() && !isOwnPackage(rootPackage)) {
                        if (foreground.isBlank()) foreground = rootPackage
                        val windowId = safeAccessibilityCall(-1) { root.windowId }
                        pending.addLast(Visit(root, emptyList(), 0))
                        activeRoot = null
                        while (pending.isNotEmpty() && visited < MAX_VISITED_NODES) {
                            val visit = pending.removeFirst()
                            val node = visit.node
                            visited++
                            try {
                                if (visit.depth > MAX_DEPTH) continue
                                val pkg = safeAccessibilityCall(rootPackage) { node.packageName?.toString().orEmpty() }
                                if (pkg.isBlank() || isOwnPackage(pkg) || !safeAccessibilityCall(false) { node.isVisibleToUser }) continue
                                val bounds = Rect()
                                safeAccessibilityCall(Unit) { node.getBoundsInScreen(bounds) }
                                if (!bounds.intersect(Rect(0, 0, width, height)) || bounds.width() <= 0 || bounds.height() <= 0) continue
                                val password = safeAccessibilityCall(false) { node.isPassword } || isPasswordInputType(safeAccessibilityCall(0) { node.inputType })
                                val text = if (password) null else safeAccessibilityCall("") { node.text?.toString().orEmpty() }.takeIf(String::isNotBlank)
                                val description = if (password) null else safeAccessibilityCall("") { node.contentDescription?.toString().orEmpty() }.takeIf(String::isNotBlank)
                                val viewId = if (password) null else safeAccessibilityCall("") { node.viewIdResourceName.orEmpty() }.takeIf(String::isNotBlank)
                                candidates += UiTreeCandidate(
                                    packageName = pkg,
                                    windowId = windowId,
                                    path = visit.path,
                                    className = safeAccessibilityCall("") { node.className?.toString().orEmpty() },
                                    viewId = viewId,
                                    text = text,
                                    contentDescription = description,
                                    visible = true,
                                    clickable = safeAccessibilityCall(false) { node.isClickable },
                                    editable = safeAccessibilityCall(false) { node.isEditable },
                                    scrollable = safeAccessibilityCall(false) { node.isScrollable },
                                    password = password,
                                    left = bounds.left,
                                    top = bounds.top,
                                    right = bounds.right,
                                    bottom = bounds.bottom,
                                )
                                if (!password && visit.depth < MAX_DEPTH) {
                                    val children = safeAccessibilityCall(0) { node.childCount }.coerceAtMost(MAX_VISITED_NODES - visited)
                                    for (index in 0 until children) {
                                        safeAccessibilityCall<AccessibilityNodeInfo?>(null) { node.getChild(index) }
                                            ?.let { pending.addLast(Visit(it, visit.path + index, visit.depth + 1)) }
                                    }
                                }
                            } finally {
                                safeAccessibilityCall(Unit) { node.recycle() }
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                // Fall back only when the window list is unavailable; retain the partial safe tree.
            } finally {
                while (pending.isNotEmpty()) safeAccessibilityCall(Unit) { pending.removeFirst().node.recycle() }
                safeAccessibilityCall(Unit) { activeRoot?.recycle() }
            }
        }
        if (foreground.isBlank()) foreground = foregroundPackage(svc).orEmpty()
        val snapshot = UITreeSerializer.serialize(foreground, width, height, candidates)
        currentSnapshot = snapshot
        return snapshot
    }

    private fun stableSnapshot(svc: MinisAccessibilityService, initial: UiTreeSnapshot): UiTreeSnapshot {
        val startedAt = SystemClock.elapsedRealtime()
        var previous = initial
        var stableSamples = 0
        while (SystemClock.elapsedRealtime() - startedAt < MAX_STABILITY_MS) {
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            val wait = (POLL_INTERVAL_MS - elapsed.coerceAtLeast(0L) % POLL_INTERVAL_MS).coerceAtMost(MAX_STABILITY_MS - elapsed)
            if (wait > 0L) try { Thread.sleep(wait) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); break }
            val next = captureSnapshot(svc)
            if (next.snapshotId == previous.snapshotId) stableSamples++ else stableSamples = 0
            previous = next
            val total = SystemClock.elapsedRealtime() - startedAt
            if (total >= MIN_STABILITY_MS && stableSamples > 0) return next
        }
        return previous
    }

    private fun displaySizePx(): Pair<Int, Int> {
        val manager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = manager.maximumWindowMetrics.bounds
            return bounds.width().coerceAtLeast(1) to bounds.height().coerceAtLeast(1)
        }
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        manager.defaultDisplay.getRealMetrics(metrics)
        return metrics.widthPixels.coerceAtLeast(1) to metrics.heightPixels.coerceAtLeast(1)
    }

    private fun foregroundPackage(svc: MinisAccessibilityService): String? {
        val activeWindow = safeAccessibilityCall<AccessibilityWindowInfo?>(null) {
            svc.defaultDisplayWindows().firstOrNull { it.isActive && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        }
        val root = activeWindow?.let { safeAccessibilityCall<AccessibilityNodeInfo?>(null) { it.root } }
        val active = root?.let {
            val packageName = safeAccessibilityCall("") { it.packageName?.toString().orEmpty() }
            safeAccessibilityCall(Unit) { it.recycle() }
            packageName
        }.orEmpty()
        if (active.isNotBlank() && !isOwnPackage(active)) return active
        return svc.foregroundPackage().first?.takeIf { it.isNotBlank() && !isOwnPackage(it) }
    }

    private fun isOwnPackage(packageName: String): Boolean =
        packageName == context.packageName || packageName == UITreeSerializer.OWN_PACKAGE

    private fun isPasswordInputType(inputType: Int): Boolean {
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
            variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
    }

    private fun tap(svc: MinisAccessibilityService, args: JSONObject, snapshot: UiTreeSnapshot): ActionResult {
        val pointSpec = args.optJSONObject("point") ?: args
        val target = args.optJSONObject("target") ?: args
        val text = target.optString("text").takeIf(String::isNotBlank)
        val description = target.optString("contentDescription").takeIf(String::isNotBlank)
        val chosen = if (text != null || description != null) {
            snapshot.items.firstOrNull { item ->
                LiveAccessibilityActionRules.packageMatches(snapshot.packageName, item.ref.packageName) &&
                    !item.ref.password && ((text != null && item.label.equals(text, ignoreCase = true)) ||
                    (description != null && item.label.equals(description, ignoreCase = true)))
            }?.ref
        } else null
        val point = chosen?.let(::center) ?: run {
            if (!pointSpec.has("x") || !pointSpec.has("y")) return ActionResult(false, "tap", "target_not_found")
            val (width, height) = displaySizePx()
            LiveCoordinateMapper.map(pointSpec.optDouble("x", 500.0), pointSpec.optDouble("y", 500.0), width, height)
        }
        val result = dispatchTap(svc, point.x, point.y)
        return ActionResult(
            result == GestureDispatchResult.COMPLETED,
            "tap",
            gestureResultError(result),
            result,
            point.x.toInt(),
            point.y.toInt(),
        )
    }

    private fun swipe(svc: MinisAccessibilityService, args: JSONObject): ActionResult {
        val from = args.optJSONObject("from") ?: JSONObject()
        val to = args.optJSONObject("to") ?: JSONObject()
        if (!from.has("x") || !from.has("y") || !to.has("x") || !to.has("y")) return ActionResult(false, "tap", "invalid_point")
        val (width, height) = displaySizePx()
        val start = LiveCoordinateMapper.map(from.optDouble("x", 500.0), from.optDouble("y", 500.0), width, height)
        val end = LiveCoordinateMapper.map(to.optDouble("x", 500.0), to.optDouble("y", 500.0), width, height)
        val path = Path().apply { moveTo(start.x, start.y); lineTo(end.x, end.y) }
        val result = svc.dispatchSimpleGestureResult(path, 0L, args.optLong("durationMs", 450L).coerceIn(100L, 1_500L))
        return ActionResult(result == GestureDispatchResult.COMPLETED, "gesture", gestureResultError(result), result, end.x.toInt(), end.y.toInt())
    }

    private fun clickNode(svc: MinisAccessibilityService, args: JSONObject, snapshot: UiTreeSnapshot): ActionResult {
        val id = args.opt("id")?.toString().orEmpty()
        val ref = snapshot.refsById[id] ?: return ActionResult(false, "node", "node_not_found")
        if (ref.password) return ActionResult(false, "node", "password_field_blocked")
        if (!isCurrentPackage(svc, ref.packageName)) return ActionResult(false, "node", "package_changed")
        val originalBounds = Rect(ref.left, ref.top, ref.right, ref.bottom)
        var nearestClickableBounds: Rect? = null
        for (size in ref.path.size downTo 0) {
            val node = resolveNode(svc, ref, ref.path.take(size)) ?: continue
            try {
                if (safeAccessibilityCall(false) { node.isPassword }) return ActionResult(false, "node", "password_field_blocked")
                val bounds = Rect().also { safeAccessibilityCall(Unit) { node.getBoundsInScreen(it) } }
                val isTarget = size == ref.path.size
                val clickable = safeAccessibilityCall(false) { node.isClickable }
                if (!isTarget && !clickable) continue
                if (!isTarget && nearestClickableBounds == null && !bounds.isEmpty) nearestClickableBounds = Rect(bounds)
                if (safeAccessibilityCall(false) { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }) {
                    val point = center(bounds.takeIf { !it.isEmpty } ?: nearestClickableBounds ?: originalBounds)
                    return ActionResult(true, "node", xPx = point.x.toInt(), yPx = point.y.toInt())
                }
            } finally { safeAccessibilityCall(Unit) { node.recycle() } }
        }
        val point = center(nearestClickableBounds ?: originalBounds)
        val gesture = dispatchTap(svc, point.x, point.y)
        return ActionResult(
            gesture == GestureDispatchResult.COMPLETED,
            "gesture",
            gestureResultError(gesture),
            gesture,
            point.x.toInt(),
            point.y.toInt(),
        )
    }

    private fun setText(svc: MinisAccessibilityService, args: JSONObject, snapshot: UiTreeSnapshot): ActionResult {
        val ref = snapshot.refsById[args.opt("id")?.toString().orEmpty()] ?: return ActionResult(false, "node", "node_not_found")
        if (ref.password) return ActionResult(false, "node", "password_field_blocked")
        if (!isCurrentPackage(svc, ref.packageName)) return ActionResult(false, "node", "package_changed")
        val node = resolveNode(svc, ref, ref.path) ?: return ActionResult(false, "node", "node_not_found")
        try {
            val password = safeAccessibilityCall(false) { node.isPassword }
            val editable = safeAccessibilityCall(false) { node.isEditable }
            if (!LiveAccessibilityActionRules.canSetText(password, editable)) {
                return ActionResult(false, "node", if (password) "password_field_blocked" else "not_editable")
            }
            val text = args.optString("text")
            if (!safeAccessibilityCall(false) { node.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }) {
                // Some editable nodes accept SET_TEXT without a separate focus action.
            }
            if (!safeAccessibilityCall(false) { svc.setNodeText(node, text) }) return ActionResult(false, "node", "set_text_failed")
            if (args.optBoolean("submit", false)) {
                var submitted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    safeAccessibilityCall(false) {
                        node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                    }
                if (!submitted) submitted = clickAdjacentSubmit(svc, ref)
                if (!submitted) return ActionResult(false, "node", "submit_unsupported")
            }
            return ActionResult(true, "node")
        } finally { safeAccessibilityCall(Unit) { node.recycle() } }
    }

    private fun scroll(svc: MinisAccessibilityService, args: JSONObject, snapshot: UiTreeSnapshot): ActionResult {
        val direction = args.optString("direction").lowercase(Locale.ROOT)
        val action = when (direction) {
            "up" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id
            "down" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id
            "left" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id
            "right" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id
            else -> return ActionResult(false, "node", "invalid_direction")
        }
        val item = args.opt("id")?.toString()?.let { snapshot.items.firstOrNull { entry -> entry.id == it } }
            ?: snapshot.items.firstOrNull { it.actions.contains('s') }
            ?: return ActionResult(false, "node", "scroll_target_not_found")
        if (!item.actions.contains('s')) return ActionResult(false, "node", "not_scrollable")
        val ref = item.ref
        if (!isCurrentPackage(svc, ref.packageName)) return ActionResult(false, "node", "package_changed")
        val node = resolveNode(svc, ref, ref.path) ?: return ActionResult(false, "node", "node_not_found")
        try {
            if (safeAccessibilityCall(false) { node.performAction(action) }) return ActionResult(true, "node")
        } finally { safeAccessibilityCall(Unit) { node.recycle() } }

        val center = center(Rect(ref.left, ref.top, ref.right, ref.bottom))
        val dx = max(80f, (ref.right - ref.left) * 0.55f)
        val dy = max(80f, (ref.bottom - ref.top) * 0.55f)
        val (startX, startY, endX, endY) = when (direction) {
            "up" -> listOf(center.x, center.y + dy, center.x, center.y - dy)
            "down" -> listOf(center.x, center.y - dy, center.x, center.y + dy)
            "left" -> listOf(center.x + dx, center.y, center.x - dx, center.y)
            else -> listOf(center.x - dx, center.y, center.x + dx, center.y)
        }
        val result = svc.dispatchSimpleGestureResult(Path().apply { moveTo(startX, startY); lineTo(endX, endY) }, 0L, 260L)
        return ActionResult(result == GestureDispatchResult.COMPLETED, "gesture", gestureResultError(result), result, endX.toInt(), endY.toInt())
    }

    private fun dispatchTap(svc: MinisAccessibilityService, x: Float, y: Float): GestureDispatchResult {
        val path = Path().apply { moveTo(x, y); lineTo(x, LiveAccessibilityActionRules.tapEndY(y)) }
        return svc.dispatchSimpleGestureResult(path, 0L, LiveAccessibilityActionRules.TAP_GESTURE_DURATION_MS)
    }

    private fun resolveNode(svc: MinisAccessibilityService, ref: UiNodeRef, path: List<Int>): AccessibilityNodeInfo? {
        val window = safeAccessibilityCall(emptyList()) { svc.defaultDisplayWindows() }
            .firstOrNull { safeAccessibilityCall(-1) { it.id } == ref.windowId } ?: return null
        var node = safeAccessibilityCall<AccessibilityNodeInfo?>(null) { window.root } ?: return null
        val rootPackage = safeAccessibilityCall("") { node.packageName?.toString().orEmpty() }
        if (rootPackage != ref.packageName || isOwnPackage(rootPackage)) {
            safeAccessibilityCall(Unit) { node.recycle() }
            return null
        }
        for (childIndex in path) {
            val child = safeAccessibilityCall<AccessibilityNodeInfo?>(null) { node.getChild(childIndex) }
            safeAccessibilityCall(Unit) { node.recycle() }
            if (child == null) return null
            node = child
        }
        val resolvedPackage = safeAccessibilityCall("") { node.packageName?.toString().orEmpty() }
        if (resolvedPackage.isNotBlank() && resolvedPackage != ref.packageName) {
            safeAccessibilityCall(Unit) { node.recycle() }
            return null
        }
        if (!safeAccessibilityCall(false) { node.isVisibleToUser }) {
            safeAccessibilityCall(Unit) { node.recycle() }
            return null
        }
        return node
    }

    private fun isCurrentPackage(svc: MinisAccessibilityService, packageName: String): Boolean =
        packageName.isNotBlank() && !isOwnPackage(packageName) && foregroundPackage(svc) == packageName

    private fun clickAdjacentSubmit(svc: MinisAccessibilityService, edited: UiNodeRef): Boolean {
        val snapshot = currentSnapshot ?: return false
        val fieldCenterY = (edited.top + edited.bottom) / 2
        val fieldHeight = (edited.bottom - edited.top).coerceAtLeast(1)
        val labels = setOf("send", "submit", "go", "search", "إرسال", "تم", "بحث")
        val item = snapshot.items.asSequence().filter { candidate ->
            val ref = candidate.ref
            val centerY = (ref.top + ref.bottom) / 2
            candidate.actions.contains('c') && !ref.password &&
                ref.packageName == edited.packageName && ref.windowId == edited.windowId &&
                ref.path != edited.path && candidate.label.trim().lowercase(Locale.ROOT) in labels &&
                ref.left >= edited.left && kotlin.math.abs(centerY - fieldCenterY) <= max(fieldHeight, ref.bottom - ref.top).coerceAtLeast(1)
        }.minByOrNull { it.ref.left - edited.right } ?: return false
        val target = resolveNode(svc, item.ref, item.ref.path) ?: return false
        return try {
            !safeAccessibilityCall(false) { target.isPassword } &&
                safeAccessibilityCall(false) { target.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
        } finally { safeAccessibilityCall(Unit) { target.recycle() } }
    }

    private fun center(ref: UiNodeRef) = LiveCoordinateMapper.PixelPoint((ref.left + ref.right) / 2f, (ref.top + ref.bottom) / 2f)
    private fun center(rect: Rect) = LiveCoordinateMapper.PixelPoint((rect.left + rect.right) / 2f, (rect.top + rect.bottom) / 2f)

    private fun writeFocused(svc: MinisAccessibilityService, text: String): ActionResult {
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        svc.rootNodes().forEach(pending::addLast)
        var foundPassword = false
        try {
            while (pending.isNotEmpty()) {
                val node = pending.removeFirst()
                try {
                    val password = safeAccessibilityCall(false) { node.isPassword } || isPasswordInputType(safeAccessibilityCall(0) { node.inputType })
                    if (password) {
                        if (safeAccessibilityCall(false) { node.isFocused && node.isEditable }) foundPassword = true
                        continue
                    }
                    if (safeAccessibilityCall(false) { node.isFocused && node.isEditable }) {
                        val set = safeAccessibilityCall(false) { svc.setNodeText(node, text) }
                        return ActionResult(set, "node", "set_text_failed".takeUnless { set })
                    }
                    val count = safeAccessibilityCall(0) { node.childCount }.coerceAtMost(MAX_VISITED_NODES)
                    for (index in 0 until count) safeAccessibilityCall<AccessibilityNodeInfo?>(null) { node.getChild(index) }?.let(pending::addLast)
                } finally { safeAccessibilityCall(Unit) { node.recycle() } }
            }
        } finally { while (pending.isNotEmpty()) safeAccessibilityCall(Unit) { pending.removeFirst().recycle() } }
        return ActionResult(false, "node", if (foundPassword) "password_field_blocked" else "focused_field_not_found")
    }

    private fun openApp(requestedName: String): ActionResult {
        val key = LiveAccessibilityActionRules.normalizeAppName(requestedName)
        if (key.isBlank()) return ActionResult(false, "open_app", "app_name_required")
        var packageName = LiveAccessibilityActionRules.packageAlias(requestedName)
        if (packageName == null && key in setOf("camera", "كاميرا", "الكاميرا")) packageName = resolveIntentPackage(Intent(MediaStore.ACTION_IMAGE_CAPTURE))
        if (packageName == null && key in setOf("phone", "dialer", "الهاتف", "اتصال", "المكالمات")) packageName = resolveIntentPackage(Intent(Intent.ACTION_DIAL))
        if (packageName == null) packageName = installedApps()[key]
        if (packageName == null && requestedName.contains('.')) packageName = requestedName.takeIf { context.packageManager.getLaunchIntentForPackage(it) != null }
        val resolvedPackage = packageName ?: return ActionResult(false, "open_app", "app_not_installed")
        val launch = context.packageManager.getLaunchIntentForPackage(resolvedPackage)
            ?: return ActionResult(false, "open_app", "app_not_launchable", packageName = resolvedPackage)
        return try {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launch)
            ActionResult(true, "open_app", packageName = resolvedPackage)
        } catch (_: Exception) {
            ActionResult(false, "open_app", "app_launch_failed", packageName = resolvedPackage)
        }
    }

    private fun resolveIntentPackage(intent: Intent): String? = try {
        context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    } catch (_: Exception) { null }

    private fun installedApps(): Map<String, String> {
        cachedApps?.let { return it }
        val result = LinkedHashMap<String, String>()
        try {
            val launchIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            context.packageManager.queryIntentActivities(launchIntent, 0).forEach { info ->
                val pkg = info.activityInfo?.packageName ?: return@forEach
                val label = runCatching { info.loadLabel(context.packageManager).toString() }.getOrDefault("")
                LiveAccessibilityActionRules.normalizeAppName(label).takeIf(String::isNotBlank)?.let { result.putIfAbsent(it, pkg) }
                LiveAccessibilityActionRules.normalizeAppName(pkg).takeIf(String::isNotBlank)?.let { result.putIfAbsent(it, pkg) }
            }
        } catch (_: Exception) { }
        cachedApps = result
        return result
    }

    companion object {
        private const val MAX_VISITED_NODES = 900
        private const val MAX_DEPTH = 30
        private const val MIN_STABILITY_MS = 120L
        private const val MAX_STABILITY_MS = 650L
        private const val POLL_INTERVAL_MS = 100L
        private val NODE_ACTIONS = setOf("click_node", "set_text", "scroll")
        private val STATE_CHANGING_TOOLS = setOf("tap", "swipe", "click_node", "set_text", "scroll", "type_text", "back", "home", "open_app")
    }
}
