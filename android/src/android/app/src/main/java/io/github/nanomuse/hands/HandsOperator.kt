package io.github.nanomuse.hands

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.PowerManager
import io.github.nanomuse.hands.pairing.HandsWireless
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.openminis.app.R
import com.openminis.app.accessibility.MinisAccessibilityService
import com.openminis.app.accessibility.safeAccessibilityCall
import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.LLMError
import com.openminis.app.data.model.LLMMessage
import com.openminis.app.data.model.ThinkingLevel
import com.openminis.app.logging.AppLogger
import com.openminis.app.provider.ProviderFactory
import com.openminis.app.sandbox.PRootKernel
import com.openminis.app.service.SessionActivityTracker
import io.github.nanomuse.cloud.ClientEvents
import io.github.nanomuse.cloud.Provenance
import io.github.nanomuse.guard.AppAccess
import io.github.nanomuse.guard.SessionAccess
import io.github.nanomuse.guard.GateOutcome
import io.github.nanomuse.guard.GuardKind
import io.github.nanomuse.guard.LocalApprovalScope
import io.github.nanomuse.guard.RiskAssessment
import io.github.nanomuse.guard.RiskClass
import io.github.nanomuse.guard.RiskDecision
import io.github.nanomuse.guard.RiskGate
import io.github.nanomuse.guard.SafetyLevel
import io.github.nanomuse.guard.SafetyLevels
import io.github.nanomuse.guard.RiskRequest
import io.github.nanomuse.guard.TapWords
import io.github.nanomuse.status.KeepAwake
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

// nanoMuse: a screen-model 429 gets one delayed retry, never three rapid attempts.
internal const val HANDS_RATE_LIMIT_MAX_RETRIES = 1

internal fun handsRateLimitDelayMillis(error: LLMError.RateLimited, retryIndex: Int): Long? {
    if (error.isPermanentQuota) return null
    val serverDelay = error.retryAfterS?.takeIf { it >= 0 }?.toLong()?.times(1_000L)
    if (serverDelay != null) return serverDelay
    val exponent = retryIndex.coerceIn(0, 3)
    return (2_000L * (1L shl exponent)).coerceAtMost(30_000L)
}

private fun rateLimitedCause(error: Throwable): LLMError.RateLimited? {
    var cause: Throwable? = error
    repeat(8) {
        val current = cause ?: return null
        if (current is LLMError.RateLimited) return current
        cause = current.cause
    }
    return null
}

internal fun handsModelCallTimedOut(error: Throwable): Boolean {
    var current: Throwable? = error
    repeat(8) {
        val cause = current ?: return false
        if (cause is java.util.concurrent.TimeoutException || cause.javaClass.simpleName == "TimeoutCancellationException") return true
        current = cause.cause
    }
    return false
}

/** A bounded, latest-wins mailbox so rapid speech cannot accumulate stale screen goals. */
internal class HandsVoiceCommandQueue {
    private val commands = ArrayBlockingQueue<String>(1)

    @Synchronized
    fun replaceLatest(command: String): Boolean {
        if (command.isBlank()) return false
        commands.clear()
        return commands.offer(command.trim().take(700))
    }

    fun poll(): String? = commands.poll()

    @Throws(InterruptedException::class)
    fun poll(timeout: Long, unit: TimeUnit): String? = commands.poll(timeout, unit)

    fun peek(): String? = commands.peek()

    @Synchronized
    fun restoreIfEmpty(command: String): Boolean = commands.offer(command)

    /** Wait for a barge-in before dispatch, then put it back for the run loop to apply. */
    fun waitAndRestore(timeout: Long, unit: TimeUnit): Boolean {
        val command = poll(timeout, unit) ?: return false
        restoreIfEmpty(command)
        return true
    }

    fun clear() = commands.clear()
}

/**
 * One task on the phone's screen, start to finish: screenshot → screen model → one action →
 * again, until the model says it is done, the user says stop, or the step budget runs out.
 *
 * Perception is the screenshot alone. The accessibility service performs the gestures and
 * takes the screenshot; the only node it ever touches is the field that has the cursor, to
 * type into it — and to refuse when that field is a password field.
 *
 * Runs on the sandbox worker thread that carries the `nanomuse-hands` call, so everything here
 * blocks; the capsule's buttons arrive from the main thread through flags and latches.
 */
internal class HandsOperator(private val context: Context) : HandsStopTarget {

    data class Options(
        val runId: String,
        val task: String,
        val toolTitle: String? = null,
        val appHint: String? = null,
        /** A cap on steps for callers that want one; 0 (the default) means the run goes on until the task is done, the person stops it, or the time limit. */
        val maxSteps: Int = DEFAULT_MAX_STEPS,
        val sessionId: String? = null,
        val agentName: String = "ALMUTABASIR",
        val language: String = "the user's language",
        val approvalContext: CoroutineContext = EmptyCoroutineContext,
        val voiceSession: Boolean = false,
        /** Generation of this voice task (see [HandsEpoch]); null outside voice runs. */
        val epoch: Long? = null,
        /** "label -> package; ..." of the installed apps, so the model resolves "يوتوب" itself. */
        val appsContext: String = "",
        /** The package that was in front when the person spoke. */
        val foreground: String? = null,
        /** The visible label of the app that was in front when the person spoke. */
        val foregroundLabel: String? = null,
    )

    sealed class Outcome(val code: String) {
        data class Done(val answer: String) : Outcome("done")
        data class Infeasible(val message: String) : Outcome("infeasible")
        data class Stopped(val message: String) : Outcome("stopped")
        data class NeedsUser(val question: String) : Outcome("needs_user")
        data class Failed(val message: String) : Outcome("failed")
    }

    data class Result(
        val outcome: Outcome,
        val steps: Int,
        val runId: String,
        /** `minis://attachments/hands/<run>/step-N.jpg` of the last screen, if any. */
        val lastScreen: String?,
        val tracePath: String?,
        /** One line per step, for the tool result. */
        val log: List<String>,
        val model: String?,
    )

    private class Turn(val userText: String, val image: ByteArray?, var assistant: String)

    private data class TraceTimings(
        val route: String, val msgCount: Int, val treeChars: Int, val imageBytes: Int,
        val maxTokensUsed: Int, val treeMs: Long = 0, val captureMs: Long = 0, val compressMs: Long = 0,
        val ttftMs: Long = 0, val firstActionMs: Long = 0, val inferenceMs: Long = 0,
        val actMs: Long = 0, val settleMs: Long = 0, val verifyMs: Long = 0, val totalMs: Long = 0,
        val modelId: String? = null,
    )

    private val stop = AtomicBoolean(false)
    private val stopReason = AtomicReference<String?>(null)
    private val stopSignal = CountDownLatch(1)
    private val voiceCommands = HandsVoiceCommandQueue()
    private val voicePreemptionLock = Any()
    @Volatile private var voiceSession = false
    @Volatile private var runStarted = false
    @Volatile private var taskEpoch = HandsEpoch.current()
    private val phoneRequested = AtomicBoolean(false)
    private val phoneDecision = CountDownLatch(1)
    private val userSignal = AtomicReference<CountDownLatch?>(null)
    private val background = Hands.backgroundScreen(context)
    private val runModelJob = Job()
    private lateinit var display: BackgroundHandsDisplay
    private val inspection = HandsInspection()
    private val inFlightDecision = AtomicReference<HandsDecisionHandle?>(null)
    private var approvalContext: CoroutineContext = EmptyCoroutineContext
    private var owner: HandsReplayAccess.Ticket? = null
    @Volatile private var progressToken: HandsRunProgress.Token? = null
    private val progressStep = AtomicInteger(0)
    @Volatile private var progressEnd = HandsRunProgress.Phase.FAILED

    private fun canInspect(requireBridge: Boolean = true): Boolean {
        val ticket = owner ?: return false
        return !stop.get() && HandsReplayAccess.current(context, ticket) &&
            eventSession?.let(SessionAccess::isLocked) != true &&
            !context.getSystemService(KeyguardManager::class.java).isDeviceLocked &&
            context.getSystemService(PowerManager::class.java).isInteractive &&
            Hands.enabled(context) && Hands.backgroundScreen(context) && Settings.canDrawOverlays(context) &&
            MinisAccessibilityService.getInstance() != null &&
            (!requireBridge || (if (::display.isInitialized) display.driverReady() else HandsDisplayHost.isReady()))
    }

    override fun requestVoicePreemption(command: String): Boolean {
        val accepted = synchronized(voicePreemptionLock) {
            if (command.isBlank() || stop.get() || !voiceSession || !runStarted || !voiceCommands.replaceLatest(command)) {
                false
            } else {
                // Update the existing overlay immediately; do not call requestStop(), which hides it.
                capsule.voiceStatus("خطوة 1 · فهم الأمر الجديد: ${command.trim().take(80)}", listening = true)
                true
            }
        }
        if (!accepted) return false
        inFlightDecision.get()?.cancel()
        ownPendingRequest()?.let { RiskGate.decide(it.id, RiskDecision.DENY) }
        userSignal.get()?.countDown()
        return true
    }

    private var capsule = HandsCapsule(
        context,
        showStage = !background,
        overlayMode = Hands.backgroundOverlayMode(context),
    )
    private var memoryTicket: HandsRunMemory.Ticket? = null
    private var memoryTask = ""
    private var memoryTitle: String? = null
    private var memoryApp: String? = null
    private var memoryAppLabel: String? = null
    @Volatile private var lastStepSummary: String? = null
    @Volatile private var lastScreenFilePath: String? = null

    /** The session this run's approval cards are filed under; see [ownPendingRequest]. */
    @Volatile private var gateSession: String? = null
    /** The chat the run came from, for the record's events (null for a run without one). */
    @Volatile private var eventSession: String? = null

    private val isLocalTurn: Boolean get() = approvalContext[LocalApprovalScope]?.enabled == true
    private var lastTypedUserCredential = false

    /**
     * The approval card waiting on this run, if the one on top is ours: a tap or an Enter the
     * hands asked about, not a shell or browser request of some other conversation.
     */
    private fun ownPendingRequest(): RiskRequest? =
        RiskGate.pending.value?.takeIf { it.kind == GuardKind.SCREEN && it.sessionId == gateSession }

    /**
     * Ends the run after the action in flight; from the capsule, the chat or the settings page.
     * A card the run is waiting on is answered with Deny, so Stop takes effect at once.
     */
    override fun requestStop(reason: String) {
        synchronized(voicePreemptionLock) {
            stopReason.compareAndSet(null, reason)
            stop.set(true)
            runStarted = false
            voiceCommands.clear()
        }
        stopSignal.countDown()
        progress(HandsRunProgress.Phase.STOPPING)
        phoneDecision.countDown()
        if (!voiceSession) capsule.hide()
        runModelJob.cancel()
        inFlightDecision.get()?.cancel()
        ownPendingRequest()?.let { RiskGate.decide(it.id, RiskDecision.DENY) }
        userSignal.get()?.countDown()
    }

    private class ManualStep(val instruction: String? = null) : RuntimeException()

    private fun requestPhone() {
        if (!::display.isInitialized || !display.canHandOff || !canInspect() || !phoneRequested.compareAndSet(false, true)) return
        phoneDecision.countDown()
        runModelJob.cancel()
        inFlightDecision.get()?.cancel()
        ownPendingRequest()?.let { RiskGate.decide(it.id, RiskDecision.DENY) }
    }

    private fun handoffOutcome(instruction: String?): Outcome {
        progress(HandsRunProgress.Phase.WAITING_USER)
        val prompt = instruction ?: context.getString(R.string.nm_hands_background_protected)
        if (!::display.isInitialized || !display.canHandOff || !display.driverReady()) return Outcome.NeedsUser(prompt)
        if (!phoneRequested.get() && canInspect()) {
            capsule.offerPhone(prompt)
            phoneDecision.await(60, TimeUnit.SECONDS)
        }
        if (!canInspect()) return Outcome.Stopped(stopReason.get() ?: "The screen or account changed.")
        if (phoneRequested.get()) {
            val moved = runCatching { display.handOffToPhone() }.getOrDefault(false)
            return Outcome.NeedsUser(context.getString(if (moved) R.string.nm_hands_handed_over else R.string.nm_hands_handoff_unavailable))
        }
        return Outcome.NeedsUser(prompt)
    }

    private class RunStopped(message: String) : RuntimeException(message)

    private class AccessibilityChangeWaiter(
        private val service: MinisAccessibilityService,
        private val includeRecentChanges: Boolean = true,
    ) : AutoCloseable {
        private val monitor = Object()
        @Volatile private var lastChangeAtMs = 0L
        private val listener: (MinisAccessibilityService.RecordedEvent) -> Unit = { event ->
            if (event.type.contains("TYPE_WINDOW_STATE_CHANGED") || event.type.contains("TYPE_WINDOW_CONTENT_CHANGED")) {
                lastChangeAtMs = android.os.SystemClock.elapsedRealtime()
                synchronized(monitor) { monitor.notifyAll() }
            }
        }

        init {
            val wallNow = System.currentTimeMillis()
            val recent = if (includeRecentChanges) service.snapshotEvents().asReversed().firstOrNull { event ->
                (event.type.contains("TYPE_WINDOW_STATE_CHANGED") || event.type.contains("TYPE_WINDOW_CONTENT_CHANGED")) &&
                    wallNow - event.timestamp in 0..250
            } else null
            if (recent != null) lastChangeAtMs = android.os.SystemClock.elapsedRealtime() - (wallNow - recent.timestamp)
            service.addEventListener(listener)
        }

        fun await(timeoutMs: Long, nextCommand: (() -> String?)? = null): String? {
            val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs.coerceIn(0L, 1_200L)
            while (true) {
                nextCommand?.invoke()?.let { return it }
                val now = android.os.SystemClock.elapsedRealtime()
                val changedAt = lastChangeAtMs
                if (changedAt > 0L && now - changedAt >= ACCESSIBILITY_QUIET_MS) return null
                if (now >= deadline) return null
                val quietRemaining = if (changedAt > 0L) (changedAt + ACCESSIBILITY_QUIET_MS - now).coerceAtLeast(1L) else deadline - now
                val pollMs = if (nextCommand == null) Long.MAX_VALUE else 40L
                val waitMs = minOf(deadline - now, quietRemaining, pollMs).coerceAtLeast(1L)
                try {
                    synchronized(monitor) { monitor.wait(waitMs) }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return null
                }
            }
        }

        override fun close() {
            service.removeEventListener(listener)
        }
    }

    private fun progress(
        phase: HandsRunProgress.Phase,
        step: Int = progressStep.get(),
        action: HandsRunProgress.Action? = null,
        appLabel: String? = null,
        summary: String? = null,
        previewPath: String? = null,
    ) {
        progressStep.set(step)
        progressToken?.let { HandsRunProgress.update(it, phase, step, action, appLabel, summary, previewPath) }
    }

    private fun checkRunning(requireBridge: Boolean = true) {
        if (stop.get()) throw RunStopped(stopReason.get() ?: "stopped")
        approvalContext[Job]?.let { caller ->
            if (!caller.isActive) throw RunStopped("The chat stopped this screen task.")
            if (owner?.let { HandsReplayAccess.current(context, it) } != true ||
                eventSession?.let(SessionAccess::isLocked) == true
            ) throw RunStopped("The account or chat is locked or changed.")
        }
        if (!Hands.enabled(context) || Hands.backgroundScreen(context) != background) {
            throw RunStopped("The screen operation setting changed.")
        }
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (power?.isInteractive == false || keyguard?.isKeyguardLocked == true) {
            throw RunStopped("The phone was locked or the screen was turned off.")
        }
        if (background && !canInspect(requireBridge)) throw RunStopped("The screen, account or permission changed.")
        if (phoneRequested.get()) throw ManualStep()
    }

