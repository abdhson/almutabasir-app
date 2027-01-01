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
    @Volatile var onActionStart: (() -> Unit)? = null

    private fun service(): MinisAccessibilityService? = MinisAccessibilityService.getInstance()

    internal fun lastSnapshot(): UiTreeSnapshot? = currentSnapshot

    internal fun foregroundPackageName(): String {
        val svc = service() ?: return ""
        return foregroundPackage(svc).orEmpty()
    }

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
        runCatching { onActionStart?.invoke() }
        if (canonical == "run_commands") return@withLock runCommands(args, afterAction)
        if (canonical == "wait_ms") {
            val result = waitMs(args)
            return@withLock responseEnvelope(result.ok, canonical, result.error, currentSnapshot)
        }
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

        if (isLockScreen(before)) {
            return@withLock responseEnvelope(false, canonical, "auth_screen_waiting_for_unlock", before)
                .put("waitingForUnlock", true)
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

        if ((canonical == "set_text" || canonical == "type_text") && expectedSnapshot != null &&
            !LiveAccessibilityActionRules.snapshotMatches(expectedSnapshot, before.snapshotId)) {
            val fresh = captureSnapshot(svc)
            val recovered = recoverSetText(svc, args, fresh)
            if (recovered != null) {
                val afterR = stableSnapshot(svc, fresh)
                return responseEnvelope(true, canonical, snapshot = afterR).apply {
                    put("activeHeader", activeHeader(afterR))
                    put("recoveredByLabel", true)
                    recovered.matchedLabel?.let { put("matchedLabel", it) }
                }
            }
        }
        val result = when (canonical) {
            "tap" -> tap(svc, args, before)
            "click_text" -> clickText(svc, args, before)
            "swipe" -> swipe(svc, args)
            "click_node" -> clickNode(svc, args, before)
            "set_text" -> setText(svc, args, before)
            "scroll" -> scroll(svc, args, before)
            "type_text" -> typeText(svc, args, before)
            "wait_ms" -> waitMs(args)
            "back" -> ActionResult(svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK), "global")
            "home" -> ActionResult(svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME), "global")
            "open_app" -> openApp(args.optString("name").ifBlank { args.optString("app") }.ifBlank { args.optString("packageName") })
            else -> ActionResult(false, "none", "unsupported_tool")
        }
        val after = if (canonical in STATE_CHANGING_TOOLS) stableSnapshot(svc, before) else before
        responseEnvelope(result.ok, canonical, result.error, after).apply {
            put("activeHeader", activeHeader(after))
            result.matchedLabel?.let { put("matchedLabel", it) }
            if (canonical in setOf("set_text", "type_text") && result.ok) {
                val sendLabel = result.matchedLabel?.takeIf(String::isNotBlank)
                put("typedNotSent", sendLabel == null)
                put("sendButton", sendLabel ?: "")
                put("hint", if (sendLabel != null) "تمت الكتابة؛ زر الإرسال ظاهر ($sendLabel) ولم يُضغط بعد — اضغطه لإتمام الإرسال ثم تحقق من ظهور الرسالة" else "تمت الكتابة في حقل الإدخال، لم يُضغط زر الإرسال بعد")
            }
            result.method.takeIf(String::isNotBlank)?.let { put("method", it) }
            result.gestureResult?.let { put("gestureResult", it.name) }
            result.xPx?.let { put("xPx", it) }
            result.yPx?.let { put("yPx", it) }
            result.packageName?.let { put("launchedPackage", it) }
            if (result.suggestedMatches.isNotEmpty()) put("suggestedMatches", JSONArray(result.suggestedMatches))
            if (result.recoveredByLabel) put("recoveredByLabel", true)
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
        val matchedLabel: String? = null,
        val suggestedMatches: List<String> = emptyList(),
        val recoveredByLabel: Boolean = false,
    )

    private fun responseEnvelope(ok: Boolean, action: String, error: String? = null, snapshot: UiTreeSnapshot?): JSONObject =
        JSONObject()
            .put("ok", ok)
            .put("action", action)
            .put("packageName", snapshot?.packageName.orEmpty())
            .put("snapshotId", snapshot?.snapshotId.orEmpty())
            .put("uiTree", snapshot?.toJson() ?: emptyTreeJson())
            .put("activeHeader", activeHeader(snapshot))
            .also { if (error != null) it.put("reason", error).put("error", error) }

    /** Runs all steps locally; per-step trees stay internal and only the final envelope carries uiTree. */
    private fun runCommands(args: JSONObject, afterAction: () -> Unit): JSONObject {
        val steps = args.optJSONArray("steps")
        if (steps == null || !LiveAccessibilityActionRules.validBatchSize(steps.length())) {
            val tree = currentSnapshot
            return responseEnvelope(false, "run_commands", "invalid_step_count", tree)
                .put("results", JSONArray())
        }
        val results = JSONArray()
        var batchOk = true
        for (index in 0 until steps.length()) {
            val raw = steps.optJSONObject(index)
            if (raw == null) {
                results.put(JSONObject().put("ok", false).put("cmd", "invalid").put("matchedLabel", "").put("reason", "invalid_step"))
                batchOk = false
                break
            }
            val (command, stepArgs) = unpackStep(raw)
            if (!LiveAccessibilityActionRules.isBatchCommand(command)) {
                results.put(JSONObject().put("ok", false).put("cmd", "unsupported")
                    .put("matchedLabel", "").put("reason", "unsupported_step"))
                batchOk = false
                break
            }
            val response = execute(command, stepArgs, afterAction)
            val succeeded = response.optBoolean("ok", false)
            val reason = response.optString("reason").ifBlank { response.optString("error") }
            val result = JSONObject()
                .put("ok", succeeded)
                .put("cmd", command)
                .put("matchedLabel", response.optString("matchedLabel"))
                .put("reason", reason)
                .put("step", index + 1).put("of", steps.length())
            if (response.has("recoveredByLabel")) result.put("recoveredByLabel", response.optBoolean("recoveredByLabel"))
            if (response.has("suggestedMatches")) result.put("suggestedMatches", response.opt("suggestedMatches"))
            results.put(result)
            if (!succeeded) {
                batchOk = false
                break
            }
            if (command in STATE_CHANGING_TOOLS) {
                val svc = service()
                if (svc != null) stableSnapshot(svc, currentSnapshot ?: captureSnapshot(svc))
            }
        }
        val finalTree = snapshot() ?: currentSnapshot
        val failedStep = if (!batchOk) results.optJSONObject(results.length() - 1) else null
        val detailed = if (failedStep != null) "step_failed:${failedStep.optString("cmd")}->${failedStep.optString("reason")}" else null
        return responseEnvelope(batchOk, "run_commands", detailed, finalTree)
            .put("results", results)
            .put("failedStep", failedStep?.optInt("step", -1) ?: -1)
    }

    private fun unpackStep(step: JSONObject): Pair<String, JSONObject> {
        val nestedCommand = BATCH_COMMAND_ORDER.firstOrNull { step.opt(it) is JSONObject }
        val command = (nestedCommand ?: step.optString("cmd").ifBlank { step.optString("command").ifBlank { step.optString("action") } })
            .trim().lowercase(Locale.ROOT)
        val payload = if (nestedCommand != null) step.optJSONObject(nestedCommand) ?: JSONObject()
            else step.optJSONObject("args")?.let { JSONObject(it.toString()) } ?: JSONObject(step.toString())
        if (nestedCommand == null) listOf("cmd", "command", "action", "args").forEach(payload::remove)
        return command to payload
    }

    private fun waitMs(args: JSONObject): ActionResult {
        val requested = args.optLong("ms", args.optLong("wait_ms", 0L))
        if (requested !in 0L..LiveAccessibilityActionRules.MAX_WAIT_MS) return ActionResult(false, "wait", "wait_out_of_range")
        if (requested > 0) try { Thread.sleep(requested) } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return ActionResult(false, "wait", "wait_interrupted")
        }
        return ActionResult(true, "wait")
    }

    private fun typeText(svc: MinisAccessibilityService, args: JSONObject, snapshot: UiTreeSnapshot): ActionResult {
        val id = args.optString("id").takeIf(String::isNotBlank)
        val hint = args.optString("hint").takeIf(String::isNotBlank)
        if (id != null || hint != null) {
            val item = if (id != null) snapshot.items.firstOrNull { it.id == id }
            else snapshot.items.asSequence().filter { it.actions.contains('e') && !it.ref.password }
                .mapNotNull { candidate -> LiveAccessibilityActionRules.textMatchScore(hint!!, candidate.label)
                    .takeIf { it > 0 }?.let { candidate to it } }
                .sortedWith(compareByDescending<Pair<UiTreeItem, Int>> { it.second }.thenBy { it.first.bounds[1] })
                .firstOrNull()?.first
            if (item == null) return ActionResult(false, "text", "editable_field_not_found")
            return setText(svc, JSONObject(args.toString()).put("id", item.id), snapshot).copy(matchedLabel = item.label)
        }
        return writeFocused(svc, args.optString("text"), snapshot)
    }

    private fun activeHeader(snapshot: UiTreeSnapshot?): String {
        val tree = snapshot ?: return ""
        return LiveAccessibilityActionRules.activeHeader(tree.height, tree.items.map { Triple(it.bounds[1], it.bounds[0], it.label) })
    }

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
        val visibleApplicationWindowIds = mutableSetOf<Int>()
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
                    windowType == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
                ) continue
                if (windowType == AccessibilityWindowInfo.TYPE_APPLICATION) {
                    visibleApplicationWindowIds += safeAccessibilityCall(window.id) { window.id }
                }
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
                    val windowId = safeAccessibilityCall(-1) { root.windowId }
                    if (rootPackage.isNotBlank() && !isOwnPackage(rootPackage) && windowId in visibleApplicationWindowIds) {
                        if (foreground.isBlank()) foreground = rootPackage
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
                    !item.ref.password && ((text != null && LiveAccessibilityActionRules.textMatchScore(text, item.label) > 0) ||
                    (description != null && LiveAccessibilityActionRules.textMatchScore(description, item.label) > 0))
            }?.ref
        } else null
        val point = chosen?.let(::center) ?: run {
            if (!pointSpec.has("x") || !pointSpec.has("y")) return ActionResult(false, "tap", "target_not_found")
            val (width, height) = displaySizePx()
            LiveCoordinateMapper.map(pointSpec.optDouble("x", 500.0), pointSpec.optDouble("y", 500.0), width, height)
        }
        val result = dispatchTap(svc, point.x, point.y)
        return ActionResult(result == GestureDispatchResult.COMPLETED, "tap", gestureResultError(result), result,
            point.x.toInt(), point.y.toInt(), matchedLabel = chosen?.let { ref -> snapshot.items.firstOrNull { it.ref == ref }?.label })
    }

    private fun clickText(svc: MinisAccessibilityService, args: JSONObject, snapshot: UiTreeSnapshot): ActionResult {
        val query = args.optString("query").ifBlank { args.optString("text") }
        if (query.isBlank()) return ActionResult(false, "text", "query_required")
        val rankedMatches = snapshot.items.asSequence()
            .filter { !it.ref.password && it.ref.packageName != context.packageName && it.ref.packageName != UITreeSerializer.OWN_PACKAGE }
            .mapNotNull { item -> LiveAccessibilityActionRules.textMatchScore(query, item.label).takeIf { it > 0 }?.let { item to it } }
            .sortedWith(compareByDescending<Pair<UiTreeItem, Int>> { it.second }.thenBy { it.first.bounds[1] }.thenBy { it.first.bounds[0] })
            .toList()
        val matches = rankedMatches.fold(mutableListOf<Pair<UiTreeItem, Int>>()) { unique, candidate ->
            if (unique.none { LiveAccessibilityActionRules.sameVisualTarget(it.first.bounds, candidate.first.bounds) }) {
                unique += candidate
            }
            unique
        }
        val occurrence = args.optInt("occurrence", 1)
        if (occurrence !in 1..matches.size) return ActionResult(false, "text", "target_not_found")
        val item = matches[occurrence - 1].first
        val node = resolveNode(svc, item.ref, item.ref.path) ?: return ActionResult(false, "text", "node_not_found", matchedLabel = item.label)
        try {
            if (safeAccessibilityCall(false) { node.isPassword }) return ActionResult(false, "text", "password_field_blocked")
            val actualLabel = safeNodeLabel(node)
            if (actualLabel.isBlank()) return ActionResult(false, "text", "target_label_unavailable")
            if (LiveAccessibilityActionRules.textMatchScore(query, actualLabel) == 0) {
                return ActionResult(false, "text", "target_changed", matchedLabel = actualLabel)
            }
            val bounds = Rect().also { safeAccessibilityCall(Unit) { node.getBoundsInScreen(it) } }
            if (safeAccessibilityCall(false) { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }) {
                return ActionResult(true, "text", matchedLabel = actualLabel.ifBlank { item.label })
            }
            val point = center(bounds.takeIf { !it.isEmpty } ?: Rect(item.ref.left, item.ref.top, item.ref.right, item.ref.bottom))
            val gesture = dispatchTap(svc, point.x, point.y)
            return ActionResult(gesture == GestureDispatchResult.COMPLETED, "gesture", gestureResultError(gesture), gesture,
                point.x.toInt(), point.y.toInt(), matchedLabel = actualLabel.ifBlank { item.label })
        } finally { safeAccessibilityCall(Unit) { node.recycle() } }
    }

    private fun safeNodeLabel(node: AccessibilityNodeInfo): String {
        fun readableLabel(candidate: AccessibilityNodeInfo): String {
            if (safeAccessibilityCall(false) { candidate.isPassword } || isPasswordInputType(safeAccessibilityCall(0) { candidate.inputType })) return ""
            val raw = safeAccessibilityCall("") { candidate.text?.toString().orEmpty() }
                .ifBlank { safeAccessibilityCall("") { candidate.contentDescription?.toString().orEmpty() } }
                .ifBlank { safeAccessibilityCall("") { candidate.viewIdResourceName?.substringAfterLast('/')?.orEmpty() } }
            return raw.orEmpty().replace(Regex("[\\p{Cc}\\s]+"), " ").trim().take(UITreeSerializer.MAX_LABEL_CHARS)
        }
        readableLabel(node).takeIf(String::isNotBlank)?.let { return it }
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        val count = safeAccessibilityCall(0) { node.childCount }.coerceAtMost(32)
        for (i in 0 until count) safeAccessibilityCall<AccessibilityNodeInfo?>(null) { node.getChild(i) }?.let(pending::addLast)
        try {
            while (pending.isNotEmpty()) {
                val child = pending.removeFirst()
                try {
                    val label = readableLabel(child)
                    if (label.isNotBlank()) return label
                    if (!safeAccessibilityCall(false) { child.isPassword }) {
                        val childCount = safeAccessibilityCall(0) { child.childCount }.coerceAtMost(32 - pending.size)
                        for (i in 0 until childCount) safeAccessibilityCall<AccessibilityNodeInfo?>(null) { child.getChild(i) }?.let(pending::addLast)
                    }
                } finally { safeAccessibilityCall(Unit) { child.recycle() } }
            }
        } finally { while (pending.isNotEmpty()) safeAccessibilityCall(Unit) { pending.removeFirst().recycle() } }
        return ""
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
        val expectedLabel = args.optString("expectedLabel").takeIf(String::isNotBlank)
        val snapshotLabel = snapshot.items.firstOrNull { it.id == id }?.label.orEmpty()
        val originalBounds = Rect(ref.left, ref.top, ref.right, ref.bottom)
        var nearestClickableBounds: Rect? = null
        for (size in ref.path.size downTo 0) {
            val node = resolveNode(svc, ref, ref.path.take(size)) ?: continue
            try {
                if (safeAccessibilityCall(false) { node.isPassword }) return ActionResult(false, "node", "password_field_blocked")
                val liveLabel = safeNodeLabel(node)
                val actualLabel = liveLabel.ifBlank { if (expectedLabel == null) snapshotLabel else "" }
                if (size == ref.path.size && !LiveAccessibilityActionRules.expectedLabelMatches(expectedLabel, actualLabel)) {
                    val recovered = expectedLabel?.let { label ->
                        val fresh = captureSnapshot(svc)
                        val hits = fresh.items.filter { !it.ref.password && it.ref.packageName == ref.packageName &&
                            LiveAccessibilityActionRules.textMatchScore(label, it.label) >= 2 }
                        if (hits.size == 1) hits.first() else null
                    }
                    if (recovered != null) {
                        return clickText(svc, JSONObject().put("query", recovered.label), captureSnapshot(svc))
                            .copy(recoveredByLabel = true, matchedLabel = recovered.label)
                    }
                    return ActionResult(false, "node", "expected_label_mismatch", matchedLabel = actualLabel)
                }
                val bounds = Rect().also { safeAccessibilityCall(Unit) { node.getBoundsInScreen(it) } }
                val isTarget = size == ref.path.size
                val clickable = safeAccessibilityCall(false) { node.isClickable }
                if (!isTarget && !clickable) continue
                if (!isTarget && nearestClickableBounds == null && !bounds.isEmpty) nearestClickableBounds = Rect(bounds)
                if (safeAccessibilityCall(false) { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }) {
                    val point = center(bounds.takeIf { !it.isEmpty } ?: nearestClickableBounds ?: originalBounds)
                    return ActionResult(true, "node", xPx = point.x.toInt(), yPx = point.y.toInt(), matchedLabel = actualLabel)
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
            matchedLabel = snapshotLabel,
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
            if (!safeAccessibilityCall(false) { svc.setNodeTextWithFallback(node, text) }) return ActionResult(false, "node", "set_text_failed")
            if (args.optBoolean("submit", false)) {
                var submitted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    safeAccessibilityCall(false) {
                        node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                    }
                if (!submitted) submitted = clickAdjacentSubmit(svc, ref)
                if (!submitted) return ActionResult(false, "node", "submit_unsupported")
            }
            return ActionResult(true, "node", matchedLabel = sendButtonLabelOrNull(svc, ref) ?: "")
        } finally { safeAccessibilityCall(Unit) { node.recycle() } }
    }

    private fun sendButtonLabelOrNull(svc: MinisAccessibilityService, edited: UiNodeRef): String? {
        val snapshot = currentSnapshot ?: return null
        val labels = setOf("send", "إرسال", "ابعث", "ارسل")
        return snapshot.items.firstOrNull { c ->
            c.actions.contains('c') && !c.ref.password && c.ref.packageName == edited.packageName &&
                c.label.trim().lowercase(Locale.ROOT) in labels
        }?.label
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
        var result = dispatchTapOnce(svc, x, y)
        if (LiveAccessibilityActionRules.shouldRetryGesture(result.name)) {
            try { Thread.sleep(120L) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            result = dispatchTapOnce(svc, x, y)
        }
        return result
    }

    private fun dispatchTapOnce(svc: MinisAccessibilityService, x: Float, y: Float): GestureDispatchResult {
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

    private fun writeFocused(svc: MinisAccessibilityService, text: String, snapshot: UiTreeSnapshot): ActionResult {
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
                        val set = safeAccessibilityCall(false) { svc.setNodeTextWithFallback(node, text) }
                        return ActionResult(set, "node", "set_text_failed".takeUnless { set })
                    }
                    val count = safeAccessibilityCall(0) { node.childCount }.coerceAtMost(MAX_VISITED_NODES)
                    for (index in 0 until count) safeAccessibilityCall<AccessibilityNodeInfo?>(null) { node.getChild(index) }?.let(pending::addLast)
                } finally { safeAccessibilityCall(Unit) { node.recycle() } }
            }
        } finally { while (pending.isNotEmpty()) safeAccessibilityCall(Unit) { pending.removeFirst().recycle() } }
        if (!foundPassword) {
            val firstVisibleEditor = snapshot.items.firstOrNull { it.actions.contains('e') && !it.ref.password }
            if (firstVisibleEditor != null) {
                val node = resolveNode(svc, firstVisibleEditor.ref, firstVisibleEditor.ref.path)
                if (node != null) try {
                    if (safeAccessibilityCall(false) { node.isPassword }) return ActionResult(false, "node", "password_field_blocked")
                    val set = safeAccessibilityCall(false) { svc.setNodeTextWithFallback(node, text) }
                    return ActionResult(set, "node", "set_text_failed".takeUnless { set }, matchedLabel = firstVisibleEditor.label)
                } finally { safeAccessibilityCall(Unit) { node.recycle() } }
            }
        }
        return ActionResult(false, "node", if (foundPassword) "password_field_blocked" else "focused_field_not_found")
    }

    private fun isLockScreen(snapshot: UiTreeSnapshot): Boolean {
        val labels = snapshot.items.joinToString(" ") { it.label }.lowercase(Locale.ROOT)
        val markers = listOf("بصمة", "وجه", "pin", "pattern", "password", "كلمة المرور", "غير مقفل", "قفل الشاشة", "face unlock", "fingerprint")
        return markers.any { labels.contains(it) } && snapshot.packageName.contains("systemui", ignoreCase = true)
    }

    private fun recoverSetText(svc: MinisAccessibilityService, args: JSONObject, fresh: UiTreeSnapshot): ActionResult? {
        val text = args.optString("text"); val hint = args.optString("hint")
        val hintItem = if (hint.isNotBlank()) {
            fresh.items.filter { it.actions.contains('e') && !it.ref.password }
                .mapNotNull { c -> LiveAccessibilityActionRules.textMatchScore(hint, c.label).takeIf { it > 0 }?.let { c to it } }
                .sortedByDescending { it.second }.firstOrNull()?.first
        } else null
        val item = hintItem ?: fresh.items.firstOrNull { it.actions.contains('e') && !it.ref.password } ?: return null
        val node = resolveNode(svc, item.ref, item.ref.path) ?: return null
        return try {
            if (safeAccessibilityCall(false) { node.isPassword }) null
            else if (safeAccessibilityCall(false) { svc.setNodeTextWithFallback(node, text) }) ActionResult(true, "node", matchedLabel = item.label)
            else null
        } finally { safeAccessibilityCall(Unit) { node.recycle() } }
    }

    private fun openApp(requestedName: String): ActionResult {
        val key = LiveAccessibilityActionRules.normalizeAppName(requestedName)
        if (key.isBlank()) return ActionResult(false, "open_app", "app_name_required")
        val alias = LiveAccessibilityActionRules.packageAlias(requestedName)
        var packageName = when (alias) {
            "camera" -> resolveIntentPackage(Intent(MediaStore.ACTION_IMAGE_CAPTURE))
            "phone" -> resolveIntentPackage(Intent(Intent.ACTION_DIAL))
            else -> alias?.takeIf { context.packageManager.getLaunchIntentForPackage(it) != null }
        }
        if (packageName == null) {
            val apps = installedApps()
            packageName = apps[key]
            if (packageName == null && key in setOf("notes", "الملاحظات", "ملاحظات")) {
                packageName = apps.entries.firstOrNull { (label, _) ->
                    label.contains("notes") || label.contains("ملاحظ") || label.contains("memo")
                }?.value
            }
        }
        if (packageName == null && requestedName.contains('.')) packageName = requestedName.takeIf { context.packageManager.getLaunchIntentForPackage(it) != null }
        val appsList = if (packageName == null) installedAppList() else emptyList()
        if (packageName == null && appsList.isNotEmpty()) {
            packageName = LiveAppMatcher.find(requestedName, appsList).firstOrNull()?.packageName
        }
        val resolvedPackage = packageName ?: return ActionResult(false, "open_app", "app_match_not_found",
            suggestedMatches = LiveAppMatcher.suggestedLabels(requestedName, appsList))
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

    private fun installedAppList(): List<InstalledApp> {
        val result = ArrayList<InstalledApp>()
        try {
            val launchIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            context.packageManager.queryIntentActivities(launchIntent, 0).forEach { info ->
                val pkg = info.activityInfo?.packageName ?: return@forEach
                val label = runCatching { info.loadLabel(context.packageManager).toString() }.getOrDefault("")
                if (label.isNotBlank()) result += InstalledApp(label, pkg)
            }
        } catch (_: Exception) { }
        return result.distinctBy { it.packageName }
    }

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
        private const val MIN_STABILITY_MS = 100L
        private const val MAX_STABILITY_MS = 650L
        private const val POLL_INTERVAL_MS = 100L
        private val NODE_ACTIONS = setOf("click_node", "set_text", "scroll")
        private val STATE_CHANGING_TOOLS = setOf("tap", "click_text", "swipe", "click_node", "set_text", "scroll", "type_text", "back", "home", "open_app")
        private val BATCH_COMMAND_ORDER = listOf("open_app", "click_text", "click_node", "type_text", "tap", "scroll", "wait_ms", "back", "home")
    }
}
