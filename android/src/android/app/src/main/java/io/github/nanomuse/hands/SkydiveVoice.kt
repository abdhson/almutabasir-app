package io.github.nanomuse.hands

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.openminis.app.accessibility.MinisAccessibilityService
import com.openminis.app.service.AgentForegroundService
import com.openminis.app.speech.SpeechRecognitionManager
import com.openminis.app.speech.SystemSpeechRecognitionEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** Fast, text-first voice mode. It deliberately does not share Hands' screenshot loop. */
object SkydiveVoiceController {
    private const val TAG = "SkydiveVoice"
    private const val PREFS = "skydive_voice"
    private const val KEY_TTS = "tts_enabled"
    private const val KEY_SILENCE_TIMEOUT_MS = "silence_timeout_ms"
    // nanoMuse: add 200 ms to the actual VAD/recognizer endpoint for compound Arabic turns.
    private const val DEFAULT_SILENCE_TIMEOUT_MS = 1_200
    internal const val WAITING_STATUS = "تم — في انتظار أمرك التالي..."
    private const val MAX_ACTIONS = 4
    private const val MAX_NODES = 100
    private const val DUPLICATE_WINDOW_MS = 2_500L
    /** Real silence (ms) that must pass before an unconnected partial is treated as final. */
    internal const val PARTIAL_SILENCE_HOLD_MS = 900L
    // Lazy so merely loading this object in JVM unit tests (which touch only
    // the pure routing helpers) never resolves Dispatchers.Main; the scope
    // is created on first real use on-device, where Main always exists.
    private val scope: CoroutineScope by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }
    private val listening = AtomicBoolean(false)
    private var sessionJob: Job? = null
    private var lastStartedUtteranceKey: String? = null
    private var lastStartedAtMs = 0L
    private var recognitionStateJob: Job? = null
    /** Last turn's failure, kept visible until the next accepted utterance clears it. */
    private var lastTurnError: String = ""
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsSpeaking = false
    private var errorCount = 0
    private var appContext: Context? = null
    private var voiceCapsule: HandsCapsule? = null
    private var approvalSessionId: String? = null
    private var selectedActiveEntryId: String? = null

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()
    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status.asStateFlow()
    private val _microphoneStatus = MutableStateFlow("متوقف")
    val microphoneStatus: StateFlow<String> = _microphoneStatus.asStateFlow()
    private val _transcript = MutableStateFlow("")
    val transcript: StateFlow<String> = _transcript.asStateFlow()
    private val _stepStatus = MutableStateFlow("")
    val stepStatus: StateFlow<String> = _stepStatus.asStateFlow()
    private val _error = MutableStateFlow("")
    val error: StateFlow<String> = _error.asStateFlow()
    private val _screenModelName = MutableStateFlow("")
    val screenModelName: StateFlow<String> = _screenModelName.asStateFlow()
    private val _ttsEnabled = MutableStateFlow(false)
    val ttsEnabled: StateFlow<Boolean> = _ttsEnabled.asStateFlow()

    internal fun boundedSilenceTimeoutMs(timeoutMs: Int): Int = timeoutMs.coerceIn(1_150, 2_500)

    internal enum class VoiceCommandRoute { END_SESSION, STOP_TASK, PREEMPT_HANDS, HANDS_TASK }

    internal data class VoiceCommandPlan(
        val route: VoiceCommandRoute,
    ) {
        val keepsSession: Boolean get() = route != VoiceCommandRoute.END_SESSION
        val rearmsMicrophone: Boolean get() = keepsSession
        val keepsCapsule: Boolean get() = keepsSession
    }

    internal fun planVoiceCommand(raw: String, taskInFlight: Boolean): VoiceCommandPlan {
        if (isStopSessionCommand(raw)) return VoiceCommandPlan(VoiceCommandRoute.END_SESSION)
        if (isTaskStopCommand(raw)) return VoiceCommandPlan(VoiceCommandRoute.STOP_TASK)
        // AI-first: every other sentence (navigation, exit, search, send, compound or a
        // change of direction mid-task) goes to the screen agent as a whole, with context.
        if (taskInFlight) return VoiceCommandPlan(VoiceCommandRoute.PREEMPT_HANDS)
        return VoiceCommandPlan(VoiceCommandRoute.HANDS_TASK)
    }

    fun start(context: Context, sessionId: String? = null, activeModelEntryId: String? = null) {
        if (_active.value) return
        val ctx = context.applicationContext
        appContext = ctx
        approvalSessionId = sessionId
        selectedActiveEntryId = activeModelEntryId
        errorCount = 0
        lastTurnError = ""
        _error.value = ""
        _screenModelName.value = ""
        _transcript.value = ""
        _stepStatus.value = ""
        lastStartedUtteranceKey = null
        lastStartedAtMs = 0L
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _ttsEnabled.value = prefs.getBoolean(KEY_TTS, false)
        configureFastSpeech(true, prefs.getInt(KEY_SILENCE_TIMEOUT_MS, DEFAULT_SILENCE_TIMEOUT_MS))
        _active.value = true
        _microphoneStatus.value = "جارٍ تهيئة الميكروفون…"
        _status.value = "الجلسة صامتة افتراضياً"
        try {
            AgentForegroundService.startSkydive(ctx)
        } catch (t: Throwable) {
            _active.value = false
            val reason = "تعذّر تشغيل خدمة الميكروفون: ${t.message ?: "خطأ"}"
            _microphoneStatus.value = "تعذّر بدء الميكروفون"
            _error.value = reason
            _status.value = reason
            return
        }
        voiceCapsule = HandsCapsule(
            ctx,
            showStage = !Hands.backgroundScreen(ctx),
            overlayMode = Hands.backgroundOverlayMode(ctx),
            persistentVoiceSession = true,
        ).also { capsule ->
            capsule.onStop = { stop(ctx) }
            capsule.voiceStatus(WAITING_STATUS, listening = true)
        }
        recognitionStateJob?.cancel()
        recognitionStateJob = scope.launch {
            SpeechRecognitionManager.state.collect { state ->
                if (_active.value) {
                    val status = when (state) {
                        com.openminis.app.speech.RecognitionState.STARTING -> "جارٍ بدء الاستماع…"
                        com.openminis.app.speech.RecognitionState.RECORDING -> "جاري الاستماع…"
                        com.openminis.app.speech.RecognitionState.FINISHING -> "جارٍ إنهاء التسجيل…"
                        com.openminis.app.speech.RecognitionState.IDLE -> "الميكروفون متوقف مؤقتاً"
                    }
                    _microphoneStatus.value = status
                    if (!Hands.active.value && sessionJob?.isActive != true) {
                        val detail = if (state == com.openminis.app.speech.RecognitionState.RECORDING && errorCount >= VOICE_ERRORS_BEFORE_NOTICE && _error.value.isNotBlank()) {
                            "تعذّر التعرف على الصوت · إعادة المحاولة"
                        } else if (state == com.openminis.app.speech.RecognitionState.RECORDING) {
                            "$status · $WAITING_STATUS"
                        } else {
                            _stepStatus.value.ifBlank { if (state == com.openminis.app.speech.RecognitionState.IDLE) WAITING_STATUS else status }
                        }
                        voiceCapsule?.voiceStatus(
                            detail,
                            listening = state == com.openminis.app.speech.RecognitionState.STARTING ||
                                state == com.openminis.app.speech.RecognitionState.RECORDING,
                        )
                    }
                }
            }
        }
        if (_ttsEnabled.value) initTts(ctx)
        listenNext()
    }

    fun reportStartupError(message: String) {
        _microphoneStatus.value = "تعذّر بدء الميكروفون"
        _error.value = message
        _status.value = "تعذّر بدء Skydive"
    }

    fun clearError() {
        lastTurnError = ""
        _error.value = ""
    }

    fun stop(context: Context? = appContext) {
        _active.value = false
        configureFastSpeech(false)
        HandsEpoch.next()
        ttsSpeaking = false
        recognitionStateJob?.cancel()
        recognitionStateJob = null
        approvalSessionId?.let { runCatching { Hands.stopCurrentForSession(it) } }
        voiceCapsule?.hide()
        voiceCapsule = null
        sessionJob?.cancel()
        sessionJob = null
        approvalSessionId = null
        selectedActiveEntryId = null
        listening.set(false)
        if (SpeechRecognitionManager.state.value != com.openminis.app.speech.RecognitionState.IDLE) {
            SpeechRecognitionManager.cancelRecording()
        }
        runCatching { tts?.stop() }
        tts?.shutdown()
        tts = null
        ttsReady = false
        context?.applicationContext?.let { runCatching { AgentForegroundService.stopSkydive(it) } }
        _microphoneStatus.value = "متوقف"
        _status.value = "تم إيقاف Skydive"
    }

    /** Called when the shared foreground-service notification stops all sessions. */
    internal fun stopFromService() {
        _active.value = false
        configureFastSpeech(false)
        HandsEpoch.next()
        recognitionStateJob?.cancel()
        recognitionStateJob = null
        approvalSessionId?.let { runCatching { Hands.stopCurrentForSession(it) } }
        voiceCapsule?.hide()
        voiceCapsule = null
        sessionJob?.cancel()
        sessionJob = null
        approvalSessionId = null
        selectedActiveEntryId = null
        listening.set(false)
        if (SpeechRecognitionManager.state.value != com.openminis.app.speech.RecognitionState.IDLE) {
            SpeechRecognitionManager.cancelRecording()
        }
        runCatching { tts?.stop() }
        tts?.shutdown()
        tts = null
        ttsReady = false
        ttsSpeaking = false
        _microphoneStatus.value = "متوقف"
        _status.value = "تم إيقاف Skydive"
    }

    fun setTtsEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_TTS, enabled).apply()
        _ttsEnabled.value = enabled
        if (enabled) initTts(context.applicationContext) else {
            ttsSpeaking = false
            runCatching { tts?.stop() }
            if (_active.value) listenNext()
        }
    }

    fun setSilenceTimeoutMs(context: Context, timeoutMs: Int) {
        val bounded = boundedSilenceTimeoutMs(timeoutMs)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_SILENCE_TIMEOUT_MS, bounded).apply()
        if (_active.value) configureFastSpeech(true, bounded)
    }

    private fun configureFastSpeech(enabled: Boolean, timeoutMs: Int = DEFAULT_SILENCE_TIMEOUT_MS) {
        val system = SpeechRecognitionManager.availableEngines()
            .filterIsInstance<SystemSpeechRecognitionEngine>()
            .firstOrNull() ?: return
        if (enabled) {
            system.skydiveSilenceTimeoutMs = boundedSilenceTimeoutMs(timeoutMs)
            system.skydiveFastMode = true
        } else {
            system.skydiveFastMode = false
        }
    }

    private fun initTts(context: Context) {
        if (tts != null) return
        tts = TextToSpeech(context) { result ->
            ttsReady = result == TextToSpeech.SUCCESS
            if (ttsReady) {
                tts?.language = Locale.getDefault()
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) { ttsSpeaking = true }
                    override fun onDone(id: String?) { resumeAfterSpeech() }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) { resumeAfterSpeech() }
                })
            }
        }
    }

    private fun resumeAfterSpeech() {
        ttsSpeaking = false
        if (_active.value) scope.launch {
            voiceCapsule?.voiceStatus(WAITING_STATUS, listening = true)
            delay(160)
            listenNext()
        }
    }

    internal fun capsuleForVoiceSession(sessionId: String?): HandsCapsule? =
        voiceCapsule?.takeIf { _active.value && approvalSessionId == sessionId }

    internal fun updateLiveStepStatus(line: String) {
        if (!_active.value) return
        _stepStatus.value = line
        voiceCapsule?.voiceStatus(line, listening = true)
    }

    private fun speakIfEnabled(text: String?) {
        if (text == null) return
        if (!_ttsEnabled.value || !ttsReady || tts == null || text.isBlank()) return
        // nanoMuse: pause a concurrently re-armed capture before optional TTS to prevent self-triggering.
        if (SpeechRecognitionManager.state.value != com.openminis.app.speech.RecognitionState.IDLE) {
            SpeechRecognitionManager.cancelRecording()
        }
        listening.set(false)
        ttsSpeaking = true
        voiceCapsule?.voiceStatus(WAITING_STATUS, listening = false)
        tts?.speak(text.take(180), TextToSpeech.QUEUE_FLUSH, null, "skydive-${System.nanoTime()}")
    }

    private fun listenNext() {
        if (!_active.value || ttsSpeaking || !listening.compareAndSet(false, true)) return
        if (SpeechRecognitionManager.state.value != com.openminis.app.speech.RecognitionState.IDLE) {
            listening.set(false)
            scope.launch { delay(180); listenNext() }
            return
        }
        SpeechRecognitionManager.startRecording(
            onPartialOrFinal = { text, final ->
                if (text.isNotBlank()) _transcript.value = text
                if (final && text.isNotBlank()) {
                    errorCount = 0
                    _error.value = ""
                    handleRecognizedUtterance(text, fromPartial = false)
                }
            },
            onPartial = { text ->
                if (!_active.value || text.isBlank()) return@startRecording
                _transcript.value = text
                // Warm-up only: nothing is executed from a partial except an explicit stop.
                warmUp()
                val taskIsActive = Hands.active.value || sessionJob?.isActive == true
                when (partialVoiceDecision(text)) {
                    PartialVoiceDecision.INTERRUPT_NOW -> {
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (shouldAcceptVoiceTask(text, false, lastStartedUtteranceKey, lastStartedAtMs, now)) {
                            listening.set(false)
                            if (SpeechRecognitionManager.state.value != com.openminis.app.speech.RecognitionState.IDLE) {
                                runCatching { SpeechRecognitionManager.cancelRecording() }
                            }
                            handleStopTaskUtterance(text, now)
                        }
                    }
                    PartialVoiceDecision.HOLD_FOR_FINAL ->
                        if (!taskIsActive) voiceCapsule?.voiceStatus("سمعت: ${text.take(120)}… أكمل", listening = true)
                    PartialVoiceDecision.SILENCE_DISPATCH, PartialVoiceDecision.IGNORE ->
                        if (!taskIsActive) voiceCapsule?.voiceStatus("سمعت: ${text.take(120)}", listening = true)
                }
            },
            onError = { error, message ->
                listening.set(false)
                if (!_active.value) return@startRecording
                val taskActive = Hands.active.value || sessionJob?.isActive == true
                if (isTransientVoiceError(error)) {
                    // Silence/no-match breaks the streak and never replaces an active task line.
                    errorCount = 0
                    Log.i(TAG, "transient recognition event ${error?.name}; re-arming quietly")
                    _microphoneStatus.value = "جاري الاستماع…"
                    scope.launch { delay(120); listenNext() }
                    return@startRecording
                }
                if (taskActive) {
                    // Failures during a task do not count toward a user-facing microphone warning.
                    errorCount = 0
                    scope.launch { delay(250); listenNext() }
                    return@startRecording
                }
                errorCount++
                val reason = message ?: "تعذّر التعرف على الصوت"
                if (!shouldShowVoiceFailure(errorCount, taskActive)) {
                    scope.launch { delay(250); listenNext() }
                    return@startRecording
                }
                _error.value = reason
                _status.value = reason
                _microphoneStatus.value = "تعذّر التعرف على الصوت"
                val retryDelayMs = (250L * (1L shl (errorCount - VOICE_ERRORS_BEFORE_NOTICE).coerceAtMost(4))).coerceAtMost(4_000L)
                voiceCapsule?.voiceStatus("تعذّر التعرف على الصوت · إعادة المحاولة", listening = false)
                scope.launch { delay(retryDelayMs); listenNext() }
            },
        )
    }

    private fun launchUtterance(text: String, epoch: Long = HandsEpoch.current()) {
        sessionJob = scope.launch {
            // SpeechRecognitionManager publishes IDLE just after this callback returns.
            // Yield so any optional TTS begins only after the microphone is released.
            yield()
            var failed = false
            try {
                executeUtterance(text, epoch)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                failed = true
                Log.w(TAG, "turn failed", failure)
                val reason = failure.message?.takeIf { it.isNotBlank() }
                    ?: "${failure.javaClass.simpleName} (بدون رسالة)"
                _error.value = reason
                lastTurnError = reason
                _status.value = "لم يكتمل الأمر: $reason"
                _stepStatus.value = "السبب: ${reason.take(140)}"
                voiceCapsule?.voiceStatus(_stepStatus.value, listening = true)
            }
            if (_active.value && !ttsSpeaking) {
                if (!Hands.active.value && !failed && lastTurnError.isBlank()) {
                    _stepStatus.value = WAITING_STATUS
                    voiceCapsule?.voiceStatus(WAITING_STATUS, listening = true)
                }
                delay(180)
                listenNext()
            }
        }
    }

    internal fun normalizedUtterance(raw: String): String = normalizeArabic(raw)

    internal fun normalizeArabic(raw: String): String = raw.trim().lowercase(Locale.ROOT)
        .replace(Regex("[\\u064B-\\u065F\\u0670\\u0640]"), "")
        .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
        .replace('ؤ', 'و').replace('ئ', 'ي').replace('ة', 'ه').replace('ى', 'ي')
        .replace(Regex("[\\p{P}\\s]+"), " ").trim()

    internal fun shouldAcceptVoiceTask(
        utterance: String,
        taskInFlight: Boolean,
        previousUtterance: String?,
        previousAtMs: Long,
        nowMs: Long,
        duplicateWindowMs: Long = DUPLICATE_WINDOW_MS,
    ): Boolean {
        if (taskInFlight) return false
        val current = normalizedUtterance(utterance)
        if (current.isBlank()) return false
        val previous = previousUtterance?.let(::normalizedUtterance)
        return current != previous || nowMs - previousAtMs >= duplicateWindowMs
    }

    /** Capsule status: `خطوة 3 · UI · AI 480ms · UI 110ms · افتح واتساب`. */
    internal fun voiceStatusLine(step: Int, route: String, aiMs: Long?, uiMs: Long?, task: String): String = buildString {
        append("خطوة ").append(step.coerceAtLeast(1)).append(" · ").append(route)
        aiMs?.let { append(" · AI ").append(it).append("ms") }
        uiMs?.let { append(" · UI ").append(it).append("ms") }
        task.trim().takeIf { it.isNotBlank() }?.let { append(" · ").append(it.take(48)) }
    }

    internal fun isTaskStopCommand(raw: String): Boolean {
        val command = normalizedUtterance(raw)
        return setOf(
        "توقف", "توقف المهمة", "وقف", "وقف المهمة", "قف", "أوقف", "اوقف", "أوقف المهمة", "اوقف المهمة",
        "إيقاف", "الغاء", "إلغاء", "ألغ", "الغ", "بس", "استنى", "لا تبعت", "لا ترسل", "خليك",
        "stop", "stop it", "stop now", "cancel", "cancel that", "abort", "halt",
        ).any { normalizedUtterance(it) == command }
    }

    internal fun isStopSessionCommand(raw: String): Boolean {
        val command = normalizedUtterance(raw)
        return setOf(
        "stop listening", "stop skydive", "أوقف الاستماع", "اوقف الاستماع", "إيقاف الاستماع",
        "أوقف skydive", "اوقف skydive", "إيقاف skydive", "أنهي الجلسة", "انهي الجلسة",
        "سكّر skydive", "سكر skydive", "أغلق المساعد", "اغلق المساعد", "اطلع من الوضع الصوتي",
        ).any { normalizedUtterance(it) == command }
    }

    internal enum class PartialVoiceDecision { IGNORE, INTERRUPT_NOW, HOLD_FOR_FINAL, SILENCE_DISPATCH }

    /**
     * What a partial transcript may do. Nothing here opens apps, taps or types: only an
     * explicit stop runs immediately. A partial still waiting for "و…" connectors is held
     * until the final result; anything else is dispatched only after [PARTIAL_SILENCE_HOLD_MS]
     * of real silence with no further partial.
     */
    internal fun partialVoiceDecision(raw: String): PartialVoiceDecision {
        val text = normalizedUtterance(raw)
        if (text.isBlank()) return PartialVoiceDecision.IGNORE
        if (isPartialInterruptCommand(text)) return PartialVoiceDecision.INTERRUPT_NOW
        if (hasConnectorWords(raw)) return PartialVoiceDecision.HOLD_FOR_FINAL
        return PartialVoiceDecision.SILENCE_DISPATCH
    }

    private val PARTIAL_INTERRUPT = setOf(
        "وقف", "توقف", "ايقاف", "أوقف", "اوقف", "قف", "اسكت", "اسكتي", "اسكتم", "خلاص", "خلص",
        "بس", "استنى", "stop", "stop it", "stop now", "cancel", "abort", "halt",
    )

    internal fun isPartialInterruptCommand(raw: String): Boolean = normalizedUtterance(raw) in PARTIAL_INTERRUPT

    private val CONNECTOR = Regex(
        "(?:^|\\s|(?<=\\p{L}))(?:وبحث|وابحث|ودور|وشوف|واكتب|وحط|وسوي|واعمل|وكمان|وبعدين|وقول|وابعت|وارسل|وأرسل|وابعث|وارجع|وشغل|وافتح|ثم|بعدها|then|and)(?:\\s|$)" +
            "|(?:^|\\s)و(?:ابعث|ابعت|ارسل|ارسله|بعت|اقلب|اتصل|فوت|افتح|افتحوا|اكتب|ابحث|اضغط|انقر|انقل|شغل|شغلي|ارجع|رجع|روح|سجل|بس)(?:\\s|$)" +
            "|(?:^|\\s)(?:ثم|وبعدها|وبعدين|بعدها|وبعد|then|and)(?:\\s|$)" +
            "|(?:^|\\s)و(?:\\s|$)",
    )
    // nanoMuse: keep partials open when they stop at a preposition or Arabic prefix.
    private val OPEN_ENDED_ARABIC_SUFFIX = Regex("(?:^|\\s)(?:بـ?|على|علي|في|عن|الـ?|بال|لل)$")

    /** True when the partial still looks unfinished ("افتح واتساب و…"). */
    internal fun hasConnectorWords(raw: String): Boolean {
        val text = normalizedUtterance(raw)
        if (text.isBlank()) return false
        if (CONNECTOR.containsMatchIn(text)) return true
        if (OPEN_ENDED_ARABIC_SUFFIX.containsMatchIn(text)) return true
        return text.endsWith(" و") || listOf("وبحث", "وابحث", "ودور", "وشوف", "واكتب", "وحط", "وسوي", "واعمل", "وكمان", "وبعدين", "وقول", "وابعت", "وأرسل", "وارسل", "وارجع", "وشغل", "وافتح", "ثم")
            .any { text.endsWith(it) }
    }

    internal const val VOICE_ERRORS_BEFORE_NOTICE = 5

    /** Silence/no-match are transient; repeated actual transcription failures count toward the warning. */
    internal fun isTransientVoiceError(error: com.openminis.app.speech.RecognitionError?): Boolean =
        error == null ||
            error == com.openminis.app.speech.RecognitionError.NO_MATCH

    internal fun shouldShowVoiceFailure(errorCount: Int, taskActive: Boolean): Boolean =
        !taskActive && errorCount >= VOICE_ERRORS_BEFORE_NOTICE

    /** Installed apps (label -> package) for the model to resolve "يوتوب" / "وتس" itself. */
    private val appListReady = AtomicBoolean(false)
    private fun warmUp() {
        val ctx = appContext ?: return
        if (!appListReady.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            runCatching { HandsApps.launchable(ctx) }
            appListReady.set(false)
        }
    }

    internal fun installedAppsForModel(context: Context, limit: Int = 60): String =
        runCatching {
            HandsApps.launchable(context).take(limit).joinToString("; ") { "${it.label} -> ${it.packageName}" }
        }.getOrDefault("")

    internal fun foregroundPackageName(): String? {
        val svc = MinisAccessibilityService.getInstance() ?: return null
        return svc.rootNodes().firstOrNull()?.packageName?.toString()
    }

    /** Every complete utterance lands here. Only stop commands stay off the model. */
    private fun handleRecognizedUtterance(text: String, fromPartial: Boolean) {
        listening.set(false)
        errorCount = 0
        val now = android.os.SystemClock.elapsedRealtime()
        val taskInFlight = sessionJob?.isActive == true
        val plan = planVoiceCommand(text, taskInFlight)
        when (plan.route) {
            VoiceCommandRoute.END_SESSION -> {
                stop()
                return
            }
            VoiceCommandRoute.STOP_TASK -> {
                handleStopTaskUtterance(text, now)
                return
            }
            else -> Unit
        }
        if (!shouldAcceptVoiceTask(text, false, lastStartedUtteranceKey, lastStartedAtMs, now)) {
            _status.value = "تم تجاهل الأمر الصوتي المكرر"
            _stepStatus.value = if (taskInFlight) "الكبسولة تواصل تنفيذ الأمر الحالي" else WAITING_STATUS
            if (!taskInFlight) voiceCapsule?.voiceStatus(WAITING_STATUS, listening = true)
            scheduleListenNext()
            return
        }
        lastStartedUtteranceKey = normalizedUtterance(text)
        lastStartedAtMs = now
        _error.value = ""
        lastTurnError = ""
        // New generation: every plan, queued action and pending input of the old task is stale.
        val epoch = HandsEpoch.next()
        if (plan.route == VoiceCommandRoute.PREEMPT_HANDS) {
            val session = approvalSessionId
            val accepted = session != null && Hands.preemptCurrentForSession(session, text)
            if (accepted) {
                _status.value = "غيّرت الوجهة"
                _stepStatus.value = "خطوة 1 · جارٍ فهم الأمر الجديد"
                voiceCapsule?.voiceStatus(_stepStatus.value, listening = true)
            } else {
                // The old local job (if any) can never dispatch: its epoch is stale.
                sessionJob?.cancel()
                launchUtterance(text, epoch)
            }
            scheduleListenNext()
            return
        }
        _status.value = if (fromPartial) "تم التعرف على الأمر بعد الصمت" else "تم التعرف على الأمر"
        _stepStatus.value = "خطوة 1 · جارٍ فهم الأمر"
        launchUtterance(text, epoch)
        // nanoMuse: keep the recognition loop independent from the cancellable Hands job.
        scheduleListenNext()
    }

    private fun handleStopTaskUtterance(text: String, now: Long) {
        if (!shouldAcceptVoiceTask(text, false, lastStartedUtteranceKey, lastStartedAtMs, now)) {
            _status.value = "تم تجاهل أمر الإيقاف المكرر"
            _stepStatus.value = WAITING_STATUS
            voiceCapsule?.voiceStatus(WAITING_STATUS, listening = true)
            scheduleListenNext()
            return
        }
        lastStartedUtteranceKey = normalizedUtterance(text)
        lastStartedAtMs = now
        // Stops bump the epoch too: anything already planned under the old one is refused.
        HandsEpoch.next()
        val taskInFlight = sessionJob?.isActive == true
        if (taskInFlight) {
            val session = approvalSessionId
            val accepted = session != null && Hands.preemptCurrentForSession(session, text)
            if (!accepted) sessionJob?.cancel()
            _error.value = ""
            lastTurnError = ""
            _status.value = "تم إيقاف المهمة الحالية؛ الجلسة ما زالت تستمع"
            _stepStatus.value = WAITING_STATUS
        } else {
            _status.value = "لا توجد مهمة نشطة لإيقافها"
            _stepStatus.value = WAITING_STATUS
        }
        voiceCapsule?.voiceStatus(WAITING_STATUS, listening = true)
        scheduleListenNext()
    }

    private fun scheduleListenNext() {
        scope.launch {
            yield()
            delay(180)
            listenNext()
        }
    }

    /** The rich, compact context the model gets with every utterance. */
    internal data class VoiceTaskContext(
        val task: String,
        val interrupt: Boolean,
        val foregroundPackage: String?,
        val foregroundLabel: String?,
        val apps: String,
    )

    internal fun buildVoiceTaskContext(context: Context, utterance: String, interrupt: Boolean): VoiceTaskContext {
        val pkg = foregroundPackageName()
        return VoiceTaskContext(
            task = utterance.trim().take(700),
            interrupt = interrupt,
            foregroundPackage = pkg,
            foregroundLabel = pkg?.let { HandsApps.labelOf(context, it) },
            apps = installedAppsForModel(context),
        )
    }

    private suspend fun executeUtterance(utterance: String, epoch: Long) {
        val ctx = appContext ?: return
        if (!_active.value || !HandsEpoch.isCurrent(epoch)) return
        _error.value = ""
        lastTurnError = ""
        _screenModelName.value = ""
        vibrate(ctx)
        val interrupt = Hands.active.value
        val contextInfo = withContext(Dispatchers.Default) { buildVoiceTaskContext(ctx, utterance, interrupt) }
        if (!HandsEpoch.isCurrent(epoch)) return
        executeHandsTask(ctx, contextInfo, epoch)
    }

    private suspend fun executeHandsTask(context: Context, info: VoiceTaskContext, epoch: Long) {
        val sessionId = approvalSessionId?.takeIf { it.isNotBlank() }
        if (sessionId == null) {
            _error.value = "لا توجد جلسة محادثة نشطة لتشغيل محرك الشاشة"
            lastTurnError = _error.value
            _status.value = _error.value
            _stepStatus.value = "خطوة 1 · لم يبدأ التنفيذ"
            voiceCapsule?.voiceStatus(_stepStatus.value, listening = true)
            return
        }
        Hands.unavailableReason(context)?.let { reason ->
            // Say why, in the capsule, instead of a silent return to listening.
            _error.value = reason
            lastTurnError = reason
            _status.value = reason
            _stepStatus.value = "لم أنفّذ الأمر: ${reason.take(140)}"
            voiceCapsule?.voiceStatus(_stepStatus.value, listening = true)
            return
        }
        _status.value = "أُرسل الأمر إلى محرك الشاشة"
        _stepStatus.value = "خطوة 1 · جارٍ فهم الأمر"
        voiceCapsule?.voiceStatus(_stepStatus.value, listening = true)
        val args = JSONObject()
            .put("tool_title", info.task.take(72).ifBlank { "مهمة صوتية" })
            .put("task", info.task)
            .put("epoch", epoch)
            .put("interrupt", info.interrupt)
            .put("apps", info.apps)
        info.foregroundPackage?.let { args.put("foreground", it) }
        info.foregroundLabel?.let { args.put("foreground_label", it) }

        val handsStarted = android.os.SystemClock.elapsedRealtime()
        try {
            val result = HandsChatTool.execute(context, sessionId, args.toString(), voiceSession = true)
            val handsTotalMs = android.os.SystemClock.elapsedRealtime() - handsStarted
            Log.i(TAG, "timing route=hands epoch=$epoch hands_total_ms=$handsTotalMs interrupt=${info.interrupt}")
            if (!_active.value) return
            if (!HandsEpoch.isCurrent(epoch)) {
                // A newer command owns the screen now; this result is stale history.
                Log.i(TAG, "ignoring stale hands result for epoch $epoch")
                return
            }
            val body = runCatching { JSONObject(result.output) }.getOrNull()
            _screenModelName.value = body?.optString("model")
                ?.takeIf { it.isNotBlank() && it != "null" }.orEmpty()
            if (result.success) {
                _error.value = ""
                lastTurnError = ""
                _status.value = "اكتملت المهمة"
                _stepStatus.value = WAITING_STATUS
                speakIfEnabled("اكتملت المهمة")
            } else {
                val reason = sequenceOf(body?.optString("message"), body?.optString("question"), result.output.trim())
                    .firstOrNull { !it.isNullOrBlank() }.orEmpty().take(240)
                    .ifBlank { "لم تكتمل المهمة" }
                val rateLimited = reason.contains("rate limited", ignoreCase = true)
                val waitSeconds = Regex("Wait at least (\\d+)s", RegexOption.IGNORE_CASE)
                    .find(reason)?.groupValues?.getOrNull(1)
                _error.value = when {
                    rateLimited && reason.contains("quota", ignoreCase = true) -> "انتهت حصة نموذج الشاشة. اختر نموذجاً آخر."
                    rateLimited && waitSeconds != null -> "نموذج الشاشة يحدّ الطلب؛ أعد المحاولة بعد $waitSeconds ثانية."
                    rateLimited -> "نموذج الشاشة يحدّ الطلب مؤقتاً؛ أعد المحاولة لاحقاً أو بدّل النموذج."
                    else -> reason
                }
                lastTurnError = _error.value
                _status.value = _error.value
                _stepStatus.value = "توقفت: ${_error.value.take(140)}"
                voiceCapsule?.voiceStatus(_stepStatus.value, listening = true)
                speakIfEnabled("توقفت المهمة")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Log.w(TAG, "screen task failed: ${failure.message}", failure)
            if (_active.value && HandsEpoch.isCurrent(epoch)) {
                _error.value = "${failure.javaClass.simpleName}: ${failure.message ?: "خطأ غير معروف"}"
                lastTurnError = _error.value
                _status.value = "تعذّر تشغيل محرك الشاشة"
                _stepStatus.value = "السبب: ${_error.value.take(140)}"
                voiceCapsule?.voiceStatus(_stepStatus.value, listening = true)
            }
        }
        if (_active.value && lastTurnError.isBlank()) {
            _stepStatus.value = WAITING_STATUS
            voiceCapsule?.voiceStatus(WAITING_STATUS, listening = true)
        }
    }

    private fun vibrate(context: Context) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= 31) {
                context.getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (Build.VERSION.SDK_INT >= 26) vibrator?.vibrate(VibrationEffect.createOneShot(24, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Throwable) { }
    }
}