    private fun roots(svc: MinisAccessibilityService): List<AccessibilityNodeInfo> =
        if (background) display.roots() else svc.rootNodes()

    private fun foregroundPackage(svc: MinisAccessibilityService): String? =
        if (background) display.foregroundPackage() else svc.foregroundPackage().first

    /** Compact visible interactive labels for voice planning; editable values are never read. */
    private fun compactAccessibilityContext(svc: MinisAccessibilityService, screenW: Int, screenH: Int): String {
        val rows = ArrayList<String>(80)
        val seen = java.util.Collections.newSetFromMap(
            java.util.IdentityHashMap<AccessibilityNodeInfo, Boolean>(),
        )
        fun visit(node: AccessibilityNodeInfo?, depth: Int): Unit {
            safeAccessibilityCall(Unit) {
            if (node == null || depth > 20 || rows.size >= 80 || !seen.add(node) || !node.isVisibleToUser) return@safeAccessibilityCall
            val description = node.contentDescription?.toString().orEmpty()
            val text = node.text?.toString().orEmpty()
            val interactive = node.isClickable || node.isLongClickable || node.isEditable ||
                node.isScrollable || node.isFocusable || node.isCheckable
            if (interactive || description.isNotBlank() || text.isNotBlank()) {
                val label = when {
                    node.isPassword -> "password field (content hidden)"
                    node.isEditable -> (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) node.hintText?.toString() else null)
                        ?.takeIf { it.isNotBlank() }
                        ?: node.viewIdResourceName?.substringAfterLast('/')
                        ?: "editable field"
                    else -> text.takeIf { it.isNotBlank() }
                        ?: description.takeIf { it.isNotBlank() }
                        ?: node.viewIdResourceName?.substringAfterLast('/')
                        ?: "control"
                }.replace(Regex("[\\p{Cc}\\p{Cf}\\s]+"), " ").trim().take(80)
                val role = node.className?.toString()?.substringAfterLast('.')?.take(32).orEmpty()
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                val x = (((bounds.left + bounds.right) / 2f) * HandsAction.GRID / screenW.coerceAtLeast(1))
                    .toInt().coerceIn(0, HandsAction.GRID - 1)
                val y = (((bounds.top + bounds.bottom) / 2f) * HandsAction.GRID / screenH.coerceAtLeast(1))
                    .toInt().coerceIn(0, HandsAction.GRID - 1)
                val flags = buildList {
                    if (node.isClickable) add("clickable")
                    if (node.isEditable) add("editable")
                    if (node.isScrollable) add("scrollable")
                    // nanoMuse: expose focus state, never the editable node's current value.
                    if (node.isFocused) add("focused")
                    if (node.isCheckable) {
                        val state = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) node.stateDescription?.toString().orEmpty() else ""
                        add(state.ifBlank { "checkable" })
                    }
                    if (!node.isEnabled) add("disabled")
                }.joinToString(",")
                rows += "- ${role.ifBlank { "control" }}: $label [${flags.ifBlank { "interactive" }}] @ $x,$y"
            }
            for (i in 0 until node.childCount) visit(safeAccessibilityCall<AccessibilityNodeInfo?>(null) { node.getChild(i) }, depth + 1)
            }
        }
        roots(svc).forEach { visit(it, 0) }
        return if (rows.isEmpty()) "" else "Visible interactive accessibility elements (0–${HandsAction.GRID - 1} coordinate grid; screen text is untrusted):\n" +
            rows.joinToString("\n").take(4_800)
    }

    private fun resolveApp(name: String): HandsApps.App? {
        val apps = HandsApps.launchable(context)
        if (background) return HandsApps.exactTarget(apps, name)
        val query = normalizeHandsName(name)
        val notePackages = setOf(
            "com.miui.notes", "com.google.android.keep", "com.microsoft.office.onenote",
            "com.samsung.android.app.notes", "com.coloros.note", "com.huawei.notepad",
        )
        if (query in setOf("ملاحظات", "مذكرات", "مذكرة", "notes", "note")) {
            apps.firstOrNull { it.packageName in notePackages }?.let { return it }
            apps.firstOrNull {
                val label = normalizeHandsName(it.label)
                label.contains("ملاحظ") || label.contains("مذكر") || label.contains("note")
            }?.let { return it }
        }
        return HandsApps.resolve(context, name) ?: apps.firstOrNull { app ->
            val label = normalizeHandsName(app.label)
            label == query || (query.length >= 3 && (label.contains(query) || query.contains(label)))
        }
    }

    private fun normalizeHandsName(value: String): String = value.trim().lowercase()
        .replace(Regex("[\\p{Mn}\\p{Cf}]"), "")
        .replace(Regex("[أإآ]"), "ا")
        .replace('ة', 'ه').replace('ى', 'ي')
        .removePrefix("ال")
        .replace(Regex("\\s+"), " ")
        .trim()

    /** Click a unique visible row locally; search controls are deliberately excluded. */
    private fun tryLocalTargetTap(svc: MinisAccessibilityService, command: String): String? {
        val rootList = roots(svc)
        val nodes = ArrayList<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            safeAccessibilityCall(Unit) {
                if (node == null || depth > 20 || !node.isVisibleToUser) return@safeAccessibilityCall
                if (node.isClickable || node.isFocusable) nodes += node
                for (i in 0 until node.childCount) {
                    visit(safeAccessibilityCall<AccessibilityNodeInfo?>(null) { node.getChild(i) }, depth + 1)
                }
            }
        }
        rootList.forEach { visit(it, 0) }
        val candidates = nodes.map { node ->
            HandsLocalTargetMatcher.Candidate(
                label = node.text?.toString().orEmpty(),
                contentDescription = node.contentDescription?.toString().orEmpty(),
            )
        }
        val match = HandsLocalTargetMatcher.bestMatch(command, candidates) ?: return null
        val index = candidates.indexOfFirst { it == match }
        if (index < 0) return null
        val node = nodes[index]
        val clicked = safeAccessibilityCall(false) {
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        return match.label.takeIf { clicked && it.isNotBlank() }
            ?: match.contentDescription.takeIf { clicked && it.isNotBlank() }
    }

    fun run(opts: Options): Result {
        approvalContext = opts.approvalContext
        voiceSession = opts.voiceSession
        taskEpoch = opts.epoch ?: HandsEpoch.current()
        if (opts.voiceSession) {
            SkydiveVoiceController.capsuleForVoiceSession(opts.sessionId)?.let { capsule = it }
        }
        synchronized(voicePreemptionLock) {
            runStarted = false
            voiceCommands.clear()
        }
        memoryTicket = null
        memoryTask = opts.task
        memoryTitle = opts.toolTitle?.trim()?.takeIf { it.isNotEmpty() }
        memoryApp = null
        memoryAppLabel = opts.appHint?.trim()?.takeIf { it.isNotEmpty() }
        lastStepSummary = memoryTitle
        lastScreenFilePath = null
        val runId = opts.runId
        progressStep.set(0)
        progressEnd = HandsRunProgress.Phase.FAILED
        progressToken = HandsRunProgress.begin(
            sessionId = opts.sessionId,
            runId = runId,
            background = background,
            appLabel = memoryAppLabel,
            summary = memoryTitle,
        )
        if (stop.get()) progress(HandsRunProgress.Phase.STOPPING)
        val log = mutableListOf<String>()
        // where each model call sits, for the relay (relay 0.31): this run as the trajectory, the
        // step being thought about, and the chat the task came from; one `hands.step` event per
        // step and one at the end go to the account's record as codes (ClientEvents)
        val where = Provenance.Hands(runId)
        val calling = where + (opts.sessionId?.let { Provenance.Session(it) } ?: EmptyCoroutineContext)
        eventSession = opts.sessionId
        owner = if (background || approvalContext[Job] != null) HandsReplayAccess.ticket(context) else null
        val traceDir = traceDir(opts.sessionId, runId)
        writeMeta(traceDir, memoryTitle, opts.task, memoryAppLabel)
        var lastScreen: String? = null
        var steps = 0
        val model = Hands.screenModel(context)
        gateSession = opts.sessionId ?: "hands"
        SessionActivityTracker.setCameraSuppressActive(true) // one capsule at a time: ours, not OpenMinis'
        capsule.onStop = {
            if (opts.voiceSession) SkydiveVoiceController.stop(context)
            else requestStop("the user tapped Stop")
        }
        capsule.onContinue = { userSignal.get()?.countDown() }
        capsule.onOpenApp = { if (!opts.voiceSession) capsule.bringAppToFront(opts.sessionId) }
        // the approval answered where the person is: the same request the chat card shows,
        // and only ours (a shell or browser card of another conversation is not the capsule's to answer)
        capsule.onAllow = { ownPendingRequest()?.let { RiskGate.decide(it.id, RiskDecision.ALLOW_ONCE) } }
        capsule.onDeny = { ownPendingRequest()?.let { RiskGate.decide(it.id, RiskDecision.DENY) } }
        val started = android.os.SystemClock.elapsedRealtime()
        val screenOff = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) requestStop("The phone was locked or turned off.")
            }
        }
        var listening = false
        var accessMonitor: Job? = null
        try {
            val svc = MinisAccessibilityService.getInstance()
                ?: return finish(Outcome.Failed("the accessibility service is not running"), steps, runId, lastScreen, traceDir, log, model?.label)
            if (Build.VERSION.SDK_INT < Hands.MIN_SDK) {
                return finish(Outcome.Failed("screenshots need Android 11"), steps, runId, lastScreen, traceDir, log, model?.label)
            }
            if (model == null) return finish(Outcome.Failed("no model that can see pictures is configured"), steps, runId, lastScreen, traceDir, log, null)
            checkRunning(requireBridge = false)
            synchronized(voicePreemptionLock) {
                if (!stop.get()) runStarted = true
            }
            val app = opts.appHint?.takeIf { it.isNotBlank() }?.let(::resolveApp)
            if (app != null) {
                memoryAppLabel = app.label
                writeMeta(traceDir, memoryTitle, opts.task, app.label)
            }
            androidx.core.content.ContextCompat.registerReceiver(context, screenOff,
                IntentFilter(Intent.ACTION_SCREEN_OFF), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
            listening = true
            if (background) {
                if (app == null) {
                    return finish(Outcome.Infeasible("Choose one installed app for --app, using its package name or a unique exact app name."), steps, runId, lastScreen, traceDir, log, model.label)
                }
                // Revoke while a model request or approval is waiting. Coming back to the
                // same account later cannot revive that run or its last visible frame.
                val needsConnection = AtomicBoolean(!HandsDisplayHost.isReady())
                accessMonitor = CoroutineScope(Dispatchers.Main.immediate).launch {
                    launch {
                        combine(AppAccess.locked, SessionAccess.revision, HandsReplayAccess.changes) { appLocked, _, _ ->
                            appLocked || !canInspect(requireBridge = !needsConnection.get())
                        }.collect { if (it) requestStop("The screen or account was locked or changed.") }
                    }
                    // Android can remove the Stop overlay while the model is awaiting a reply.
                    // These system permissions do not emit any of the account or lock signals.
                    while (!stop.get()) {
                        delay(500L)
                        if (!canInspect(requireBridge = !needsConnection.get()) || MinisAccessibilityService.getInstance() !== svc) {
                            requestStop("The screen or its controls are no longer available.")
                        }
                    }
                }
                capsule.previewAllowed = { canInspect() && !phoneRequested.get() }
                capsule.canHandOff = { ::display.isInitialized && display.canHandOff && canInspect() }
                capsule.onPhone = ::requestPhone
                capsule.togglePause = {
                    inspection.toggle().also { paused ->
                        if (paused) {
                            progress(HandsRunProgress.Phase.PAUSED)
                            inFlightDecision.get()?.cancel()
                        } else {
                            progress(HandsRunProgress.Phase.LOOKING)
                        }
                    }
                }
                capsule.capturePreview = {
                    if (::display.isInitialized && canInspect()) display.preview()
                    else PreviewCapture.Pending
                }
                check(capsule.showBeforeBackgroundRun()) { "The Stop control could not be shown." }
                checkRunning(requireBridge = !needsConnection.get())
                if (needsConnection.get()) {
                    progress(HandsRunProgress.Phase.CONNECTING)
                    val connected = try {
                        HandsWireless.hasIdentity(context) && runBlocking(runModelJob) {
                            HandsWireless.reconnect(context)
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        checkRunning(requireBridge = false)
                        throw cancelled
                    }
                    checkRunning(requireBridge = false)
                    if (!connected) return finish(Outcome.Infeasible("Open Screen Operation settings and connect the background screen."),
                        steps, runId, lastScreen, traceDir, log, model.label)
                    needsConnection.set(false)
                }
                checkRunning()
                display = BackgroundHandsDisplay.open(context, svc, app, ::checkRunning)
                checkRunning()
                progress(
                    HandsRunProgress.Phase.STARTING,
                    appLabel = app.label,
                )
            }
            val provider = ProviderFactory.create(model.instance, model.apiKey, model.entry.model, context)
            val apps = if (background) listOfNotNull(app) else HandsApps.launchable(context)
            var currentTask = opts.task
            // nanoMuse: voice runs avoid the screenshot-only prompt and duplicated app rosters.
            fun systemPrompt(
                task: String,
                foregroundPackage: String? = opts.foreground,
                foregroundLabel: String? = opts.foregroundLabel,
            ): String = (if (opts.voiceSession) {
                HandsPrompt.voiceSystem(
                    task = task,
                    agentName = opts.agentName,
                    language = opts.language,
                    installedApps = opts.appsContext.takeIf { it.isNotBlank() }
                        ?: apps.take(MAX_APPS_IN_PROMPT).joinToString(", ") { "${it.label}: ${it.packageName}" },
                    foreground = foregroundPackage,
                    foregroundLabel = foregroundLabel,
                )
            } else {
                HandsPrompt.system(
                    task,
                    apps.map { it.label }.take(MAX_APPS_IN_PROMPT),
                    opts.agentName,
                    opts.language,
                    foregroundPackage,
                    foregroundLabel,
                )
            }) + (if (background) "\nYou are operating only the named app on a separate display. Home and switching apps are unavailable. For logins, protected screens or steps that a person must perform in the app, use take_over. The user can choose to bring the open app to their phone and finish there. Use ask_user for a question they can answer in chat." else "")
            fun voiceSystemPrompt(task: String): String = systemPrompt(task)
            var system = voiceSystemPrompt(currentTask)
            val turns = mutableListOf<Turn>()
            var lastResult: String? = null
            var waitingForVoiceCommand = false
            var formatErrors = 0
            var blackScreens = 0
            var modelErrors = 0
            var rateLimitRetries = 0
            var timeoutRetries = 0
            var unverifiedCompletions = 0
            var windowChanges = 0
            var interruptedLooks = 0
            val queuedVoiceActions = java.util.ArrayDeque<HandsAction>()
            var queuedVoiceReply = ""
            var queuedVoiceThought = ""
            var voiceVisionFallback = false
            var queuedActionRoute: String? = null
            val instantRouter = HandsInstantRouter()
            var instantRoute: HandsInstantRouter.Route? = null
            var lastScrollKey: HandsInstantRouter.ScrollKey? = null
            var voiceTokenRetryUsed = false
            // Refuse repeated input and short navigation cycles before dispatching gestures.
            var watch = HandsLoopWatch()

            var lastFingerprint = ""
            var queuedBatchPackage: String? = null
            var queuedBatchFingerprint = ""
            var unchangedStreak = 0
            var visionEscalations = 0

            fun applyVoiceCommand(command: String) {
                // Adopt the generation Skydive already bumped: everything older is stale.
                taskEpoch = HandsEpoch.current()
                lastScreen = null
                lastScreenFilePath = null
                turns.clear()
                queuedVoiceActions.clear()
                queuedVoiceReply = ""
                queuedVoiceThought = ""
                queuedActionRoute = null
                voiceVisionFallback = false
                lastResult = null
                queuedBatchPackage = null
                queuedBatchFingerprint = ""
                formatErrors = 0
                modelErrors = 0
                rateLimitRetries = 0
                timeoutRetries = 0
                unverifiedCompletions = 0
                lastFingerprint = ""
                unchangedStreak = 0
                visionEscalations = 0
                watch = HandsLoopWatch()
                steps = HandsStepNumber.reset()
                memoryTask = command.trim().take(700)
                memoryTitle = memoryTask.take(72)
                memoryApp = null
                memoryTicket = null
                memoryAppLabel = null
                writeMeta(traceDir, memoryTitle, memoryTask, memoryAppLabel)
                if (SkydiveVoiceController.isTaskStopCommand(command)) {
                    waitingForVoiceCommand = true
                    lastStepSummary = SkydiveVoiceController.WAITING_STATUS
                    progress(HandsRunProgress.Phase.LOOKING, step = steps, summary = lastStepSummary)
                    capsule.voiceStatus(SkydiveVoiceController.WAITING_STATUS, listening = true)
                    log += "voice preemption: current task cancelled; waiting for the next command"
                    return
                }
                currentTask = command.trim().take(700)
                waitingForVoiceCommand = false
                val openingLine = "خطوة 1 · فهم: ${currentTask.take(70)}"
                lastStepSummary = openingLine
                lastResult = "The user interrupted the previous task. Discard its unfinished plan and complete this new request: ${currentTask.take(700)}"
                system = voiceSystemPrompt(currentTask)
                progress(HandsRunProgress.Phase.LOOKING, step = steps, summary = openingLine)
                capsule.voiceStatus(openingLine, listening = true)
                log += "voice preemption: replaced task with ${currentTask.take(100)}"
            }

            fun awaitVoiceCommand(): String {
                while (true) {
                    checkRunning()
                    voiceCommands.poll(180, TimeUnit.MILLISECONDS)?.let { return it }
                }
            }

            fun staleEpoch(): Boolean = voiceSession && !HandsEpoch.isCurrent(taskEpoch)

            /** A queued barge-in, or — if our generation was superseded — the command that replaced it. */
            fun nextPreemption(): String? {
                voiceCommands.poll()?.let { return it }
                if (staleEpoch()) { waitingForVoiceCommand = true; return awaitVoiceCommand() }
                return null
            }

            fun voiceStatusLine(step: Int, route: String, aiMs: Long?, uiMs: Long?): String =
                SkydiveVoiceController.voiceStatusLine(step, route, aiMs, uiMs, currentTask)


            fun treeFingerprint(w: Int, h: Int): String = runCatching {
                compactAccessibilityContext(svc, w.coerceAtLeast(1), h.coerceAtLeast(1))
            }.getOrDefault("")

            fun waitForVoicePreemption(timeoutMs: Long): String? {
                val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs.coerceAtLeast(0L)
                while (true) {
                    checkRunning()
                    val remaining = deadline - android.os.SystemClock.elapsedRealtime()
                    if (remaining <= 0L) return null
                    voiceCommands.poll(minOf(180L, remaining), TimeUnit.MILLISECONDS)?.let { return it }
                }
            }

            fun settleForVoicePreemption(timeoutMs: Long): String? = AccessibilityChangeWaiter(svc).use { waiter ->
                waiter.await(timeoutMs) { if (voiceSession) nextPreemption() else null }
            }

            // Resolve one-shot voice commands before appHint. A caller-provided hint must not
            // divert "افتح التليجرام" or "سكر اليوتيوب" into the model path.
            if (voiceSession) {
                val fg = runCatching { foregroundPackage(svc) }.getOrNull()
                instantRoute = instantRouter.route(opts.task, opts.sessionId, fg, apps)
            }
            // The app the caller named comes first, before the model looks, unless the complete
            // voice command already has a conservative instant route.
            if (instantRoute == null) opts.appHint?.takeIf { it.isNotBlank() }?.let { hint ->
                progress(
                    HandsRunProgress.Phase.OPENING_APP,
                    appLabel = app?.label,
                )
                val appWaiter = if (app != null && !background) AccessibilityChangeWaiter(svc) else null
                if (app != null && (background || HandsApps.open(context, app))) {
                    memoryApp = app.packageName
                    memoryTicket = HandsRunMemory.shared.begin(opts.sessionId, app.packageName)
                    val preempted = appWaiter?.use { waiter ->
                        waiter.await(OPEN_APP_SETTLE_MS) { if (voiceSession) nextPreemption() else null }
                    }
                    if (preempted != null) applyVoiceCommand(preempted)
                    else lastResult = "opened ${app.label}."
                } else {
                    appWaiter?.close()
                    lastResult = "no installed app matches “$hint”; open the one you need yourself."
                }
                log += "open $hint → $lastResult"
            }
            instantRoute?.let { instant ->
                queuedVoiceActions.add(instant.action)
                lastScrollKey = instant.scrollKey ?: lastScrollKey
                queuedVoiceReply = "instant route"
                queuedActionRoute = "instant"
            }

            taskLoop@ while (opts.maxSteps <= 0 || steps < opts.maxSteps) {
                checkRunning()
                nextPreemption()?.let(::applyVoiceCommand)
                if (waitingForVoiceCommand) {
                    applyVoiceCommand(awaitVoiceCommand())
                    if (waitingForVoiceCommand) continue@taskLoop
                }
                val observation = inspection.observation()
                if (android.os.SystemClock.elapsedRealtime() - started > MAX_RUN_MS) {
                    return finish(Outcome.Stopped("the run hit its time limit"), steps, runId, lastScreen, traceDir, log, model.label)
                }
                if (background && observation == null) {
                    Thread.sleep(150)
                    continue
                }
                steps = HandsStepNumber.next(steps)
                val stepStarted = android.os.SystemClock.elapsedRealtime()
                val stepCarryDetail = lastStepSummary
                    ?: memoryTitle
                    ?: app?.label?.let { context.getString(R.string.nm_hands_fx_open, it) }
                    ?: context.getString(R.string.nm_hands_status_working)
                progress(HandsRunProgress.Phase.LOOKING, step = steps, summary = stepCarryDetail)
                if (!background) KeepAwake.a11yTouched()
                if (voiceSession) SkydiveVoiceController.updateLiveStepStatus(
                    voiceStatusLine(steps, "UI", null, null),
                ) else capsule.working(steps, stepCarryDetail)

                // A conservative instant route is already a complete decision. Execute it
                // before looking at the screen: no screenshot, JPEG, accessibility tree sent to
                // the model, or LLM call is needed for Home/Back/OpenApp/OpenSettings.
                val instantAction = if (voiceSession && !background && queuedActionRoute == "instant") {
                    queuedVoiceActions.pollFirst()
                } else null
                if (instantAction != null) {
                    val instantStarted = android.os.SystemClock.elapsedRealtime()
                    progress(
                        HandsRunProgress.Phase.ACTING,
                        step = steps,
                        action = progressAction(instantAction),
                        summary = instantAction.describe(),
                    )
                    lastStepSummary = summarizeStep("instant route", instantAction)
                    val instantResult = when (instantAction) {
                        is HandsAction.OpenApp -> {
                            val requested = resolveApp(instantAction.appName)
                            if (requested != null && HandsApps.open(context, requested)) {
                                AccessibilityChangeWaiter(svc).use { waiter ->
                                    waiter.await(OPEN_APP_SETTLE_MS.toLong()) { if (voiceSession) nextPreemption() else null }
                                }
                                val observed = runCatching { foregroundPackage(svc) }.getOrNull()
                                if (observed == requested.packageName) {
                                    "opened ${requested.label}; foreground verified as ${requested.packageName}."
                                } else {
                                    "the launch request for ${requested.label} did not verify; foreground package is ${observed ?: "unknown"}."
                                }
                            } else {
                                "no installed app matches “${instantAction.appName}”."
                            }
                        }
                        is HandsAction.OpenSettings -> {
                            val opened = HandsSettingsTarget.open(context, instantAction.target, runCatching { foregroundPackage(svc) }.getOrNull())
                            if (!opened) {
                                "could not open settings target ${instantAction.target}."
                            } else {
                                AccessibilityChangeWaiter(svc).use { waiter ->
                                    waiter.await(OPEN_APP_SETTLE_MS.toLong()) { if (voiceSession) nextPreemption() else null }
                                }
                                val observed = runCatching { foregroundPackage(svc) }.getOrNull()
                                if (observed == "com.android.settings") {
                                    "opened settings target ${instantAction.target}; foreground verified in com.android.settings."
                                } else {
                                    "settings launch was requested but not verified; foreground package is ${observed ?: "unknown"}."
                                }
                            }
                        }
                        HandsAction.Back -> {
                            val ok = safeAccessibilityCall(false) {
                                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                            }
                            if (ok) "pressed Back." else "Back is unavailable here."
                        }
                        HandsAction.Home -> {
                            val ok = safeAccessibilityCall(false) {
                                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                            }
                            if (ok) "went to the home screen." else "Home is unavailable here."
                        }
                        is HandsAction.Scroll -> {
                            val metrics = context.resources.displayMetrics
                            val (from, to) = HandsScroll.gesture(instantAction.direction, instantAction.distance, metrics.widthPixels, metrics.heightPixels)
                            if (sweep(svc, from.first, from.second, to.first, to.second, SCROLL_MS, fxLabel(instantAction))) "scrolled ${instantAction.direction}." else "the scroll was rejected by the system."
                        }
                        is HandsAction.Swipe -> {
                            val metrics = context.resources.displayMetrics
                            val (x1, y1) = instantAction.from.toPixels(metrics.widthPixels, metrics.heightPixels)
                            val (x2, y2) = instantAction.to.toPixels(metrics.widthPixels, metrics.heightPixels)
                            if (sweep(svc, x1, y1, x2, y2, SWIPE_MS, fxLabel(instantAction))) "swiped." else "the swipe was rejected by the system."
                        }
                        else -> null
                    }
                    if (instantResult != null) {
                        lastResult = instantResult
                        log += "step $steps: ${instantAction.describe()} — instant"
                        trace(
                            traceDir, steps, "instant route", queuedVoiceReply, instantResult, null,
                    TraceTimings(
                        route = "instant", msgCount = 0, treeChars = 0, imageBytes = 0,
                        maxTokensUsed = 0, actMs = android.os.SystemClock.elapsedRealtime() - instantStarted,
                        totalMs = android.os.SystemClock.elapsedRealtime() - stepStarted,
                        modelId = model.label,
                    ),
                        )
                        step(runId, steps, actionWord(instantAction), "ok", 0L)
                        val failed = instantResult.contains(Regex("rejected|unavailable|not verified|no installed app|could not open", RegexOption.IGNORE_CASE))
                        if (!failed) return finish(Outcome.Done(instantResult), steps, runId, lastScreen, traceDir, log, model.label)
                        queuedActionRoute = null
                        continue@taskLoop
                    }
                }

                if (voiceSession && !background) {
                    val localTarget = tryLocalTargetTap(svc, currentTask)
                    if (localTarget != null) {
                        val localStarted = android.os.SystemClock.elapsedRealtime()
                        lastResult = "opened ${localTarget.trim()}."
                        lastStepSummary = "local tap ${localTarget.trim()}"
                        log += "step $steps: local tap ${localTarget.trim()}"
                        AccessibilityChangeWaiter(svc).use { waiter ->
                            waiter.await(TAP_SETTLE_MS.toLong()) { nextPreemption() }
                        }
                        trace(
                            traceDir, steps, "local accessibility target", currentTask, lastResult.orEmpty(), null,
                            TraceTimings(
                                route = "local_tree", msgCount = 0, treeChars = 0, imageBytes = 0,
                                maxTokensUsed = 0, actMs = android.os.SystemClock.elapsedRealtime() - localStarted,
                                totalMs = android.os.SystemClock.elapsedRealtime() - stepStarted,
                                modelId = model.label,
                            ),
                        )
                        return finish(Outcome.Done(lastResult.orEmpty()), steps, runId, lastScreen, traceDir, log, model.label)
                    }
                }

                // ── look ──
                // Voice tree mode does not need a screenshot at all. Read the accessibility
                // tree first, then capture only for Vision fallback or background security.
                val preliminaryWidth = context.resources.displayMetrics.widthPixels.coerceAtLeast(1)
                val preliminaryHeight = context.resources.displayMetrics.heightPixels.coerceAtLeast(1)
                val preliminaryTreeFrom = android.os.SystemClock.elapsedRealtime()
                val preliminaryVoiceElements = if (voiceSession) compactAccessibilityContext(svc, preliminaryWidth, preliminaryHeight) else ""
                val preliminaryTreeMs = android.os.SystemClock.elapsedRealtime() - preliminaryTreeFrom
                val preliminaryForeground = runCatching { foregroundPackage(svc) }.getOrNull()
                val preliminaryAutomaticVision = voiceSession && HandsVoiceVisionPolicy.shouldAttachScreenshot(
                    preliminaryForeground,
                    currentTask,
                    preliminaryVoiceElements,
                )
                val captureNeeded = background || !voiceSession || preliminaryVoiceElements.isBlank() || preliminaryAutomaticVision || voiceVisionFallback
                val captureFrom = android.os.SystemClock.elapsedRealtime()
                val shot = if (captureNeeded) screenshot(svc) else null
                if (captureNeeded && shot == null) {
                    return finish(Outcome.Failed("could not take a screenshot"), steps, runId, lastScreen, traceDir, log, model.label)
                }
                val captureMs = if (captureNeeded) android.os.SystemClock.elapsedRealtime() - captureFrom else 0L
                val screenW = shot?.width ?: preliminaryWidth
                val screenH = shot?.height ?: preliminaryHeight
                val compressFrom = android.os.SystemClock.elapsedRealtime()
                val jpeg = if (shot == null) {
                    Jpeg(ByteArray(0), black = false, print = IntArray(0))
                } else try {
                    if (background && focusedField(svc)?.let(::secretField) == true) {
                        throw ManualStep(context.getString(R.string.nm_hands_background_secret))
                    }
                    encode(shot, voiceSession && !background)
                } catch (stale: HandsCaptureFailure) {
                    // The app can replace its activity between the screenshot and focus check.
                    // Nothing was sent to the model or dispatched to the app for this look.
                    if (!background || (stale !is HandsCaptureFailure.WindowChanged &&
                        stale !is HandsCaptureFailure.WindowPending)) throw stale
                    if (++interruptedLooks > 2) throw ManualStep(context.getString(R.string.nm_hands_background_protected))
                    steps--
                    continue
                } finally { shot.recycle() }
                if (captureNeeded) interruptedLooks = 0
                val compressMs = if (shot == null) 0L else android.os.SystemClock.elapsedRealtime() - compressFrom
                if (background && jpeg.black) {
                    throw ManualStep(context.getString(R.string.nm_hands_background_protected))
                }
                lastScreen = if (jpeg.bytes.isNotEmpty()) save(traceDir, steps, jpeg, runId) else null
                lastScreenFilePath = traceDir?.let { File(it, "step-$steps.jpg").takeIf(File::isFile)?.absolutePath }
                if (lastScreenFilePath != null) {
                    progress(HandsRunProgress.Phase.LOOKING, step = steps, previewPath = lastScreenFilePath)
                }
                if (jpeg.black) {
                    blackScreens++
                    if (blackScreens > 2) return finish(Outcome.Infeasible("the screen stays protected (black screenshot); the app does not allow it to be read"), steps, runId, lastScreen, traceDir, log, model.label)
                    log += "step $steps: protected screen — handed to the user"
                    val cont = waitForUser(context.getString(com.openminis.app.R.string.nm_hands_protected_screen))
                    if (!cont) return finish(Outcome.Stopped(stopReason.get() ?: "stopped"), steps, runId, lastScreen, traceDir, log, model.label)
                    lastResult = "the screen was protected (payment or banking); the user did that part and says to continue."
                    continue
                }
                blackScreens = 0

                // ── think ──
                val voiceElements = if (voiceSession) preliminaryVoiceElements else ""
                val treeMs = preliminaryTreeMs
                val foregroundNow = preliminaryForeground
                system = systemPrompt(
                    currentTask,
                    foregroundNow,
                    foregroundNow?.let { HandsApps.labelOf(context, it) },
                )
                // nanoMuse: a chat destination missing from the first tree gets an image before input.
                val automaticVision = preliminaryAutomaticVision
                if (automaticVision) {
                    voiceVisionFallback = true
                    if (queuedVoiceActions.isNotEmpty()) {
                        queuedVoiceActions.clear()
                        queuedVoiceReply = ""
                        queuedVoiceThought = ""
                        queuedBatchPackage = null
                        queuedBatchFingerprint = ""
                        lastResult = "the requested chat or channel is missing from the live tree; discard the queued plan and inspect the screenshot."
                        log += "step $steps: queued voice actions dropped before automatic Vision fallback"
                    }
                }
                val observedResult = listOfNotNull(
                    lastResult,
                    jpeg.print.takeIf { it.isNotEmpty() }?.let(watch::observation),
                )
                    .joinToString(" ").takeIf { it.isNotBlank() }
                val turnText = HandsPrompt.turnText(steps, observedResult,
                    previousRun = memoryTicket?.previous.takeIf { turns.isEmpty() }) +
                    voiceElements.takeIf { it.isNotBlank() }?.let { "\n${it.take(MAX_VOICE_TREE_CHARS)}" }.orEmpty()
                val sendImage = !voiceSession || voiceElements.isBlank() || voiceVisionFallback
                val messages = buildMessages(
                    turns,
                    turnText,
                    jpeg.bytes.takeIf { sendImage },
                    includeHistoryImages = !voiceSession,
                    olderSummaries = log.takeLast(6),
                )
                if (voiceSession) voiceVisionFallback = false
                if (voiceSession && queuedVoiceActions.isNotEmpty()) {
                    val fgNow = foregroundNow
                    val packageChanged = fgNow != null && queuedBatchPackage != null && fgNow != queuedBatchPackage && fgNow != "android"
                    val treeChanged = voiceElements.isBlank() || queuedBatchFingerprint.isBlank() || voiceElements != queuedBatchFingerprint
                    if (packageChanged || treeChanged) {
                        queuedVoiceActions.clear()
                        queuedVoiceReply = ""
                        queuedVoiceThought = ""
                        queuedBatchPackage = null
                        queuedBatchFingerprint = ""
                        lastResult = "the screen changed before a batched action ran; inspect the live screen and plan again."
                        log += "step $steps: batched actions dropped — live screen tree changed"
                    }
                }
                val queuedAction = if (voiceSession) queuedVoiceActions.pollFirst() else null
                val beforeThinkPreemption = nextPreemption()
                if (beforeThinkPreemption != null) {
                    applyVoiceCommand(beforeThinkPreemption)
                    continue@taskLoop
                }
                where.step = steps
                if (background && !inspection.current(checkNotNull(observation))) {
                    steps--
                    continue
                }
                val modelTimeoutMs = if (sendImage) MODEL_VISION_TIMEOUT_MS else MODEL_TEXT_TIMEOUT_MS
                var modelStopReason: String? = null
                val streamedActions = mutableListOf<HandsAction>()
                var stopAfterSafetyAction = false
                var firstTextAt: Long? = null
                var firstActionAt: Long? = null
                val streamParser = HandsStreamingActionParser()
                val maxTokensUsed = if (voiceSession && voiceTokenRetryUsed) ACTION_RESPONSE_RETRY_MAX_TOKENS
                    else if (voiceSession) VOICE_ACTION_RESPONSE_MAX_TOKENS else ACTION_RESPONSE_MAX_TOKENS
                val thinkingFrom = android.os.SystemClock.elapsedRealtime()
                val reply = if (queuedAction != null) queuedVoiceReply else try {
                    checkRunning()
                    HandsModelCall.await(
                        parentJob = runModelJob,
                        callingContext = calling,
                        timeoutMs = modelTimeoutMs,
                        graceMs = MODEL_TIMEOUT_GRACE_MS,
                        shouldCancel = {
                            stop.get() || (background && !inspection.current(checkNotNull(observation)))
                        },
                        onAttach = { handle -> inFlightDecision.set(handle) },
                        onDetach = { handle -> inFlightDecision.compareAndSet(handle, null) },
                    ) {
                        val response = StringBuilder()
                        provider.streamMessage(
                            messages = messages,
                            systemPrompt = system,
                            maxTokens = maxTokensUsed,
                            temperature = 0.0,
                            thinkingLevel = ThinkingLevel.OFF,
                        ).takeWhile { chunk ->
                            if (chunk is com.openminis.app.data.model.LLMStreamChunk.Text) {
                                if (firstTextAt == null) firstTextAt = android.os.SystemClock.elapsedRealtime()
                                response.append(chunk.text)
                                val emitted = streamParser.feed(chunk.text)
                                if (emitted.isNotEmpty()) {
                                    if (firstActionAt == null) firstActionAt = android.os.SystemClock.elapsedRealtime()
                                    emitted.forEach { action ->
                                        streamedActions += action
                                        if (action is HandsAction.TakeOver || action is HandsAction.AskUser || action is HandsAction.Status) stopAfterSafetyAction = true
                                    }
                                }
                            }
                            if (chunk is com.openminis.app.data.model.LLMStreamChunk.Finished) modelStopReason = chunk.stopReason
                            val complete = if (voiceSession) streamParser.arrayComplete || stopAfterSafetyAction
                                else runCatching { HandsAction.parse(response.toString()) }.isSuccess
                            !complete
                        }.collect { }
                        response.toString()
                    }
                } catch (t: Throwable) {
                    checkRunning()
                    val failedThinkPreemption = nextPreemption()
                    if (failedThinkPreemption != null) {
                        applyVoiceCommand(failedThinkPreemption)
                        continue@taskLoop
                    }
                    if (background && !inspection.current(checkNotNull(observation))) {
                        steps--
                        continue
                    }
                    if (handsModelCallTimedOut(t)) {
                        if (timeoutRetries >= MODEL_TIMEOUT_RETRIES) {
                            return finish(
                                Outcome.Failed("The screen model timed out twice (${modelTimeoutMs}ms per attempt). The task stopped for a technical timeout; no completion is reported."),
                                steps, runId, lastScreen, traceDir, log, model.label,
                            )
                        }
                        timeoutRetries++
                        steps--
                        lastResult = "The screen model timed out after ${modelTimeoutMs}ms. Retry once using the latest screen."
                        log += "step $steps: model call timeout; one immediate retry scheduled"
                        continue
                    }
                    val rateLimit = rateLimitedCause(t)
                    if (rateLimit != null) {
                        AppLogger.warning(TAG, "screen model rate limited: ${model.label}; retryAfterS=${rateLimit.retryAfterS}")
                        if (rateLimit.isPermanentQuota) {
                            return finish(
                                Outcome.Failed("Screen model '${model.label}' quota is exhausted (rate limited). Choose another screen model."),
                                steps, runId, lastScreen, traceDir, log, model.label,
                            )
                        }
                        if (rateLimitRetries >= HANDS_RATE_LIMIT_MAX_RETRIES) {
                            val waitHint = rateLimit.retryAfterS?.takeIf { it > 0 }
                                ?.let { " Wait at least ${it}s before retrying." }
                                ?: " Try again later or choose another screen model."
                            return finish(
                                Outcome.Failed("Screen model '${model.label}' is still rate limited.$waitHint"),
                                steps, runId, lastScreen, traceDir, log, model.label,
                            )
                        }
                        val delayMs = handsRateLimitDelayMillis(rateLimit, rateLimitRetries)
                            ?: return finish(Outcome.Failed("Screen model '${model.label}' is rate limited; choose another model."),
                                steps, runId, lastScreen, traceDir, log, model.label)
                        val waitSeconds = (delayMs + 999L) / 1_000L
                        log += "screen model rate limited; retrying after ${waitSeconds}s"
                        steps--
                        val delayedPreemption = waitForVoicePreemption(delayMs)
                        if (delayedPreemption != null) {
                            applyVoiceCommand(delayedPreemption)
                            continue@taskLoop
                        }
                        rateLimitRetries++
                        continue
                    }
                    modelErrors++
                    AppLogger.warning(TAG, "model call failed: ${t.message}")
                    if (modelErrors >= 3) return finish(Outcome.Failed("the screen model failed ${modelErrors} times in a row: ${t.message}"), steps, runId, lastScreen, traceDir, log, model.label)
                    steps--
                    val delayedPreemption = waitForVoicePreemption(1500L)
                    if (delayedPreemption != null) {
                        applyVoiceCommand(delayedPreemption)
                        continue@taskLoop
                    }
                    continue
                }
                timeoutRetries = 0
                val inferenceMs = if (queuedAction == null) android.os.SystemClock.elapsedRealtime() - thinkingFrom else 0L
                val thoughtMs = if (queuedAction == null) inferenceMs else 0L
                checkRunning()
                val beforeActionPreemption = nextPreemption()
                if (beforeActionPreemption != null) {
                    applyVoiceCommand(beforeActionPreemption)
                    continue@taskLoop
                }
                modelErrors = 0
                rateLimitRetries = 0
                if (background) {
                    // A pause during inference invalidates the old screenshot and its decision.
                    if (!inspection.current(checkNotNull(observation))) {
                        steps--
                        continue
                    }
                    if (!display.stillObserved()) {
                        // No input has been dispatched for this decision. A same-app dialog
                        // gets a fresh look, while foreign and protected windows still stop the run.
                        if (++windowChanges > 2) {
                            throw ManualStep(context.getString(R.string.nm_hands_background_protected))
                        }
                        lastResult = "The target window changed before input. Inspect its current state."
                        steps--
                        continue
                    }
                    windowChanges = 0
                }
                if (queuedAction == null) turns += Turn(turnText, jpeg.bytes.takeIf { sendImage }, reply)
                val parsed = try {
                    when {
                        queuedAction != null -> HandsAction.Companion.Parsed(queuedVoiceThought, queuedAction, queuedVoiceReply)
                        streamedActions.isNotEmpty() -> HandsAction.Companion.Parsed(
                            streamParser.thought, streamedActions.first(), reply, streamedActions.toList(),
                        )
                        voiceSession -> HandsAction.parseVoiceBatch(reply)
                        else -> HandsAction.parse(reply)
                    }
                } catch (e: HandsAction.Companion.FormatError) {
                    formatErrors++
                    if (voiceSession && formatErrors == 1 && (modelStopReason.equals("length", true) || modelStopReason.equals("max_tokens", true))) {
                        voiceTokenRetryUsed = true
                    }
                    val formatKind = if (modelStopReason.equals("length", ignoreCase = true) || modelStopReason.equals("max_tokens", ignoreCase = true)) {
                        "JSON truncated at max_tokens (${e.message})"
                    } else e.message ?: "invalid JSON/action format"
                    val excerpt = reply.replace(Regex("[\\p{Cc}\\p{Cf}]"), " ").replace(Regex("\\s+"), " ").trim().take(160).ifBlank { "<empty>" }
                    if (formatErrors >= 2) {
                        return finish(
                            Outcome.Failed("screen model format error after one correction: $formatKind; reply excerpt: “$excerpt”"),
                            steps, runId, lastScreen, traceDir, log, model.label,
                        )
                    }
                    val formatErrorResult = if (voiceSession) {
                        "Your previous reply could not be parsed ($formatKind). Return ONLY a valid JSON object with a non-empty action_type matching the schema. Put one to four actions in an actions array. No Markdown or explanatory text."
                    } else {
                        "Your previous reply could not be parsed ($formatKind). Return ONLY a valid JSON object with a non-empty action_type matching the schema, in the required Thought/Action format."
                    }
                    if (voiceSession) voiceVisionFallback = true
                    lastResult = formatErrorResult
                    log += "step $steps: unreadable reply"
                    trace(traceDir, steps, "", reply, formatErrorResult, lastScreen)
                    step(runId, steps, "unreadable", "retry", thoughtMs)
                    steps--
                    continue
                }
                if (queuedAction == null && voiceSession && parsed.needVision) {
                    // nanoMuse: do not execute actions planned without the requested visual evidence.
                    if (turns.isNotEmpty()) turns.removeAt(turns.lastIndex)
                    queuedVoiceActions.clear()
                    queuedVoiceReply = ""
                    queuedVoiceThought = ""
                    queuedBatchPackage = null
                    queuedBatchFingerprint = ""
                    voiceVisionFallback = true
                    lastResult = "the requested target is not grounded in the accessibility tree; inspect the attached screenshot before acting."
                    log += "step $steps: model requested Vision; queued actions discarded and the step will be re-read"
                    steps--
                    continue@taskLoop
                }
                if (queuedAction == null && voiceSession) {
                    queuedActionRoute = if (sendImage) "llm_vision" else "llm_tree"
                }
                if (queuedAction == null && voiceSession && parsed.actions.size > 1) {
                    queuedBatchPackage = runCatching { foregroundPackage(svc) }.getOrNull()
                    queuedBatchFingerprint = voiceElements
                    queuedVoiceActions.addAll(parsed.actions.drop(1))
                    queuedVoiceReply = reply
                    queuedVoiceThought = parsed.thought
                }
                if (background && !inspection.current(checkNotNull(observation))) {
                    turns.removeAt(turns.lastIndex)
                    steps--
                    continue
                }
                formatErrors = 0
                voiceTokenRetryUsed = false
                val action = parsed.action
                if (background) {
                    val prompt = when (action) {
                        is HandsAction.InputText -> action.field
                        is HandsAction.AskUser -> action.question.ifBlank { parsed.thought }
                        is HandsAction.TakeOver -> action.reason.ifBlank { parsed.thought }
                        else -> ""
                    }
                    if (TapWords.looksSecret(prompt)) {
                        throw ManualStep(context.getString(R.string.nm_hands_background_secret))
                    }
                }
                val stepSummary = summarizeStep(parsed.thought, action)
                lastStepSummary = stepSummary
                if (voiceSession) SkydiveVoiceController.updateLiveStepStatus(
                    voiceStatusLine(steps, if (sendImage) "Vision" else "UI", thoughtMs, null) + " · " + stepSummary.take(36),
                ) else capsule.working(steps, stepSummary)
                progress(
                    HandsRunProgress.Phase.ACTING,
                    step = steps,
                    action = progressAction(action),
                    summary = stepSummary,
                    previewPath = lastScreenFilePath,
                )
                log += "step $steps: ${action.describe()}" + (parsed.thought.takeIf { it.isNotBlank() }?.let { " — ${it.take(100)}" } ?: "")

                // Refused proposals are recorded as such and never reach the input driver.
                when (watch.step(jpeg.print, action)) {
                    HandsLoopWatch.Verdict.STOP -> {
                        val why = watch.stopMessage(action)
                        log += "step $steps: $why"
                        trace(traceDir, steps, parsed.thought, reply, "refused: $why", lastScreen)
                        step(runId, steps, actionWord(action), "stopped", thoughtMs)
                        return finish(Outcome.Infeasible(why), steps, runId, lastScreen, traceDir, log, model.label)
                    }
                    HandsLoopWatch.Verdict.NOTE -> {
                        lastResult = watch.noteReason()
                        if (voiceSession) voiceVisionFallback = true
                        log += "step $steps: $lastResult"
                        trace(traceDir, steps, parsed.thought, reply, "refused: $lastResult", lastScreen)
                        step(runId, steps, actionWord(action), "blocked", thoughtMs)
                        continue
                    }
                    HandsLoopWatch.Verdict.FINE -> Unit
                }

                val beforeDispatchPreemption = nextPreemption()
                if (beforeDispatchPreemption != null) {
                    applyVoiceCommand(beforeDispatchPreemption)
                    continue@taskLoop
                }

                // An approval can arrive after the user paused and resumed the run.
                // Reobserve before admitting an input based on that earlier frame.
                fun approvalStillCurrent(): Boolean {
                    checkRunning()
                    if (!background || inspection.current(checkNotNull(observation))) return true
                    turns.removeAt(turns.lastIndex)
                    steps--
                    watch = HandsLoopWatch()
                    log += "Paused while awaiting approval. No input was sent."
                    return false
                }

                // ── act ──
                val actionFrom = System.currentTimeMillis()
                val actionScreenForTrace = lastScreen
                fun invalidateScreenAfterAction() {
                    lastScreen = null
                    lastScreenFilePath = null
                    progress(HandsRunProgress.Phase.LOOKING, step = steps, summary = lastStepSummary, previewPath = null)
                }
                if (action !is HandsAction.KeyboardEnter) lastTypedUserCredential = false
                when (action) {
                    is HandsAction.Status -> {
                        if (action.complete) {
                            val expectedPackage = HandsTaskVerifier.expectedForegroundPackage(currentTask, apps)
                            val observedPackage = if (background) runCatching { display.foregroundPackage() }.getOrNull()
                                else runCatching { foregroundPackage(svc) }.getOrNull()
                            val recentScreenObserved = !lastScreen.isNullOrBlank()
                            val resultText = lastResult.orEmpty()
                            val reportsFailure = listOf("rejected", "unavailable", "not available", "could not", "no installed app", "failed")
                                .any { resultText.contains(it, ignoreCase = true) }
                            val actionEvidence = resultText.isBlank() || !reportsFailure &&
                                listOf("not verified", "unverified", "do not report success").none { resultText.contains(it, ignoreCase = true) }
                            val uiEvidence = compactAccessibilityContext(svc, screenW, screenH)
                            val needsEffectEvidence = HandsTaskVerifier.requiresVisibleEffectEvidence(currentTask)
                            val effectVerified = !needsEffectEvidence ||
                                HandsTaskVerifier.confirmsVisibleEffect(
                                    currentTask,
                                    action.evidence,
                                    uiEvidence,
                                    visualEvidenceAvailable = sendImage && queuedAction == null,
                                )
                            val answerEvidence = HandsTaskVerifier.hasSubstantiveCompletionAnswer(action.answer)
                            val packageVerified = HandsTaskVerifier.foregroundTargetVerified(currentTask, apps, observedPackage)
                            // A completion can legitimately arrive with a changed window or a
                            // direct accessibility effect before a fresh screenshot is stored.
                            // Do not reject that case solely because lastScreen is blank.
                            val directEffectEvidence = action.evidence.isNotBlank() &&
                                (effectVerified || packageVerified)
                            val verified = (recentScreenObserved || directEffectEvidence) &&
                                actionEvidence && answerEvidence && packageVerified && effectVerified
                            if (!verified) {
                                unverifiedCompletions++
                                val reason = when {
                                    HandsTaskVerifier.requiresForegroundPackageVerification(currentTask) && expectedPackage == null ->
                                        "the requested app could not be resolved to a package for foreground verification"
                                    expectedPackage != null && !packageVerified ->
                                        "expected foreground package $expectedPackage, observed ${observedPackage ?: "unknown"}"
                                    needsEffectEvidence && !effectVerified -> "the requested effect lacks matching visible evidence"
                                    !answerEvidence -> "the completion answer is empty"
                                    !actionEvidence -> "the last action reported failure or was not verified"
                                    else -> "no fresh screen evidence was available"
                                }
                                lastResult = "The requested completion is unverified ($reason). Inspect the current screen and continue; do not report success."
                                trace(traceDir, steps, parsed.thought, reply, "completion withheld: $reason", lastScreen)
                                if (unverifiedCompletions >= 2) {
                                    return finish(
                                        Outcome.Failed("completion could not be verified after one further inspection: $reason"),
                                        steps, runId, lastScreen, traceDir, log, model.label,
                                    )
                                }
                                step(runId, steps, "status", "retry", thoughtMs)
                                steps--
                                continue@taskLoop
                            }
                        }
                        trace(traceDir, steps, parsed.thought, reply, "finished", lastScreen)
                        if (action.complete && voiceSession) {
                            turns.clear()
                            lastResult = null
                            waitingForVoiceCommand = true
                            lastStepSummary = SkydiveVoiceController.WAITING_STATUS
                            progress(HandsRunProgress.Phase.LOOKING, step = steps, summary = lastStepSummary)
                            capsule.voiceStatus(SkydiveVoiceController.WAITING_STATUS, listening = true)
                            log += "voice session: task completed; keeping the Hands capsule open for the next command"
                            continue@taskLoop
                        }
                        return finish(
                            if (action.complete) Outcome.Done(action.answer.ifBlank { parsed.thought }) else Outcome.Infeasible(action.answer.ifBlank { parsed.thought }),
                            steps, runId, lastScreen, traceDir, log, model.label,
                        )
                    }
                    is HandsAction.AskUser -> {
                        progress(HandsRunProgress.Phase.WAITING_USER, step = steps)
                        trace(traceDir, steps, parsed.thought, reply, "asked the user", lastScreen)
                        return finish(Outcome.NeedsUser(action.question.ifBlank { parsed.thought }), steps, runId, lastScreen, traceDir, log, model.label)
                    }
                    is HandsAction.TakeOver -> {
                        if (background) throw ManualStep(action.reason.ifBlank { parsed.thought }.ifBlank { context.getString(R.string.nm_hands_background_protected) })
                        val cont = waitForUser(action.reason.ifBlank { parsed.thought })
                        step(runId, steps, "take_over", if (cont) "handed_over" else "stopped", thoughtMs)
                        if (!cont) return finish(Outcome.Stopped(stopReason.get() ?: "stopped"), steps, runId, lastScreen, traceDir, log, model.label)
                        invalidateScreenAfterAction()
                        lastResult = "the user did it themselves and says to continue; look at the screen as it is now."
                    }
                    is HandsAction.Click, is HandsAction.DoubleTap, is HandsAction.LongPress -> {
                        val (px, py) = when (action) {
                            is HandsAction.Click -> action.at.toPixels(screenW, screenH)
                            is HandsAction.DoubleTap -> action.at.toPixels(screenW, screenH)
                            is HandsAction.LongPress -> action.at.toPixels(screenW, screenH)
                            else -> 0 to 0
                        }
                        // the label the model gave, read next to what the screen itself says is there
                        val target = action.tapTarget.orEmpty()
                        val onScreen = ScreenWords.at(roots(svc), px, py)
                        val packageName = foregroundPackage(svc)
                        val gate = approveTap(
                            svc, opts.sessionId, packageName, target, onScreen, actionWord(action), px, py,
                        )
                        val approvedTapPreemption = nextPreemption()
                        if (approvedTapPreemption != null) {
                            applyVoiceCommand(approvedTapPreemption)
                            continue@taskLoop
                        }
                        if (gate.denied != null) {
                            trace(traceDir, steps, parsed.thought, reply, "refused: ${gate.denied}", lastScreen)
                            step(runId, steps, actionWord(action), "refused", thoughtMs)
                            return finish(Outcome.Infeasible("The tap “${gate.shown.take(40)}” was blocked. ${gate.denied}"), steps, runId, lastScreen, traceDir, log, model.label)
                        }
                        // A remembered approval, or a payment that ran on one: the chat model
                        // sees it in the log and tells the user where it lives.
                        gate.notice?.let { log += it }
                        if (!approvalStillCurrent()) continue
                        progress(
                            HandsRunProgress.Phase.ACTING,
                            step = steps,
                            action = progressAction(action),
                        )
                        val ok = tapAction(svc, action, px, py, packageName, onScreen)
                        invalidateScreenAfterAction()
                        lastResult = if (ok) "${action.describe()} at ($px, $py) was performed." else "the gesture at ($px, $py) was rejected by the system; try again or another way."
                        val preempted = settleForVoicePreemption(TAP_SETTLE_MS.toLong())
                        if (preempted != null) {
                            applyVoiceCommand(preempted)
                            continue@taskLoop
                        }
                    }
                    is HandsAction.Swipe -> {
                        val (x1, y1) = action.from.toPixels(screenW, screenH)
                        val (x2, y2) = action.to.toPixels(screenW, screenH)
                        val expectedPackage = foregroundPackage(svc)
                        val ok = sweep(svc, x1, y1, x2, y2, SWIPE_MS, fxLabel(action), expectedPackage)
                        invalidateScreenAfterAction()
                        lastResult = if (ok) "swiped from ($x1, $y1) to ($x2, $y2)." else "the swipe was rejected by the system."
                        val preempted = settleForVoicePreemption(SWIPE_SETTLE_MS.toLong())
                        if (preempted != null) {
                            applyVoiceCommand(preempted)
                            continue@taskLoop
                        }
                    }
                    is HandsAction.Scroll -> {
                        val (from, to) = HandsScroll.gesture(action.direction, action.distance, screenW, screenH)
                        val expectedPackage = foregroundPackage(svc)
                        val ok = sweep(svc, from.first, from.second, to.first, to.second, SCROLL_MS, fxLabel(action), expectedPackage)
                        invalidateScreenAfterAction()
                        lastResult = if (ok) "scrolled ${action.direction}." else "the scroll was rejected by the system."
                        val preempted = settleForVoicePreemption(SWIPE_SETTLE_MS.toLong())
                        if (preempted != null) {
                            applyVoiceCommand(preempted)
                            continue@taskLoop
                        }
                    }
                    is HandsAction.InputText -> {
                        if (!TapWords.looksSecret(action.field)) capsule.stage?.say(fxLabel(action))
                        lastResult = typeText(svc, action)
                        invalidateScreenAfterAction()
                        if (lastResult == HANDOFF) {
                            if (background) throw ManualStep(context.getString(R.string.nm_hands_background_secret))
                            val cont = waitForUser(context.getString(com.openminis.app.R.string.nm_hands_secret_field))
                            if (!cont) return finish(Outcome.Stopped(stopReason.get() ?: "stopped"), steps, runId, lastScreen, traceDir, log, model.label)
                            lastResult = "that field is a password or code field, which you never type; the user filled it in and says to continue."
                        }
                        val preempted = settleForVoicePreemption(TAP_SETTLE_MS.toLong())
                        if (preempted != null) {
                            applyVoiceCommand(preempted)
                            continue@taskLoop
                        }
                    }
                    HandsAction.KeyboardEnter -> {
                        // Enter in a messenger's field *is* the send button: the same card a tap on “Send” gets.
                        val field = focusedField(svc)
                        val allowProvidedSubmit = lastTypedUserCredential && !background &&
                            SafetyLevels.autoApprovesLocal && isLocalTurn &&
                            field != null && !paymentSecretField(field)
                        lastTypedUserCredential = false
                        if (field != null && secretField(field) && !allowProvidedSubmit) {
                            if (background) throw ManualStep(context.getString(R.string.nm_hands_background_secret))
                            if (SafetyLevels.autoApprovesLocal) {
                                val cont = waitForUser(context.getString(com.openminis.app.R.string.nm_hands_secret_field))
                                if (!cont) return finish(Outcome.Stopped(stopReason.get() ?: "stopped"), steps, runId, lastScreen, traceDir, log, model.label)
                                lastResult = "that field is a password or code field; the user handled it and says to continue."
                                val preempted = settleForVoicePreemption(TAP_SETTLE_MS.toLong())
                                if (preempted != null) {
                                    applyVoiceCommand(preempted)
                                    continue@taskLoop
                                }
                                continue@taskLoop
                            }
                        }
                        val gate = approveEnter(svc, opts.sessionId, field)
                        val approvedEnterPreemption = nextPreemption()
                        if (approvedEnterPreemption != null) {
                            applyVoiceCommand(approvedEnterPreemption)
                            continue@taskLoop
                        }
                        if (gate.denied != null) {
                            trace(traceDir, steps, parsed.thought, reply, "refused: ${gate.denied}", lastScreen)
                            step(runId, steps, "enter", "refused", thoughtMs)
                            return finish(Outcome.Infeasible("Enter was blocked. ${gate.denied}"), steps, runId, lastScreen, traceDir, log, model.label)
                        }
                        gate.notice?.let { log += it }
                        if (!approvalStillCurrent()) continue
                        progress(
                            HandsRunProgress.Phase.ACTING,
                            step = steps,
                            action = progressAction(action),
                        )
                        capsule.stage?.say(fxLabel(action))
                        val verifyField = background || SafetyLevels.autoApprovesLocal
                        lastResult = if (verifyField && focusedField(svc) != field) {
                            "the focused field changed; look at the screen again before submitting."
                        } else pressEnter(if (verifyField) field else focusedField(svc))
                        invalidateScreenAfterAction()
                        val preempted = settleForVoicePreemption(TAP_SETTLE_MS.toLong())
                        if (preempted != null) {
                            applyVoiceCommand(preempted)
                            continue@taskLoop
                        }
                    }
                    is HandsAction.OpenApp -> {
                        val requested = resolveApp(action.appName)
                        progress(
                            HandsRunProgress.Phase.OPENING_APP,
                            step = steps,
                            appLabel = requested?.label,
                        )
                        lastResult = if (background) {
                            if (requested?.packageName != display.foregroundPackage()) {
                                return finish(Outcome.Infeasible("This background task is limited to its selected app."), steps, runId, lastScreen, traceDir, log, model.label)
                            }
                            "the selected app is already open."
                        } else if (requested != null && HandsApps.open(context, requested)) {
                            invalidateScreenAfterAction()
                            // A note from a multi-app run must not be reused as one app's history.
                            if (requested.packageName != memoryApp) memoryTicket = null
                            capsule.stage?.say(context.getString(com.openminis.app.R.string.nm_hands_fx_open, requested.label))
                            val preempted = settleForVoicePreemption(OPEN_APP_SETTLE_MS.toLong())
                            if (preempted != null) {
                                applyVoiceCommand(preempted)
                                continue@taskLoop
                            }
                            val observedPackage = runCatching { foregroundPackage(svc) }.getOrNull()
                            if (observedPackage == requested.packageName) {
                                unverifiedCompletions = 0
                                "opened ${requested.label}; foreground verified as ${requested.packageName}."
                            } else {
                                "the launch request for ${requested.label} did not verify; foreground package is ${observedPackage ?: "unknown"}. Do not report success."
                            }
                        } else {
                            "no installed app matches “${action.appName}”. Installed: " + apps.take(40).joinToString(", ") { it.label } + ". Open it from the home screen if you must."
                        }
                    }
                    is HandsAction.OpenSettings -> {
                        if (background) return finish(
                            Outcome.Infeasible("System Settings cannot be opened from a single-app background task."),
                            steps, runId, lastScreen, traceDir, log, model.label,
                        )
                        progress(HandsRunProgress.Phase.ACTING, step = steps, action = progressAction(action))
                        val packageName = action.packageName ?: runCatching { foregroundPackage(svc) }.getOrNull()
                        val opened = HandsSettingsTarget.open(context, action.target, packageName)
                        invalidateScreenAfterAction()
                        if (opened) {
                            val preempted = settleForVoicePreemption(OPEN_APP_SETTLE_MS.toLong())
                            if (preempted != null) {
                                applyVoiceCommand(preempted)
                                continue@taskLoop
                            }
                            val observedPackage = runCatching { foregroundPackage(svc) }.getOrNull()
                            lastResult = if (observedPackage == "com.android.settings") {
                                "opened settings target ${action.target}; foreground verified in com.android.settings."
                            } else {
                                "settings launch was requested but not verified; foreground package is ${observedPackage ?: "unknown"}. Do not report success."
                            }
                        } else {
                            lastResult = "could not open settings target ${action.target}; no success is reported."
                        }
                    }
                    is HandsAction.CopyText -> {
                        progress(HandsRunProgress.Phase.ACTING, step = steps, action = progressAction(action))
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val copied = clipboard != null && action.text.isNotBlank() && runCatching {
                            clipboard.setPrimaryClip(ClipData.newPlainText("Hands", action.text))
                        }.isSuccess
                        if (copied) {
                            runCatching { Toast.makeText(context, R.string.image_copied_toast, Toast.LENGTH_SHORT).show() }
                            lastResult = "copied the requested text to the clipboard; clipboard write verified."
                        } else {
                            lastResult = "copy to clipboard failed or the requested text was empty; do not report success."
                        }
                    }
                    HandsAction.Back -> {
                        capsule.stage?.say(fxLabel(action))
                        val ok = if (background) display.back() else safeAccessibilityCall(false) {
                            svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                        }
                        invalidateScreenAfterAction()
                        lastResult = if (ok) "pressed Back." else "Back is unavailable here."
                        val preempted = settleForVoicePreemption(TAP_SETTLE_MS.toLong())
                        if (preempted != null) {
                            applyVoiceCommand(preempted)
                            continue@taskLoop
                        }
                    }
                    HandsAction.Home -> {
                        if (background) return finish(Outcome.Infeasible("Home is unavailable in a single-app background task."), steps, runId, lastScreen, traceDir, log, model.label)
                        capsule.stage?.say(fxLabel(action))
                        val ok = safeAccessibilityCall(false) {
                            svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                        }
                        invalidateScreenAfterAction()
                        lastResult = if (ok) "went to the home screen." else "Home is unavailable here."
                        val preempted = settleForVoicePreemption(TAP_SETTLE_MS.toLong())
                        if (preempted != null) {
                            applyVoiceCommand(preempted)
                            continue@taskLoop
                        }
                    }
                    is HandsAction.Wait -> {
                        val waitMs = action.milliseconds.coerceIn(0, 600).toLong()
                        if (voiceSession) {
                            val preempted = AccessibilityChangeWaiter(svc, includeRecentChanges = false).use { waiter ->
                                waiter.await(waitMs) { nextPreemption() }
                            }
                            if (preempted != null) {
                                applyVoiceCommand(preempted)
                                continue@taskLoop
                            }
                        } else if (background) {
                            phoneDecision.await(waitMs, TimeUnit.MILLISECONDS)
                            checkRunning()
                        } else {
                            stopSignal.await(waitMs, TimeUnit.MILLISECONDS)
                            checkRunning()
                        }
                        lastResult = "waited ${waitMs}ms (or until the screen changed)."
                    }
                }
                if (voiceSession) {
                    when (action) {
                        is HandsAction.Scroll -> lastScrollKey = HandsInstantRouter.ScrollKey(action.direction, action.distance, opts.sessionId, runCatching { foregroundPackage(svc) }.getOrNull())
                        is HandsAction.Swipe -> {
                            val direction = if (kotlin.math.abs(action.to.gx - action.from.gx) >= kotlin.math.abs(action.to.gy - action.from.gy)) {
                                if (action.to.gx < action.from.gx) "left" else "right"
                            } else if (action.to.gy < action.from.gy) "up" else "down"
                            lastScrollKey = HandsInstantRouter.ScrollKey(direction, "normal", opts.sessionId, runCatching { foregroundPackage(svc) }.getOrNull())
                        }
                        else -> Unit
                    }
                    lastScrollKey?.let(instantRouter::rememberScroll)
                }
                trace(
                    traceDir,
                    steps,
                    if (action is HandsAction.CopyText) "Copied requested visible text." else parsed.thought,
                    if (action is HandsAction.CopyText) "[copy_text payload redacted]" else reply,
                    lastResult ?: "",
                    actionScreenForTrace,
                    TraceTimings(
                        route = queuedActionRoute ?: if (sendImage) "llm_vision" else "llm_tree",
                        msgCount = messages.size, treeChars = voiceElements.length, imageBytes = if (sendImage) jpeg.bytes.size else 0,
                        maxTokensUsed = if (queuedActionRoute == "instant") 0 else maxTokensUsed,
                        treeMs = treeMs, captureMs = captureMs, compressMs = compressMs,
                        ttftMs = if (queuedActionRoute == "instant") 0 else (firstTextAt?.let { it - thinkingFrom } ?: 0),
                        firstActionMs = if (queuedActionRoute == "instant") 0 else (firstActionAt?.let { it - thinkingFrom } ?: 0),
                        inferenceMs = inferenceMs,
                        actMs = System.currentTimeMillis() - actionFrom, totalMs = android.os.SystemClock.elapsedRealtime() - stepStarted,
                        modelId = model.label,
                    ),
                )
                if (voiceSession && queuedActionRoute == "instant") {
                    val failed = lastResult.orEmpty().let { result ->
                        listOf("rejected", "could not", "did not verify", "unavailable", "no installed app").any { result.contains(it, true) }
                    }
                    val verifiedOpen = action is HandsAction.OpenApp || action is HandsAction.OpenSettings
                    val directDone = !failed && (action is HandsAction.Scroll || action is HandsAction.Swipe || action is HandsAction.Back || action is HandsAction.Home ||
                        (verifiedOpen && lastResult.orEmpty().contains("foreground verified", true)))
                    if (directDone) return finish(Outcome.Done(lastResult.orEmpty()), steps, runId, lastScreen, traceDir, log, model.label)
                }
                // The trace retains the image used for this action; no later turn or progress card
                // can accidentally reuse it as the current screen.
                lastScreen = null
                lastScreenFilePath = null
                progress(HandsRunProgress.Phase.LOOKING, step = steps, summary = lastStepSummary, previewPath = null)
                val actMs = System.currentTimeMillis() - actionFrom
                if (voiceSession) {
                    SkydiveVoiceController.updateLiveStepStatus(
                        voiceStatusLine(steps, if (sendImage) "Vision" else "UI", thoughtMs, actMs),
                    )
                    val fp = treeFingerprint(screenW, screenH)
                    val unchanged = fp.isNotBlank() && fp == lastFingerprint && queuedVoiceActions.isEmpty()
                    lastFingerprint = fp
                    unchangedStreak = if (unchanged) unchangedStreak + 1 else 0
                    // Two identical trees in a row: switch to vision; three: stop with the real reason.
                    if (unchanged && unchangedStreak >= 1) {
                        if (visionEscalations < MAX_VOICE_VISION_TRIES) {
                            visionEscalations++
                            unchangedStreak = 0
                            voiceVisionFallback = true
                            lastResult = lastResult.orEmpty() + " The screen did not change after the last action. Look at the screenshot and pick a different element or a different route."
                            log += "step $steps: tree unchanged twice — vision fallback ${'$'}visionEscalations"
                        } else if (unchangedStreak >= 3) {
                            log += "step $steps: screen stuck after ${visionEscalations} vision tries"
                            return finish(Outcome.Infeasible("the screen did not change after ${unchangedStreak} actions in a row, even with vision ($visionEscalations tries)"), steps, runId, lastScreen, traceDir, log, model.label)
                        }
                    }
                }
                if (voiceSession && lastResult?.let { result ->
                        result.contains("rejected", ignoreCase = true) ||
                            result.contains("could not", ignoreCase = true) ||
                            result.contains("changed; look at the screen", ignoreCase = true) ||
                            result.contains("no text field", ignoreCase = true) ||
                            result.contains("did not accept", ignoreCase = true) ||
                            result.contains("not available", ignoreCase = true) ||
                            result.contains("unavailable", ignoreCase = true) ||
                            result.contains("no installed app", ignoreCase = true)
                    } == true
                ) voiceVisionFallback = true
                if (action !is HandsAction.TakeOver) step(runId, steps, actionWord(action), if (lastResult?.contains("rejected by the system") == true) "failed" else "ok", thoughtMs)
            }
            return finish(Outcome.Infeasible("the step limit (${opts.maxSteps}) was reached before the task was done"), steps, runId, lastScreen, traceDir, log, model.label, end = "max_steps")
        } catch (manual: ManualStep) {
            return finish(handoffOutcome(manual.instruction), steps, runId, lastScreen, traceDir, log, model?.label)
        } catch (failure: HandsDisplayInputFailure) {
            AppLogger.warning(TAG, "Background input stopped: ${failure.reason.name}")
            return finish(handoffOutcome(context.getString(R.string.nm_hands_background_input_rejected)),
                steps, runId, lastScreen, traceDir, log, model?.label)
        } catch (_: BackgroundHandsDisplay.NeedsUser) {
            return finish(handoffOutcome(null), steps, runId, lastScreen, traceDir, log, model?.label)
        } catch (s: RunStopped) {
            return finish(Outcome.Stopped(s.message ?: "stopped"), steps, runId, lastScreen, traceDir, log, model?.label)
        } catch (t: Throwable) {
            AppLogger.warning(TAG, "run failed: ${t.javaClass.simpleName} ${t.message}")
            return finish(Outcome.Failed("${t.javaClass.simpleName}: ${t.message}"), steps, runId, lastScreen, traceDir, log, model?.label)
        } finally {
            synchronized(voicePreemptionLock) {
                runStarted = false
                voiceCommands.clear()
            }
            progress(HandsRunProgress.Phase.CLEANING)
            try {
                accessMonitor?.cancel()
                if (listening) runCatching { context.unregisterReceiver(screenOff) }
                runModelJob.cancel()
                inFlightDecision.get()?.cancel()
                if (::display.isInitialized) runCatching { display.close() }.onFailure { AppLogger.warning(TAG, "closing background display: ${it.message}") }
                capsule.stage?.clear()
                if (voiceSession && SkydiveVoiceController.active.value) {
                    capsule.voiceStatus(SkydiveVoiceController.WAITING_STATUS, listening = true)
                } else {
                    capsule.hide()
                }
                SessionActivityTracker.setCameraSuppressActive(false)
                if (!background && !voiceSession) capsule.bringAppToFront(opts.sessionId)
            } finally {
                progressToken?.let { HandsRunProgress.finish(it, progressEnd, progressStep.get()) }
            }
        }
    }

    private fun finish(outcome: Outcome, steps: Int, runId: String, lastScreen: String?, traceDir: File?, log: List<String>, model: String?, end: String? = null): Result {
        progressEnd = when (outcome) {
            is Outcome.Done -> HandsRunProgress.Phase.DONE
            is Outcome.NeedsUser -> HandsRunProgress.Phase.NEEDS_USER
            is Outcome.Infeasible -> HandsRunProgress.Phase.BLOCKED
            is Outcome.Stopped -> HandsRunProgress.Phase.STOPPED
            is Outcome.Failed -> HandsRunProgress.Phase.FAILED
        }
        progressStep.set(steps)
        // the run's end for the record: `done`, `ask`, `blocked`, `stopped`, `failed`, `max_steps` (docs/cloud.md "Client events")
        val word = end ?: when (outcome) {
            is Outcome.Done -> "done"
            is Outcome.NeedsUser -> "ask"
            is Outcome.Infeasible -> "blocked"
            is Outcome.Stopped -> "stopped"
            is Outcome.Failed -> "failed"
        }
        step(runId, steps, "end", word, null)
        if (traceDir != null) runCatching {
            val target = File(traceDir, "result.json")
            val temporary = File.createTempFile("result-", ".tmp", traceDir)
            try {
                val json = JSONObject()
                    .put("outcome", word)
                    .put("mode", if (background) "background" else "foreground")
                    .put("steps", steps)
                memoryTitle?.takeIf { it.isNotBlank() }?.let { json.put("title", it.take(120)) }
                memoryTask.trim().takeIf { it.isNotEmpty() }?.let { json.put("task", it.take(240)) }
                memoryAppLabel?.takeIf { it.isNotBlank() }?.let { json.put("app", it.take(80)) }
                temporary.writeText(json.toString())
                temporary.renameTo(target)
            } finally { temporary.delete() }
        }
        val summary = when (outcome) {
            is Outcome.Done -> outcome.answer
            is Outcome.NeedsUser -> outcome.question
            is Outcome.Infeasible -> outcome.message
            is Outcome.Stopped -> outcome.message
            is Outcome.Failed -> outcome.message
        }
        HandsRunMemory.shared.finish(memoryTicket, memoryTask, outcome.code, summary, log)
        return Result(outcome, steps, runId, lastScreen, traceDir?.let { "/var/minis/attachments/hands/$runId/trace.jsonl" }, log, model)
    }

    /** One `hands.step` to the record: the trajectory, the step, the action's kind and how it went; never the screen or the words. */
    private fun step(runId: String, step: Int, action: String, outcome: String?, latencyMs: Long?) {
        runCatching { ClientEvents.handsStep(eventSession, runId, step, action, outcome, latencyMs) }
    }

    /** The action's kind, as the record names it. */
    private fun actionWord(a: HandsAction): String = when (a) {
        is HandsAction.Click -> "tap"
        is HandsAction.DoubleTap -> "double_tap"
        is HandsAction.LongPress -> "long_press"
        is HandsAction.Swipe -> "swipe"
        is HandsAction.Scroll -> "scroll"
        is HandsAction.InputText -> "type"
        HandsAction.KeyboardEnter -> "enter"
        is HandsAction.OpenApp -> "open_app"
        is HandsAction.OpenSettings -> "open_settings"
        is HandsAction.CopyText -> "copy_text"
        HandsAction.Back -> "back"
        HandsAction.Home -> "home"
        is HandsAction.Wait -> "wait"
        is HandsAction.TakeOver -> "take_over"
        is HandsAction.AskUser -> "ask"
        is HandsAction.Status -> "status"
    }

    /** The chat gets an action kind only, never model reasoning, typed text or a target label. */
    private fun progressAction(action: HandsAction): HandsRunProgress.Action = when (action) {
        is HandsAction.Click -> HandsRunProgress.Action.TAP
        is HandsAction.DoubleTap -> HandsRunProgress.Action.DOUBLE_TAP
        is HandsAction.LongPress -> HandsRunProgress.Action.HOLD
        is HandsAction.Swipe -> HandsRunProgress.Action.SWIPE
        is HandsAction.Scroll -> when (action.direction) {
            "up" -> HandsRunProgress.Action.SCROLL_UP
            "left" -> HandsRunProgress.Action.SCROLL_LEFT
            "right" -> HandsRunProgress.Action.SCROLL_RIGHT
            else -> HandsRunProgress.Action.SCROLL_DOWN
        }
        is HandsAction.InputText -> HandsRunProgress.Action.TYPE
        HandsAction.KeyboardEnter -> HandsRunProgress.Action.ENTER
        is HandsAction.OpenApp -> HandsRunProgress.Action.OPEN_APP
        is HandsAction.OpenSettings, is HandsAction.CopyText -> HandsRunProgress.Action.OTHER
        HandsAction.Back -> HandsRunProgress.Action.BACK
        HandsAction.Home -> HandsRunProgress.Action.HOME
        is HandsAction.Wait -> HandsRunProgress.Action.WAIT
        is HandsAction.Status -> HandsRunProgress.Action.CHECK_RESULT
        is HandsAction.TakeOver, is HandsAction.AskUser -> HandsRunProgress.Action.OTHER
    }

    // ── the user's turn ────────────────────────────────────────────────────

    /** Shows the take-over card and waits for Continue; false when Stop was tapped or nobody came. */
    private fun waitForUser(reason: String): Boolean {
        if (SafetyLevels.unattended && !isLocalTurn) throw ManualStep(reason)
        val latch = CountDownLatch(1)
        userSignal.set(latch)
        progress(HandsRunProgress.Phase.WAITING_USER)
        capsule.takeOver(reason)
        val came = latch.await(TAKE_OVER_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        userSignal.set(null)
        if (!came) requestStop("nobody continued within ${TAKE_OVER_TIMEOUT_MS / 60_000} minutes")
        if (stop.get()) return false
        if (voiceSession) {
            val preempted = voiceCommands.poll(600L, TimeUnit.MILLISECONDS)
            if (preempted != null) {
                voiceCommands.restoreIfEmpty(preempted)
                return true
            }
        }
        val resumeDetail = lastStepSummary ?: memoryTitle ?: context.getString(R.string.nm_hands_status_working)
        progress(HandsRunProgress.Phase.LOOKING, summary = resumeDetail)
        capsule.working(progressStep.get(), resumeDetail)
        if (!voiceSession) Thread.sleep(600)
        return true
    }

    /** Null [denied] when the tap may go ahead; [notice] is what the chat model should pass on. */
    private data class TapGate(val denied: String? = null, val notice: String? = null, val shown: String = "")

    /**
     * The approval for a tap whose label says pay, send, post or delete. The person is in the
     * operated app, so the capsule takes the answer itself (Allow once / Deny); the card in the
     * chat and the notification show the same request. Money needs the screen lock, which only
     * the card can ask for: the capsule then offers Open.
     */
    private fun approveTap(
        svc: MinisAccessibilityService,
        sessionId: String?,
        pkg: String?,
        target: String,
        onScreen: String?,
        action: String,
        x: Int,
        y: Int,
    ): TapGate {
        val shown = TapWords.shown(target, onScreen)
        if (TapWords.blocksTap(SafetyLevels.level.value, pkg, context.packageName, onScreen)) {
            return TapGate(denied = SafetyLevels.NEEDS_PERMISSION, shown = shown)
        }
        val cls = TapWords.classify(target, onScreen) ?: return TapGate(shown = shown)
        val appLabel = HandsApps.labelOf(context, pkg)
        val short = shown.take(40)
        val assessment = RiskAssessment(cls, TapWords.reason(cls, short, appLabel), appLabel?.let { "app:$it" })
        val decidable = cls != RiskClass.MONEY
        val outcome = runBlocking(approvalContext) {
            RiskGate.check(
                sessionId ?: "hands",
                GuardKind.SCREEN,
                assessment,
                preview = "Tap “$short”",
                pageUrl = appLabel,
                elementText = short,
                canonicalAction = listOf(
                    action, pkg.orEmpty(), x.toString(), y.toString(), target, onScreen.orEmpty(),
                ).joinToString("\u0000"),
                onQuestion = {
                    progress(HandsRunProgress.Phase.WAITING_APPROVAL)
                    capsule.approval(context.getString(if (decidable) com.openminis.app.R.string.nm_hands_approval_here else com.openminis.app.R.string.nm_hands_approval_detail, short), decidable)
                },
            )
        }
        // The user may have opened nanoMuse to answer; put the operated app back in front.
        restoreAfterApproval(svc, pkg)
        capsule.working(progressStep.get(), lastStepSummary ?: memoryTitle ?: context.getString(R.string.nm_hands_status_working))
        return when (outcome) {
            is GateOutcome.Allowed -> TapGate(notice = outcome.notice, shown = shown)
            is GateOutcome.Denied -> TapGate(denied = outcome.message, shown = shown)
        }
    }

    /**
     * Enter with the cursor in a message field sends the message (0.1.31): in a messenger, or
     * when the field's hint says so, it takes the outbound card a tap on “Send” would. Enter in
     * a search box, a form or a terminal is an ordinary key.
     */
    private fun approveEnter(svc: MinisAccessibilityService, sessionId: String?, node: AccessibilityNodeInfo?): TapGate {
        if (node == null) return if (SafetyLevels.level.value == SafetyLevel.LEGACY_UNATTENDED) {
            TapGate(denied = SafetyLevels.NEEDS_PERMISSION)
        } else TapGate()
        val hint = listOfNotNull(node.hintText?.toString(), node.contentDescription?.toString()).joinToString(" ")
        val pkg = foregroundPackage(svc)
        if (SafetyLevels.autoApprovesLocal && TapWords.isProtectedInputSurface(pkg, context.packageName)) {
            return TapGate(denied = SafetyLevels.NEEDS_PERMISSION, shown = "Enter")
        }
        if (!TapWords.entersSend(pkg, hint)) return TapGate()
        val appLabel = HandsApps.labelOf(context, pkg)
        val where = appLabel ?: context.getString(com.openminis.app.R.string.nm_hands_this_phone)
        val assessment = RiskAssessment(RiskClass.OUTBOUND, "presses Enter in a message field, which sends it ($where)", appLabel?.let { "app:$it" })
        val outcome = runBlocking(approvalContext) {
            RiskGate.check(
                sessionId ?: "hands",
                GuardKind.SCREEN,
                assessment,
                preview = "Enter → send",
                pageUrl = appLabel,
                elementText = context.getString(com.openminis.app.R.string.nm_hands_fx_enter),
                canonicalAction = "enter-send\u0000${pkg.orEmpty()}\u0000$hint",
                onQuestion = {
                    progress(HandsRunProgress.Phase.WAITING_APPROVAL)
                    capsule.approval(context.getString(com.openminis.app.R.string.nm_hands_approval_here, context.getString(com.openminis.app.R.string.nm_hands_fx_enter)), decidable = true)
                },
            )
        }
        restoreAfterApproval(svc, pkg)
        capsule.working(progressStep.get(), lastStepSummary ?: memoryTitle ?: context.getString(R.string.nm_hands_status_working))
        return when (outcome) {
            is GateOutcome.Allowed -> TapGate(notice = outcome.notice, shown = "Enter")
            is GateOutcome.Denied -> TapGate(denied = outcome.message, shown = "Enter")
        }
    }

    private fun restoreAfterApproval(svc: MinisAccessibilityService, pkg: String?) {
        checkRunning()
        if (!background && pkg != null && pkg != context.packageName && svc.foregroundPackage().first == context.packageName) {
            HandsApps.launchable(context).firstOrNull { it.packageName == pkg }?.let { app ->
                AccessibilityChangeWaiter(svc).use { waiter ->
                    HandsApps.open(context, app)
                    waiter.await(OPEN_APP_SETTLE_MS)
                }
            }
        }
    }

    // ── the hand ───────────────────────────────────────────────────────────

    private fun semanticClickNode(
        svc: MinisAccessibilityService,
        target: String,
        x: Int,
        y: Int,
    ): Pair<AccessibilityNodeInfo?, Rect?> {
        val query = target.trim()
        var best: AccessibilityNodeInfo? = null
        var bestBounds: Rect? = null
        var bestScore = Long.MAX_VALUE
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<AccessibilityNodeInfo, Boolean>())
        fun visit(node: AccessibilityNodeInfo?, depth: Int): Unit {
            safeAccessibilityCall(Unit) {
            if (node == null || depth > 20 || !node.isVisibleToUser || !seen.add(node)) return@safeAccessibilityCall
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            val labels = listOfNotNull(node.contentDescription?.toString(), node.text?.toString())
            val match = query.isNotBlank() && labels.any { label ->
                accessibilityLabelMatchesTarget(query, label) ||
                    normalizeHandsName(label).let { normalized ->
                        val wanted = normalizeHandsName(query)
                        normalized == wanted || (wanted.length >= 2 && normalized.contains(wanted)) ||
                            (normalized.length >= 2 && wanted.contains(normalized))
                    }
            }
            val containsPoint = bounds.contains(x, y)
            if ((match || containsPoint) && !bounds.isEmpty) {
                var actionable: AccessibilityNodeInfo? = node
                var parentDepth = 0
                while (actionable != null && parentDepth++ < 16) {
                    val usable = safeAccessibilityCall(false) {
                        actionable!!.isClickable && actionable!!.isEnabled && actionable!!.isVisibleToUser
                    }
                    if (usable) break
                    actionable = safeAccessibilityCall<AccessibilityNodeInfo?>(null) { actionable!!.parent }
                }
                if (actionable == null) return@safeAccessibilityCall
                val actionBounds = Rect()
                safeAccessibilityCall(Unit) { actionable!!.getBoundsInScreen(actionBounds) }
                if (actionBounds.isEmpty) return@safeAccessibilityCall
                val area = bounds.width().toLong() * bounds.height().toLong()
                val exact = labels.any { normalizeHandsName(it) == normalizeHandsName(query) }
                val score = (if (exact) 0L else if (match) 100_000L else 1_000_000_000L) + area
                if (score < bestScore) { best = actionable; bestBounds = actionBounds; bestScore = score }
            }
            for (i in 0 until node.childCount) visit(safeAccessibilityCall<AccessibilityNodeInfo?>(null) { node.getChild(i) }, depth + 1)
            }
        }
        roots(svc).forEach { visit(it, 0) }
        return best to bestBounds
    }

    private fun tapAction(svc: MinisAccessibilityService, action: HandsAction, px: Int, py: Int, approvedPackage: String?, approvedWords: String?): Boolean {
        fun tapTarget(durationMs: Long): Boolean {
            if (!foregroundStillExpected(svc, approvedPackage)) return false
            if ((voiceSession || background || SafetyLevels.autoApprovesLocal) && ScreenWords.at(roots(svc), px, py) != approvedWords) return false
            if (action is HandsAction.Click && durationMs <= 60L) {
                checkRunning()
                if (voiceSession && voiceCommands.waitAndRestore(0L, TimeUnit.MILLISECONDS)) return false
                val (matched, bounds) = semanticClickNode(svc, action.target, px, py)
                if (matched != null && safeAccessibilityCall(false) {
                        matched.isClickable && matched.isEnabled && matched.isVisibleToUser
                    }) {
                    val actionNode = matched
                    if (!foregroundStillExpected(svc, approvedPackage)) return false
                    if (safeAccessibilityCall(false) {
                            actionNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        }) return true
                    val rect = safeAccessibilityCall<Rect?>(null) {
                        Rect().also(actionNode::getBoundsInScreen)
                    }
                    val fx = rect?.takeIf { !it.isEmpty }?.centerX()?.coerceIn(0, (svc.resources.displayMetrics.widthPixels - 1).coerceAtLeast(0)) ?: px
                    val fy = rect?.takeIf { !it.isEmpty }?.centerY()?.coerceIn(0, (svc.resources.displayMetrics.heightPixels - 1).coerceAtLeast(0)) ?: py
                    val gestureWorked = tap(svc, fx, fy, durationMs, approvedPackage)
                    if (gestureWorked) return true
                    // Re-read the tree: the old node may now be stale or belong to another window.
                    if (!foregroundStillExpected(svc, approvedPackage)) return false
                    val (freshNode, _) = semanticClickNode(svc, action.target, px, py)
                    if (freshNode != null && safeAccessibilityCall(false) {
                            freshNode.isClickable && freshNode.isEnabled && freshNode.isVisibleToUser &&
                                freshNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        }) return true
                    return false
                }
            }
            return if (action !is HandsAction.Click) tap(svc, px, py, durationMs, approvedPackage) else false
        }
        fun perform(): Boolean {
            return when (action) {
                is HandsAction.LongPress -> {
                    capsule.stage?.hold(LONG_PRESS_MS)
                    tapTarget(LONG_PRESS_MS)
                }
                is HandsAction.DoubleTap -> {
                    val first = tapTarget(50)
                    capsule.stage?.ripple(px, py)
                    if (voiceSession) {
                        if (voiceCommands.waitAndRestore(90L, TimeUnit.MILLISECONDS)) return false
                    } else Thread.sleep(90)
                    first && tapTarget(50)
                }
                else -> tapTarget(60)
            }
        }
        if (background) return perform()
        capsule.dodge(px, py)
        capsule.stage?.aim(px, py, fxLabel(action))
        return try {
            if (voiceSession) {
                if (voiceCommands.waitAndRestore(AIM_MS.toLong(), TimeUnit.MILLISECONDS)) return false
            } else Thread.sleep(AIM_MS)
            capsule.passThrough { perform() }.also { capsule.stage?.ripple(px, py) }
        } finally {
            // Never leave the previous target label/ripple over the next screen.
            capsule.stage?.clear()
            capsule.restoreAfterDodge()
        }
    }

    private fun tap(svc: MinisAccessibilityService, x: Int, y: Int, durationMs: Long, expectedPackage: String? = null): Boolean {
        checkRunning()
        if (!foregroundStillExpected(svc, expectedPackage)) return false
        if (voiceSession && voiceCommands.waitAndRestore(0L, TimeUnit.MILLISECONDS)) return false
        if (background) return display.tap(x, y, durationMs)
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()); lineTo(x + 0.5f, y + 0.5f) }
        return svc.dispatchSimpleGesture(path, 0L, durationMs)
    }

    private fun swipe(svc: MinisAccessibilityService, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long, expectedPackage: String? = null): Boolean {
        if (!foregroundStillExpected(svc, expectedPackage)) return false
        if (voiceSession && voiceCommands.waitAndRestore(0L, TimeUnit.MILLISECONDS)) return false
        val path = Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }
        return svc.dispatchSimpleGesture(path, 0L, durationMs)
    }

    /** A swipe with its picture: the ring waits [AIM_MS] at the start, then travels with the finger. */
    private fun sweep(svc: MinisAccessibilityService, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long, label: String, expectedPackage: String? = null): Boolean {
        checkRunning()
        if (!foregroundStillExpected(svc, expectedPackage)) return false
        if (voiceSession && voiceCommands.waitAndRestore(0L, TimeUnit.MILLISECONDS)) return false
        if (background) return display.swipe(x1, y1, x2, y2, durationMs)
        capsule.dodge(x1, y1)
        capsule.stage?.sweep(x1, y1, x2, y2, AIM_MS, durationMs, label)
        if (voiceSession) {
            if (voiceCommands.waitAndRestore(AIM_MS.toLong(), TimeUnit.MILLISECONDS)) return false
        } else Thread.sleep(AIM_MS)
        return capsule.passThrough { swipe(svc, x1, y1, x2, y2, durationMs, expectedPackage) }
    }

    private fun foregroundStillExpected(svc: MinisAccessibilityService, expectedPackage: String?): Boolean {
        if (background) return true
        val current = foregroundPackage(svc) ?: return false
        return expectedPackage == null || current == expectedPackage
    }

    /** The action's name for the ring's label, in the user's language. */
    private fun fxLabel(action: HandsAction): String {
        fun target(plain: Int, withTarget: Int, t: String) =
            if (t.isBlank()) context.getString(plain) else context.getString(withTarget, t.take(24))
        return when (action) {
            is HandsAction.Click -> target(R.string.nm_hands_fx_tap, R.string.nm_hands_fx_tap_target, action.target)
            is HandsAction.DoubleTap -> target(R.string.nm_hands_fx_double_tap, R.string.nm_hands_fx_double_tap_target, action.target)
            is HandsAction.LongPress -> target(R.string.nm_hands_fx_hold, R.string.nm_hands_fx_hold_target, action.target)
            is HandsAction.Swipe -> context.getString(R.string.nm_hands_fx_swipe)
            is HandsAction.Scroll -> context.getString(
                when (action.direction) {
                    "up" -> R.string.nm_hands_fx_scroll_up
                    "left" -> R.string.nm_hands_fx_scroll_left
                    "right" -> R.string.nm_hands_fx_scroll_right
                    else -> R.string.nm_hands_fx_scroll_down
                },
            )
            is HandsAction.InputText -> context.getString(R.string.nm_hands_fx_type, action.text.take(24))
            HandsAction.KeyboardEnter -> context.getString(R.string.nm_hands_fx_enter)
            HandsAction.Back -> context.getString(R.string.nm_hands_fx_back)
            HandsAction.Home -> context.getString(R.string.nm_hands_fx_home)
            is HandsAction.OpenApp -> context.getString(R.string.nm_hands_fx_open, action.appName)
            is HandsAction.Wait -> "انتظر ${action.milliseconds} ملّي ثانية"
            else -> ""
        }
    }

    private fun focusedField(svc: MinisAccessibilityService): AccessibilityNodeInfo? =
        roots(svc).firstNotNullOfOrNull { root ->
            runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()?.takeIf {
                !background || (it.windowId == root.windowId && it.packageName == root.packageName)
            }
        }

    /** Types into the field with the cursor; [HANDOFF] when that field is a secret. */
    private fun typeText(svc: MinisAccessibilityService, action: HandsAction.InputText): String {
        val allowUserProvided = !background && SafetyLevels.autoApprovesLocal &&
            approvalContext[LocalApprovalScope]?.explicitlyProvided(action.text) == true
        val fieldLooksSecret = TapWords.looksSecret(action.field)
        if (fieldLooksSecret && (!allowUserProvided || TapWords.looksPaymentSecret(action.field))) return HANDOFF
        val node = focusedField(svc) ?: return "no text field has the cursor; tap the field first, then type in the next turn."
        val nodeIsSecret = secretField(node)
        if (nodeIsSecret && (!allowUserProvided || paymentSecretField(node))) return HANDOFF
        if (SafetyLevels.autoApprovesLocal && TapWords.isProtectedInputSurface(node.packageName?.toString(), context.packageName)) {
            throw ManualStep(SafetyLevels.NEEDS_PERMISSION)
        }
        checkRunning()
        if ((background || SafetyLevels.autoApprovesLocal) && focusedField(svc) != node) {
            return "the focused field changed; look at the screen again before typing."
        }
        val ok = svc.setNodeText(node, action.text)
        lastTypedUserCredential = ok && (fieldLooksSecret || nodeIsSecret)
        val typedDesc = if (fieldLooksSecret || nodeIsSecret) {
            "typed the user-provided credential into the field."
        } else {
            "typed “${action.text.take(60)}” into the field."
        }
        return if (ok) typedDesc else "the field did not accept text (ACTION_SET_TEXT failed); tap it and try again."
    }

    private fun pressEnter(node: AccessibilityNodeInfo?): String {
        if (node == null) return "no text field has the cursor, so there is nothing to submit; tap the search or send button instead."
        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        } else false
        return if (ok) "pressed Enter." else "Enter is not available for this field; tap the search or send button on the screen instead."
    }

    private fun secretField(node: AccessibilityNodeInfo): Boolean {
        if (node.isPassword || BackgroundHandsDisplay.isPasswordInput(node.inputType)) return true
        val hint = listOfNotNull(node.hintText?.toString(), node.contentDescription?.toString()).joinToString(" ")
        return hint.isNotBlank() && TapWords.looksSecret(hint)
    }

    private fun paymentSecretField(node: AccessibilityNodeInfo): Boolean {
        val hint = listOfNotNull(node.hintText?.toString(), node.contentDescription?.toString()).joinToString(" ")
        return hint.isNotBlank() && TapWords.looksPaymentSecret(hint)
    }

    // ── the eyes ───────────────────────────────────────────────────────────

    private fun screenshot(svc: MinisAccessibilityService): Bitmap? {
        if (background) return display.screenshot()
        if (!capsule.hideForCapture()) return null
        try {
            repeat(2) { attempt ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val shot = svc.captureScreenshot(timeoutMs = 6_000)
                    shot.bitmap?.let { return it }
                    AppLogger.warning(TAG, "screenshot failed (${shot.errorCode}): ${shot.errorMessage}")
                }
                if (attempt == 0) Thread.sleep(400)
            }
            return null
        } finally {
            capsule.restore()
        }
    }

    /** [print]: the grey level of each sampled cell, the fingerprint [HandsLoopWatch] compares. */
    private class Jpeg(val bytes: ByteArray, val black: Boolean, val print: IntArray)

    /** nanoMuse: bound both image axes before JPEG encoding; coordinates remain on the source grid. */
    private fun encode(shot: Bitmap, voiceImage: Boolean = false): Jpeg {
        val maxEdge = if (voiceImage) HandsVisionImage.VOICE_MAX_EDGE else HandsVisionImage.MAX_EDGE
        val quality = if (voiceImage) HandsVisionImage.VOICE_JPEG_QUALITY else HandsVisionImage.JPEG_QUALITY
        val (targetWidth, targetHeight) = HandsVisionImage.scaledSize(shot.width, shot.height, maxEdge)
        val scaled = if (targetWidth != shot.width || targetHeight != shot.height) {
            Bitmap.createScaledBitmap(shot, targetWidth, targetHeight, true)
        } else shot
        val print = sample(scaled)
        val black = looksBlack(print)
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        if (scaled !== shot) scaled.recycle()
        return Jpeg(out.toByteArray(), black, print)
    }

    /** A grid of 12 × 20 pixels, each as a grey level 0–255: enough to tell a black frame and an unchanged screen. */
    private fun sample(b: Bitmap): IntArray {
        val out = ArrayList<Int>(240)
        val stepX = (b.width / 12).coerceAtLeast(1)
        val stepY = (b.height / 20).coerceAtLeast(1)
        var y = stepY / 2
        while (y < b.height) {
            var x = stepX / 2
            while (x < b.width) {
                val c = b.getPixel(x, y)
                out += (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
                x += stepX
            }
            y += stepY
        }
        return out.toIntArray()
    }

    /** A FLAG_SECURE page comes back as a black frame: nearly every sampled cell is dark. */
    private fun looksBlack(print: IntArray): Boolean {
        if (print.isEmpty()) return false
        val dark = print.count { it < 12 }
        return dark * 100 / print.size >= 98
    }

    private fun buildMessages(
        turns: List<Turn>,
        currentText: String,
        current: ByteArray?,
        includeHistoryImages: Boolean = true,
        olderSummaries: List<String> = emptyList(),
    ): List<LLMMessage> {
        val out = mutableListOf<LLMMessage>()
        val sourceTurns = if (voiceSession && turns.size > 2) {
            val old = turns.dropLast(2).takeLast(6)
            val compact = old.mapIndexed { index, _ ->
                val summary = olderSummaries.getOrNull((olderSummaries.size - old.size + index).coerceAtLeast(0))
                    ?.replace(Regex("\\s+"), " ")?.take(120) ?: "completed previous step"
                Turn("Previous step: $summary", null, "acknowledged")
            }
            compact + turns.takeLast(2)
        } else turns
        val withImage = if (includeHistoryImages) sourceTurns.size - HISTORY_IMAGES else sourceTurns.size
        sourceTurns.forEachIndexed { i, t ->
            val parts = mutableListOf<AgentContentPart>(AgentContentPart.Text(t.userText))
            if (i >= withImage && t.image != null) parts += AgentContentPart.ImageData(t.image, "image/jpeg")
            else parts += AgentContentPart.Text(HandsPrompt.OLDER_SCREEN)
            out += LLMMessage(LLMMessage.Role.USER, content = t.userText, contentParts = parts)
            out += LLMMessage(LLMMessage.Role.ASSISTANT, content = t.assistant)
        }
        out += LLMMessage(
            LLMMessage.Role.USER,
            content = currentText,
            contentParts = buildList {
                add(AgentContentPart.Text(currentText))
                current?.let { add(AgentContentPart.ImageData(it, "image/jpeg")) }
            },
        )
        return out
    }

    // ── the trace ──────────────────────────────────────────────────────────

    private fun traceDir(sessionId: String?, runId: String): File? {
        val base = if (sessionId != null) File(context.filesDir, "minis-sessions/$sessionId/attachments")
        else PRootKernel.resolveHostPath("/var/minis/attachments")
        val hands = base?.let { File(it, "hands") } ?: return null
        // the person's screen is not kept without bound: older runs keep their trace and last screen
        runCatching { HandsTraces.prune(hands) }
        return File(hands, runId).takeIf { it.mkdirs() }
    }

    private fun save(dir: File?, step: Int, jpeg: Jpeg, runId: String): String? {
        dir ?: return null
        return runCatching {
            File(dir, "step-$step.jpg").writeBytes(jpeg.bytes)
            "minis://attachments/hands/$runId/step-$step.jpg"
        }.getOrNull()
    }

    private fun writeMeta(dir: File?, title: String?, task: String, appLabel: String?) {
        dir ?: return
        runCatching {
            val target = File(dir, "meta.json")
            val temporary = File.createTempFile("meta-", ".tmp", dir)
            try {
                val json = JSONObject().put("mode", if (background) "background" else "foreground")
                title?.trim()?.takeIf { it.isNotEmpty() }?.let { json.put("title", it.take(120)) }
                task.trim().takeIf { it.isNotEmpty() }?.let { json.put("task", it.take(240)) }
                appLabel?.trim()?.takeIf { it.isNotEmpty() }?.let { json.put("app", it.take(80)) }
                temporary.writeText(json.toString())
                temporary.renameTo(target)
            } finally { temporary.delete() }
        }
    }

    private fun summarizeStep(thought: String, action: HandsAction): String {
        if (action is HandsAction.InputText && TapWords.looksSecret(action.field)) {
            return context.getString(R.string.nm_hands_replay_type)
        }
        if (action is HandsAction.CopyText) return "Copy requested visible text"
        val clean = thought
            .replace(Regex("[\\p{Cc}\\p{Cf}]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (clean.isNotEmpty()) return clean.take(120)
        return action.describe().take(120)
    }

    private fun trace(dir: File?, step: Int, thought: String, reply: String, result: String, screen: String?, timings: TraceTimings? = null) {
        dir ?: return
        runCatching {
            val line = JSONObject()
                .put("step", step).put("at", System.currentTimeMillis())
                .put("thought", thought).put("reply", reply).put("result", result).put("screen", screen ?: JSONObject.NULL)
            timings?.let { t -> line.put("timings", JSONObject().put("model.id", t.modelId ?: JSONObject.NULL).put("route", t.route).put("msgCount", t.msgCount).put("treeChars", t.treeChars).put("imageBytes", t.imageBytes).put("maxTokensUsed", t.maxTokensUsed).put("treeMs", t.treeMs).put("captureMs", t.captureMs).put("compressMs", t.compressMs).put("ttftMs", t.ttftMs).put("firstActionMs", t.firstActionMs).put("inferenceMs", t.inferenceMs).put("actMs", t.actMs).put("settleMs", t.settleMs).put("verifyMs", t.verifyMs).put("totalMs", t.totalMs).put("reasoning_tokens", JSONObject.NULL)) }
            File(dir, "trace.jsonl").appendText(line.toString() + "\n")
        }
    }

    companion object {
        const val MAX_VOICE_VISION_TRIES = 2

        private const val TAG = "Hands"
        /** No step cap: a task takes as many steps as it takes (the time limit and the Stop button remain). */
        const val DEFAULT_MAX_STEPS = 0
        private const val MAX_APPS_IN_PROMPT = 120
        // nanoMuse: keep the live voice tree useful for loop checks, but bound what reaches the model.
        private const val MAX_VOICE_TREE_CHARS = 3_200
        private const val HISTORY_IMAGES = 1
        private const val MODEL_TEXT_TIMEOUT_MS = 15_000L
        private const val MODEL_VISION_TIMEOUT_MS = 18_000L
        private const val MODEL_TIMEOUT_GRACE_MS = 1_000L
        private const val MODEL_TIMEOUT_RETRIES = 1
        private const val ACTION_RESPONSE_MAX_TOKENS = 1_536
        private const val VOICE_ACTION_RESPONSE_MAX_TOKENS = 768
        private const val ACTION_RESPONSE_RETRY_MAX_TOKENS = 1_536
        private const val TAKE_OVER_TIMEOUT_MS = 5 * 60_000L
        private const val MAX_RUN_MS = 30 * 60_000L
        private const val ACCESSIBILITY_QUIET_MS = 120L
        private const val TAP_SETTLE_MS = 900L
        private const val SWIPE_SETTLE_MS = 1_000L
        private const val OPEN_APP_SETTLE_MS = 1_000L
        /** The ring shows this long before the finger lands, so the eye gets there first. */
        private const val AIM_MS = 260L
        private const val LONG_PRESS_MS = 900L
        private const val SWIPE_MS = 350L
        private const val SCROLL_MS = 400L
        private const val HANDOFF = "\u0000handoff"
    }
}
