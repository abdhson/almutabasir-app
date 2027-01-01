package com.openminis.app.live

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class LiveController(
    private val context: Context,
    private val modelRepository: GeminiModelRepository = GeminiModelRepository(),
    private val connectionTester: LiveConnectionTester = LiveConnectionTester(),
) : LiveSession.Listener {
    private val settings = LiveSettingsStore(context)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingToolCalls = mutableSetOf<String>()
    private val activeToolCalls = java.util.concurrent.ConcurrentHashMap<String, LiveProtocol.FunctionCall>()
    private val completedToolCalls = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val deferredToolCalls = java.util.ArrayDeque<LiveProtocol.FunctionCall>()
    private val operationGate = LiveOperationGate()
    private var apiKeyValue: String? = null
    private var storeAvailable = false
    private var initialized = false
    private val eventsLock = Any()
    private val mutableEvents = ArrayDeque<String>()

    var session: LiveSession? = null; private set
    var state: LiveSession.State = LiveSession.State.STOPPED; private set
    var message: String = ""; private set
    var lastReply: String = ""; private set
    var lastInputTranscript: String = ""; private set
    var toolStatus: String = "لا توجد أداة قيد التنفيذ"; private set
    var audioEnabled: Boolean = false
    var model: String = LiveProtocol.MODEL
    var isManualModel: Boolean = false
    var thinkingLevel: String = LiveProtocol.THINKING_AUTO
    var inactivityMs: Long = LiveProtocol.INACTIVITY_TIMEOUT_MS
    var askFirst: Boolean = false
    var echoMuteDuringModelSpeech: Boolean = false
        set(value) {
            field = value
            session?.setMuteMicrophoneDuringModelSpeech(value)
        }
    var uiPreferences: LiveSettingsStore.UiPreferences = LiveSettingsStore.UiPreferences()
        private set
    var catalog: GeminiModelCatalog = GeminiModelCatalog(emptyList()); private set
    var catalogStatus: String = "لم تُحدّث قائمة النماذج"; private set
    var keyStatusText: String = "جارٍ تحميل حالة التخزين…"; private set
    var keyActionLoading: Boolean = false; private set
    var loadingModels: Boolean = false; private set
    var checkingConnection: Boolean = false; private set
    var operationBusy: Boolean = false; private set
    var operationLabel: String = ""; private set
    var diagnosticError: String? = null; private set
    var onChanged: (() -> Unit)? = null
    private var waitingForProjection = false
    private var toolsPaused = false
    private var pendingHomeActivity: WeakReference<Activity>? = null
    private var liveAccessibilityAdapter: LiveAccessibilityAdapter? = null
    var setOfMarkEnabled: Boolean = true

    val sessionInProgress: Boolean
        get() = waitingForProjection || session != null || state != LiveSession.State.STOPPED
    val isRoboticsTextModel: Boolean
        get() = LiveProtocol.isRoboticsTextModel(model)

    private fun beginOperation(label: String): Boolean {
        if (sessionInProgress || !operationGate.tryLock()) return false
        operationBusy = true
        operationLabel = label
        diagnosticError = null
        message = "$label…"
        notifyChanged()
        return true
    }

    private fun endOperation() {
        operationBusy = false
        operationLabel = ""
        operationGate.unlock()
        notifyChanged()
    }

    suspend fun loadSettings() {
        if (initialized) return
        val snapshot = withContext(Dispatchers.IO) { settings.snapshot() }
        uiPreferences = withContext(Dispatchers.IO) { settings.uiPreferences() }
        storeAvailable = snapshot.available
        apiKeyValue = snapshot.apiKey
        model = snapshot.model.ifBlank { LiveProtocol.MODEL }
        thinkingLevel = snapshot.thinkingLevel.uppercase().takeIf { it in THINKING_LEVELS } ?: LiveProtocol.THINKING_AUTO
        inactivityMs = snapshot.inactivityMs.coerceIn(30_000L, 600_000L)
        askFirst = snapshot.askFirst
        echoMuteDuringModelSpeech = snapshot.muteMicDuringModelSpeech
        setOfMarkEnabled = snapshot.setOfMark
        keyStatusText = when {
            !storeAvailable -> "التخزين المشفّر غير متاح على هذا الجهاز"
            apiKeyValue.isNullOrBlank() -> "غير مضاف"
            else -> "محفوظ (لم يُفحص)"
        }
        catalog = apiKeyValue?.let { key -> withContext(Dispatchers.IO) { settings.cachedCatalog(key) } } ?: GeminiModelCatalog(emptyList())
        initialized = true
        selectDefaultIfNeeded()
        addEvent("تم تحميل إعدادات Live من التخزين المشفّر")
        notifyChanged()
        if (!apiKeyValue.isNullOrBlank() && catalog.models.isEmpty()) refreshModels()
    }

    fun foregroundPackageName(): String = liveAccessibilityAdapter?.foregroundPackageName().orEmpty()

    fun hasIndependentKey(): Boolean = storeAvailable && !apiKeyValue.isNullOrBlank()
    fun keyStatus(): String = keyStatusText
    fun events(): List<String> = synchronized(eventsLock) { mutableEvents.toList() }
    fun diagnosticsText(): String = events().joinToString("\n")

    suspend fun saveIndependentKey(value: String): Boolean {
        if (value.isBlank()) return false
        if (!beginOperation("جارٍ حفظ المفتاح")) return false
        keyActionLoading = true
        keyStatusText = "جارٍ حفظ المفتاح مشفّراً…"
        notifyChanged()
        try {
            val saved = withContext(Dispatchers.IO) { settings.saveApiKey(value.trim()) }
            if (!saved) {
                keyStatusText = if (storeAvailable) "غير مضاف" else "التخزين المشفّر غير متاح على هذا الجهاز"
                reportError("تعذر حفظ المفتاح في التخزين المشفّر؛ لم يُحفظ كنص عادي")
                return false
            }
            apiKeyValue = value.trim()
            catalog = GeminiModelCatalog(emptyList())
            catalogStatus = "جارٍ جلب النماذج…"
            keyStatusText = "محفوظ (لم يُفحص)"
            addEvent("حُفظ مفتاح مستقل مشفّر؛ بدء جلب قائمة النماذج")
            notifyChanged()
            // The credential has already been durably saved. A catalog/network failure must not
            // report that the save failed or leave the user unsure whether the key was persisted.
            refreshModelsWhileLocked()
            return true
        } finally {
            keyActionLoading = false
            if (message.startsWith("جارٍ حفظ المفتاح")) message = ""
            endOperation()
        }
    }

    suspend fun clearIndependentKey(): Boolean {
        if (!beginOperation("جارٍ مسح المفتاح")) return false
        keyActionLoading = true
        notifyChanged()
        try {
            val cleared = withContext(Dispatchers.IO) { settings.clearApiKey() }
            if (!cleared) {
                reportError("تعذر مسح المفتاح من التخزين المشفّر")
                notifyChanged()
                return false
            }
            apiKeyValue = null
            catalog = GeminiModelCatalog(emptyList())
            catalogStatus = "لم تُحدّث قائمة النماذج"
            keyStatusText = if (storeAvailable) "غير مضاف" else "التخزين المشفّر غير متاح على هذا الجهاز"
            model = LiveProtocol.MODEL
            isManualModel = false
            diagnosticError = null
            addEvent("مُسح المفتاح وكاش النماذج المرتبط به")
            notifyChanged()
            return true
        } finally {
            keyActionLoading = false
            endOperation()
        }
    }

    suspend fun persistSettings() {
        val selectedModel = model.trim().ifBlank { LiveProtocol.MODEL }
        val selectedThinking = thinkingLevel.uppercase().takeIf { it in THINKING_LEVELS } ?: LiveProtocol.THINKING_AUTO
        val timeout = inactivityMs.coerceIn(30_000L, 600_000L)
        val confirmation = askFirst
        val echoMute = echoMuteDuringModelSpeech
        val marks = setOfMarkEnabled
        withContext(Dispatchers.IO) {
            settings.saveModel(selectedModel)
            settings.saveThinkingLevel(selectedThinking)
            settings.saveInactivityMs(timeout)
            settings.saveAskFirst(confirmation)
            settings.saveMuteMicDuringModelSpeech(echoMute)
            settings.saveSetOfMark(marks)
        }
    }

    fun applyUiPreferences(preferences: LiveSettingsStore.UiPreferences) {
        uiPreferences = preferences.copy(
            captionDisplay = preferences.captionDisplay.takeIf { it in LIVE_CAPTION_MODES } ?: LIVE_CAPTION_FLOATING,
            responseGain = preferences.responseGain.coerceIn(1f, 1.8f),
        )
        session?.setResponseAudioMuted(uiPreferences.muteModelReply)
        session?.setOutputGainPercent((uiPreferences.responseGain * 100f).roundToInt())
        session?.setPreferClearSpeaker(uiPreferences.clearSpeaker)
    }

    fun setResponseAudioMuted(muted: Boolean) {
        uiPreferences = uiPreferences.copy(muteModelReply = muted)
        session?.setResponseAudioMuted(muted)
        Thread { settings.saveMuteModelReply(muted) }.start()
        notifyChanged()
    }

    fun toggleResponseAudioMute(): Boolean {
        val muted = !uiPreferences.muteModelReply
        setResponseAudioMuted(muted)
        return muted
    }

    fun setCaptionDisplay(value: String) {
        val mode = value.takeIf { it in LIVE_CAPTION_MODES } ?: LIVE_CAPTION_FLOATING
        uiPreferences = uiPreferences.copy(captionDisplay = mode)
        Thread { settings.saveCaptionDisplay(mode) }.start()
        LiveForegroundService.refreshUiPreferences(context)
        notifyChanged()
    }

    fun setClearSpeaker(enabled: Boolean) {
        uiPreferences = uiPreferences.copy(clearSpeaker = enabled)
        session?.setPreferClearSpeaker(enabled)
        Thread { settings.saveClearSpeaker(enabled) }.start()
        notifyChanged()
    }

    fun setResponseGain(gain: Float) {
        val safeGain = gain.coerceIn(1f, 1.8f)
        uiPreferences = uiPreferences.copy(responseGain = safeGain)
        session?.setOutputGainPercent((safeGain * 100f).roundToInt())
        Thread { settings.saveResponseGain(safeGain) }.start()
        notifyChanged()
    }

    suspend fun refreshModels() {
        if (!beginOperation("جارٍ تحديث النماذج")) {
            if (sessionInProgress) reportError("أوقف جلسة Live قبل تحديث النماذج")
            return
        }
        try {
            refreshModelsWhileLocked()
        } finally {
            endOperation()
        }
    }

    private suspend fun refreshModelsWhileLocked(): Boolean {
        val key = apiKeyValue
        if (key.isNullOrBlank()) {
            catalogStatus = "أضف مفتاح Gemini أولاً"
            notifyChanged()
            return false
        }
        loadingModels = true
        catalogStatus = "جارٍ الجلب…"
        addEvent("بدء GET /v1beta/models عبر x-goog-api-key")
        notifyChanged()
        return try {
            val fresh = modelRepository.fetch(key)
            withContext(Dispatchers.IO) { settings.saveCatalog(key, fresh) }
            catalog = fresh
            keyStatusText = "المفتاح صالح (HTTP) — WebSocket لم يُفحص"
            catalogStatus = buildString {
                append("${fresh.models.size} نموذج متاح — ${fresh.selectableLiveModels.size} يدعم Live")
                if (fresh.truncatedAtPageLimit) append(" (توقف الجلب عند الحد الآمن: 10 صفحات)")
            }
            selectDefaultIfNeeded()
            withContext(Dispatchers.IO) { settings.saveModel(model) }
            addEvent("نجح جلب النماذج وتصنيفها: ${fresh.liveModels.size} Bidi، ${fresh.transcriptionModels.size} تفريغ، ${fresh.translationModels.size} ترجمة، ${fresh.roboticsModels.size} روبوتات/نص، ${fresh.restModels.size} REST")
            true
        } catch (failure: ModelApiException) {
            applyHttpFailure(failure.httpStatus, failure.safeMessage)
            false
        } catch (_: Exception) {
            catalogStatus = "تعذر جلب النماذج؛ تحقق من الشبكة ثم أعد المحاولة"
            if (keyStatusText != "غير صالح (401/403)" && keyStatusText != "تجاوز الحصة (429)") keyStatusText = "محفوظ (لم يُفحص)"
            reportError(catalogStatus)
            false
        } finally {
            loadingModels = false
            notifyChanged()
        }
    }

    suspend fun checkKeyAndConnection() {
        if (!beginOperation("جارٍ فحص المفتاح والاتصال")) {
            if (sessionInProgress) reportError("أوقف جلسة Live قبل فحص الاتصال")
            return
        }
        val key = apiKeyValue
        if (key.isNullOrBlank()) {
            reportError("أضف مفتاح Gemini أولاً")
            endOperation()
            return
        }
        checkingConnection = true
        addEvent("بدء فحص المفتاح: قائمة النماذج ثم WebSocket setupComplete")
        notifyChanged()
        var httpValidated = false
        try {
            val fresh = modelRepository.fetch(key)
            catalog = fresh
            withContext(Dispatchers.IO) { settings.saveCatalog(key, fresh) }
            httpValidated = true
            keyStatusText = "المفتاح صالح (HTTP) — WebSocket لم يُفحص"
            selectDefaultIfNeeded()
            val selectedId = model.removePrefix("models/")
            val knownModel = fresh.models.firstOrNull { it.id == selectedId }
            if ((knownModel != null && !knownModel.selectableForLive) ||
                (!isManualModel && !fresh.isSelectableModel(selectedId))) {
                val explanation = "النموذج المحدد لا يدعم BidiGenerateContent؛ اختر نموذج Live متوافقاً"
                keyStatusText = "صالح للمفتاح؛ النموذج غير متوافق"
                reportError(explanation)
                return
            }
            addEvent("نجح فحص HTTP؛ بدء اتصال WebSocket سريع بلا مدخلات")
            val result = connectionTester.test(key, model, audioEnabled, thinkingLevel)
            result.attempts.forEach(::addEvent)
            if (result.success) {
                keyStatusText = if (result.attempts.size > 1) "صالح ومرتبط (Live جاهز — Setup أدنى)" else "صالح ومرتبط (Live جاهز)"
                message = result.safeMessage
                addEvent("نجح WebSocket واستُلم setupComplete؛ أُغلق الاتصال نظيفاً")
            } else {
                when (result.code) {
                    401, 403 -> keyStatusText = "غير صالح (401/403)"
                    429 -> keyStatusText = "تجاوز الحصة (429)"
                    else -> keyStatusText = if (httpValidated) "المفتاح صالح — فشل WebSocket${result.code?.let { " ($it)" } ?: ""}" else "محفوظ (لم يُفحص)"
                }
                reportError(result.safeMessage)
            }
        } catch (failure: ModelApiException) {
            applyHttpFailure(failure.httpStatus, failure.safeMessage)
        } catch (_: Exception) {
            keyStatusText = if (httpValidated) "المفتاح صالح — فشل WebSocket" else "محفوظ (لم يُفحص)"
            reportError("تعذر إكمال فحص المفتاح والاتصال")
        } finally {
            checkingConnection = false
            endOperation()
        }
    }

    private fun selectDefaultIfNeeded() {
        val valid = catalog.isSelectableModel(model)
        if (!isManualModel && !valid) {
            catalog.defaultLiveModel()?.let { model = it }
                ?: run { model = LiveProtocol.MODEL }
        }
    }

    private fun applyHttpFailure(code: Int?, safeMessage: String) {
        keyStatusText = when (code) {
            401, 403 -> "غير صالح (401/403)"
            429 -> "تجاوز الحصة (429)"
            else -> if (hasIndependentKey()) "محفوظ (لم يُفحص)" else "غير مضاف"
        }
        reportError(safeMessage)
    }

    fun setModel(value: String, manual: Boolean) {
        model = value.trim().removePrefix("models/").ifBlank { LiveProtocol.MODEL }
        isManualModel = manual
        if (LiveProtocol.isRoboticsTextModel(model)) {
            audioEnabled = false
            thinkingLevel = LiveProtocol.THINKING_AUTO
        }
        message = if (manual && catalog.liveModels.none { it.id == model }) "نموذج يدوي تجريبي؛ توافق Bidi غير متحقق" else ""
        notifyChanged()
    }

    private fun addEvent(detail: String) {
        val safe = redact(detail)
        val time = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())
        synchronized(eventsLock) {
            mutableEvents.addLast("$time · ${safe.take(1_200)}")
            while (mutableEvents.size > 10) mutableEvents.removeFirst()
        }
        notifyChanged()
    }

    private fun redact(value: String): String {
        var safe = value
        apiKeyValue?.takeIf(String::isNotBlank)?.let { safe = safe.replace(it, "[مفتاح مخفي]") }
        safe = safe.replace(Regex("(?i)([?&]key=)[^&\\s]+"), "$1[مخفي]")
        safe = safe.replace(Regex("(?i)(x-goog-api-key[:=]\\s*)[^\\s,]+"), "$1[مخفي]")
        safe = safe.replace(Regex("(?i)Bearer\\s+[^\\s,]+"), "Bearer [مخفي]")
        safe = safe.replace(Regex("wss?://[^\\s]+"), "[عنوان اتصال محذوف]")
        return safe.take(1_200)
    }

    private fun reportError(safeMessage: String) {
        diagnosticError = redact(safeMessage)
        message = diagnosticError.orEmpty()
        addEvent(diagnosticError.orEmpty())
    }

    private fun notifyChanged() {
        if (Looper.myLooper() == Looper.getMainLooper()) onChanged?.invoke() else mainHandler.post { onChanged?.invoke() }
    }

    fun toggle(activity: Activity, requestProjection: () -> Unit) {
        if (session != null) { stop(); return }
        if (operationGate.isLocked() || operationBusy || loadingModels || checkingConnection || keyActionLoading) {
            fail("انتظر انتهاء فحص المفتاح أو تحديث النماذج قبل بدء الجلسة")
            return
        }
        if (waitingForProjection) return
        diagnosticError = null
        message = ""
        if (LiveProtocol.isRoboticsTextModel(model) && audioEnabled) return fail("هذا النموذج نصّي فقط؛ اختر وضع نص + شاشة فقط")
        if (!hasIndependentKey()) return fail("أضف مفتاح Gemini Live المستقل أولاً")
        val selectedId = model.removePrefix("models/")
        val knownModel = catalog.models.firstOrNull { it.id == selectedId }
        if ((knownModel != null && !knownModel.selectableForLive) ||
            (!isManualModel && catalog.models.isNotEmpty() && !catalog.isSelectableModel(selectedId))) {
            return fail("النموذج المحدد لا يدعم BidiGenerateContent؛ اختر نموذج Live متوافقاً")
        }
        if (audioEnabled && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return fail("يلزم السماح بالميكروفون لتشغيل الصوت")
        if (com.openminis.app.accessibility.MinisAccessibilityService.getInstance() == null) { fail("فعّل خدمة إمكانية الوصول للتحكم بالأفعال"); activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); return }
        if (!Settings.canDrawOverlays(context)) { fail("اسمح بالظهور فوق التطبيقات لإظهار زر الإيقاف العائم"); activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)); return }
        pendingHomeActivity = WeakReference(activity)
        waitingForProjection = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            message = "بدء التقاط الشاشة عبر خدمة إمكانية الوصول…"
            addEvent("بدء جلسة Accessibility-first؛ بلا نافذة موافقة MediaProjection")
            startAccessibilityForegroundService()
        } else {
            message = "اسمح بالتقاط الشاشة للبدء"
            addEvent("طلب موافقة MediaProjection لإصدار Android أقدم من 11")
            notifyChanged()
            requestProjection()
        }
    }

    private fun startAccessibilityForegroundService() {
        val intent = Intent(context, LiveForegroundService::class.java)
            .putExtra(LiveForegroundService.EXTRA_AUDIO, audioEnabled)
        try {
            ContextCompat.startForegroundService(context, intent)
        } catch (_: Exception) {
            waitingForProjection = false
            fail("تعذر بدء خدمة جلسة جيمني لايف")
        }
    }

    fun startAfterProjection(resultCode: Int, data: Intent?) {
        if (!waitingForProjection || resultCode != Activity.RESULT_OK || data == null) {
            waitingForProjection = false
            return fail("لم تتم الموافقة على التقاط الشاشة")
        }
        if (apiKeyValue.isNullOrBlank()) {
            waitingForProjection = false
            return fail("مفتاح Gemini Live المستقل غير موجود")
        }
        val intent = Intent(context, LiveForegroundService::class.java)
            .putExtra(LiveForegroundService.EXTRA_AUDIO, audioEnabled)
            .putExtra(LiveForegroundService.EXTRA_PROJECTION_RESULT, resultCode)
            .putExtra(LiveForegroundService.EXTRA_PROJECTION_DATA, data)
        try {
            ContextCompat.startForegroundService(context, intent)
        } catch (_: Exception) {
            waitingForProjection = false
            fail("تعذر بدء خدمة جلسة جيمني لايف")
            return
        }
        message = "جاري تهيئة جلسة جيمني لايف…"
        addEvent("بدأت الخدمة الأمامية؛ لن يبدأ إرسال البيانات قبل setupComplete")
        notifyChanged()
    }

    /** Called only after the service has entered foreground mode. */
    fun startAfterForegroundService(resultCode: Int, data: Intent?) {
        if (!waitingForProjection) return
        if (resultCode != Activity.RESULT_OK || data == null || session != null) {
            waitingForProjection = false
            fail("انتهت موافقة التقاط الشاشة أو لم تصل بياناتها؛ أعد المحاولة لمنح موافقة جديدة")
            return
        }
        waitingForProjection = false
        startLiveSession(resultCode, data)
        returnToHomeAfterStart()
    }

    fun startAfterAccessibilityForegroundService() {
        if (!waitingForProjection || Build.VERSION.SDK_INT < Build.VERSION_CODES.R || session != null) return
        waitingForProjection = false
        startLiveSession(null, null)
        returnToHomeAfterStart()
    }

    private fun returnToHomeAfterStart() {
        val activity = pendingHomeActivity?.get()
        pendingHomeActivity = null
        val leave = {
            val movedToBack = runCatching { activity?.moveTaskToBack(true) == true }.getOrDefault(false)
            if (!movedToBack) {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) leave() else mainHandler.post(leave)
    }

    private fun startLiveSession(resultCode: Int?, data: Intent?) {
        val key = apiKeyValue ?: return fail("مفتاح Gemini Live المستقل غير موجود")
        val adapter = LiveAccessibilityAdapter(context)
        liveAccessibilityAdapter = adapter
        val liveSession = LiveSession(
            context = context,
            apiKey = key,
            model = model,
            audioEnabled = audioEnabled,
            thinkingLevel = thinkingLevel,
            inactivityTimeoutMs = inactivityMs,
            screenCaptureFactory = {
                LiveScreenCapture(
                    context = context,
                    resultCode = resultCode,
                    data = data,
                    onFrame = { frame, _ -> session?.sendScreenJpeg(frame) },
                    onStopped = { session?.stop() },
                    uiTreeProvider = { adapter.lastSnapshot() ?: adapter.snapshot() },
                    setOfMarkEnabled = { setOfMarkEnabled },
                    onDiagnostic = { detail -> if (!detail.startsWith("frame=")) addEvent(detail) },
                    onBeforeCapture = { LiveForegroundService.hideOverlayForCapture(context) },
                )
            },
            listener = this,
            onDiagnostic = ::addEvent,
            responseAudioMuted = uiPreferences.muteModelReply,
            outputGainPercent = (uiPreferences.responseGain * 100f).roundToInt(),
            preferClearSpeaker = uiPreferences.clearSpeaker,
            audioTrackUsage = if (uiPreferences.clearSpeaker) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA,
        )
        session = liveSession
        activeToolCalls.clear()
        completedToolCalls.clear()
        pendingToolCalls.clear()
        liveSession.setMuteMicrophoneDuringModelSpeech(echoMuteDuringModelSpeech)
        liveSession.start()
        message = "جاري الاتصال…"
        toolStatus = "لا توجد أداة قيد التنفيذ"
        notifyChanged()
    }

    fun onForegroundServiceFailed() {
        waitingForProjection = false
        fail("تعذر تشغيل خدمة التقاط الشاشة في المقدمة؛ تحقق من أذونات Android ثم أعد المحاولة")
    }

    fun onForegroundServiceDestroyed() {
        if (session != null || waitingForProjection) {
            waitingForProjection = false
            fail("أوقفت Android خدمة جلسة Live؛ أُغلقت الموارد بأمان")
        }
    }

    private fun execute(call: LiveProtocol.FunctionCall) {
        if (!activeToolCalls.containsKey(call.id) || completedToolCalls.contains(call.id)) return
        pendingToolCalls.remove(call.id)
        val actionLabel = actionLabel(call.name)
        LiveForegroundService.hidePopoverNow(context)
        toolStatus = "جارٍ تنفيذ $actionLabel…"
        LiveForegroundService.reportToolResult(context, toolStatus)
        notifyChanged()
        Thread({
            val startedAt = SystemClock.elapsedRealtime()
            liveAccessibilityAdapter?.onActionStart = { LiveForegroundService.hidePopoverNow(context) }
            val adapter = liveAccessibilityAdapter ?: LiveAccessibilityAdapter(context).also { liveAccessibilityAdapter = it }
            val canonicalName = LiveProtocol.canonicalToolName(call.name)
            val done = java.util.concurrent.CountDownLatch(1)
            val toolResult = java.util.concurrent.atomic.AtomicReference<JSONObject?>(null)
            Thread({
                toolResult.set(runCatching { adapter.execute(canonicalName, call.args) }
                    .getOrElse { JSONObject().put("ok", false).put("error", "tool_failed") }
                )
                done.countDown()
            }, "GeminiLiveToolWorker").start()
            val finished = try { done.await(TOOL_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) }
                catch (_: InterruptedException) { Thread.currentThread().interrupt(); false }
            val result = if (finished) (toolResult.get() ?: JSONObject().put("ok", false).put("error", "tool_failed"))
                else JSONObject().put("ok", false).put("error", "tool_timeout")
                    .put("hint", "توقفت الأداة بعد ${TOOL_TIMEOUT_MS}ms؛ أعد المحاولة بخطوة أصغر أو بأداة مختلفة، ولا تكرر نفس الخطوة")
            result.put("toolMs", (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L))
            result.put("timeoutMs", TOOL_TIMEOUT_MS)
            finishToolCall(call, result, actionLabel)
        }, "GeminiLiveAccessibilityAction").start()
    }

    private fun actionLabel(name: String): String = when (name) {
        "tap", "click" -> "نقر"
        "swipe", "drag" -> "سحب"
        "write", "type", "type_text" -> "كتابة نص"
        "back" -> "رجوع"
        "home" -> "الرئيسية"
        "open_app" -> "فتح تطبيق"
        "read", "read_screen" -> "قراءة عناصر الشاشة"
        "capture_screen", "screenshot" -> "التقاط الشاشة"
        else -> "أداة ${name.take(40)}"
    }

    private fun finishToolCall(call: LiveProtocol.FunctionCall, result: JSONObject, actionLabel: String = actionLabel(call.name)) {
        if (!completedToolCalls.add(call.id)) return
        activeToolCalls.remove(call.id)
        pendingToolCalls.remove(call.id)
        val response = ensureToolResponseEnvelope(result, LiveProtocol.canonicalToolName(call.name))
        val responseSent = session?.sendToolResponse(call, response) == true
        val ok = response.optBoolean("ok")
        val error = response.optString("reason").ifBlank { response.optString("error") }.ifBlank { "تعذر تنفيذ الإجراء" }.take(100)
        val px = response.optInt("xPx", -1)
        val py = response.optInt("yPx", -1)
        val canonical = LiveProtocol.canonicalToolName(call.name)
        val diagnosticAction = if (canonical == "click_node") "$actionLabel #${call.args.optString("id")}" else actionLabel
        val prefix = if (px >= 0 && py >= 0) "$diagnosticAction ($px, $py)" else diagnosticAction
        val summary = if (ok) "$prefix — نجح" else "$prefix — فشل: ${LiveAccessibilityActionRules.arabicErrorMessage(error)}"
        val nodes = response.optJSONObject("uiTree")?.optJSONArray("nodes")?.length() ?: 0
        val packageName = response.optString("packageName")
        val reportedMethod = response.optString("method")
        val diagnosticMethod = when {
            reportedMethod == "gesture" -> "gesture"
            canonical == "tap" -> "tap"
            else -> "node"
        }
        session?.requestScreenFrameAfterAction { frameMs, source ->
            addEvent(LiveDiagnostics.toolActionResult(
                actionLabel = diagnosticAction,
                method = diagnosticMethod,
                toolMs = response.optLong("toolMs", 0L),
                frameMs = frameMs,
                source = source,
                packageName = packageName,
                nodeCount = nodes,
                xPx = px.takeIf { it >= 0 },
                yPx = py.takeIf { it >= 0 },
                succeeded = ok,
                errorCode = error.takeUnless { ok },
                responseSent = responseSent,
            ))
        }
        LiveForegroundService.reportToolResult(context, summary)
        if (ok && canonical in setOf("tap", "click_node") && px >= 0 && py >= 0) {
            LiveForegroundService.showTapIndicator(context, px, py)
        }
        onMain {
            toolStatus = summary
            notifyChanged()
        }
    }

    private fun ensureToolResponseEnvelope(result: JSONObject, action: String): JSONObject {
        val snapshot = liveAccessibilityAdapter?.lastSnapshot() ?: liveAccessibilityAdapter?.snapshot()
        result.put("action", result.optString("action").ifBlank { action })
        if (!result.has("packageName")) result.put("packageName", snapshot?.packageName.orEmpty())
        if (!result.has("snapshotId")) result.put("snapshotId", snapshot?.snapshotId.orEmpty())
        if (result.optJSONObject("uiTree") == null) {
            result.put("uiTree", snapshot?.toJson() ?: JSONObject().put("snapshotId", "").put("packageName", "").put("nodes", org.json.JSONArray()))
        }
        if (result.has("error") && !result.has("reason")) result.put("reason", result.optString("error"))
        if (!result.has("ok")) result.put("ok", false)
        return result
    }

    fun rejectToolCall(call: LiveProtocol.FunctionCall) {
        finishToolCall(call, JSONObject().put("ok", false).put("error", "user_denied"))
    }

    fun toggleMicrophone(): Boolean {
        val muted = session?.toggleMicrophone() ?: false
        notifyChanged()
        return muted
    }

    fun stop() {
        waitingForProjection = false
        activeToolCalls.values.toList().forEach { call ->
            LiveForegroundService.cancelToolConfirmation(context, call.id)
            finishToolCall(call, JSONObject().put("ok", false).put("error", "cancelled"))
        }
        session?.stop()
        session = null
        pendingToolCalls.clear()
        deferredToolCalls.clear()
        toolsPaused = false
        pendingHomeActivity = null
        LiveRegistry.sessionActive.value = false
        context.stopService(Intent(context, LiveForegroundService::class.java))
        state = LiveSession.State.STOPPED
        message = "متوقف"
        toolStatus = "لا توجد أداة قيد التنفيذ"
        notifyChanged()
    }

    private fun fail(text: String) { reportError(text); notifyChanged() }

    override fun onState(state: LiveSession.State) = onMain {
        this.state = state
        LiveRegistry.sessionActive.value = state == LiveSession.State.ACTIVE
        LiveForegroundService.reportSessionState(context, state == LiveSession.State.ACTIVE)
        if (state == LiveSession.State.STOPPED) {
            activeToolCalls.values.toList().forEach { call ->
                LiveForegroundService.cancelToolConfirmation(context, call.id)
                finishToolCall(call, JSONObject().put("ok", false).put("error", "cancelled"))
            }
            session = null
            pendingToolCalls.clear()
            waitingForProjection = false
            if (diagnosticError == null) message = "متوقف"
            toolStatus = "لا توجد أداة قيد التنفيذ"
            context.stopService(Intent(context, LiveForegroundService::class.java))
        } else if (state == LiveSession.State.ACTIVE) message = "مباشر"
        else if (state == LiveSession.State.CONNECTING) message = "جارٍ الاتصال…"
        notifyChanged()
    }

    override fun onText(text: String) = onMain {
        lastReply = LiveAccessibilityActionRules.appendTranscript(lastReply, text)
        message = "وصل رد من Gemini"
        addEvent("وصل نص رد من Gemini")
        notifyChanged()
    }

    override fun onTurnComplete() = onMain {
        lastReply = ""
        lastInputTranscript = ""
    }

    override fun onInputText(text: String) = onMain {
        lastInputTranscript = LiveAccessibilityActionRules.appendTranscript(lastInputTranscript, text)
        when (LiveLocalCommandRules.parse(text)) {
            LiveLocalVoiceCommand.STOP -> {
                addEvent("أمر صوتي محلي: إيقاف الجلسة")
                stop()
                return@onMain
            }
            LiveLocalVoiceCommand.MUTE_RESPONSE -> {
                setResponseAudioMuted(true)
                addEvent("أمر صوتي محلي: كتم صوت الرد؛ الميكروفون مستمر")
                notifyChanged()
                return@onMain
            }
            LiveLocalVoiceCommand.BACK -> {
                addEvent("أمر صوتي محلي: رجوع")
                Thread({ runCatching { (liveAccessibilityAdapter ?: LiveAccessibilityAdapter(context).also { liveAccessibilityAdapter = it }).execute("back", JSONObject()) } }, "GeminiLiveLocalBack").start()
                notifyChanged()
                return@onMain
            }
            LiveLocalVoiceCommand.PAUSE_TOOLS -> {
                toolsPaused = true
                toolStatus = "الأدوات متوقفة مؤقتاً"
                LiveForegroundService.reportToolResult(context, toolStatus)
                addEvent("أمر صوتي محلي: إيقاف مؤقت لتنفيذ الأدوات")
                notifyChanged()
                return@onMain
            }
            LiveLocalVoiceCommand.NONE -> if (toolsPaused) resumeDeferredToolCalls()
        }
        notifyChanged()
    }

    private fun resumeDeferredToolCalls() {
        toolsPaused = false
        val queued = deferredToolCalls.toList()
        deferredToolCalls.clear()
        addEvent("استؤنف تنفيذ الأدوات بأمر المستخدم")
        queued.forEach(::routeToolCall)
    }

    override fun onToolCall(call: LiveProtocol.FunctionCall) = onMain {
        if (activeToolCalls.putIfAbsent(call.id, call) != null) return@onMain
        if (toolsPaused) {
            pendingToolCalls.add(call.id)
            deferredToolCalls.addLast(call)
            toolStatus = "الأدوات متوقفة مؤقتاً؛ بانتظار أمر جديد"
            LiveForegroundService.reportToolResult(context, toolStatus)
            notifyChanged()
            return@onMain
        }
        routeToolCall(call)
    }

    private fun routeToolCall(call: LiveProtocol.FunctionCall) {
        if (!activeToolCalls.containsKey(call.id) || completedToolCalls.contains(call.id)) return
        pendingToolCalls.add(call.id)
        val ask = ToolConfirmationPolicy.shouldAsk(askFirst, call.name)
        toolStatus = if (ask) "ينتظر تأكيدك: ${actionLabel(call.name)}" else "جارٍ تنفيذ ${actionLabel(call.name)}…"
        LiveForegroundService.reportToolResult(context, toolStatus)
        if (ask) {
            LiveForegroundService.requestToolConfirmation(context, call) { decision ->
                onMain {
                    if (!activeToolCalls.containsKey(call.id) || completedToolCalls.contains(call.id)) return@onMain
                    when (decision) {
                        "approved" -> execute(call)
                        "user_denied" -> finishToolCall(call, JSONObject().put("ok", false).put("error", "user_denied"))
                        else -> finishToolCall(call, JSONObject().put("ok", false).put("error", "cancelled"))
                    }
                }
            }
        } else execute(call)
        notifyChanged()
    }

    override fun onToolCallCancellation(ids: List<String>) = onMain {
        deferredToolCalls.removeIf { it.id in ids }
        val cancelledCalls = ids.mapNotNull { activeToolCalls[it] }
        cancelledCalls.forEach { call ->
            LiveForegroundService.cancelToolConfirmation(context, call.id)
            finishToolCall(call, JSONObject().put("ok", false).put("error", "cancelled"))
        }
        notifyChanged()
    }

    override fun onError(message: String) = onMain {
        val safeMessage = redact(message)
        when {
            safeMessage.contains("HTTP 401") || safeMessage.contains("HTTP 403") -> keyStatusText = "غير صالح (401/403)"
            safeMessage.contains("HTTP 429") -> keyStatusText = "تجاوز الحصة (429)"
            safeMessage.contains("WebSocket", ignoreCase = true) || safeMessage.contains("1007") || safeMessage.contains("setupComplete") ->
                keyStatusText = if (catalog.models.isNotEmpty()) "المفتاح صالح (HTTP) — فشل WebSocket" else "المفتاح محفوظ — فشل WebSocket"
        }
        stop()
        diagnosticError = safeMessage
        this.message = safeMessage
        addEvent(safeMessage)
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    companion object {
        const val REQUEST_AUDIO = 4801
        const val TOOL_TIMEOUT_MS = 25_000L
        val THINKING_LEVELS = setOf(LiveProtocol.THINKING_AUTO, "MINIMAL", "LOW", "MEDIUM", "HIGH")
        fun projectionIntent(context: Context): Intent = context.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent()
    }
}

/** Serializes key checks/catalog refreshes and exposes a cheap start-session guard. */
internal class LiveOperationGate {
    private val locked = java.util.concurrent.atomic.AtomicBoolean(false)
    fun tryLock(): Boolean = locked.compareAndSet(false, true)
    fun unlock() { locked.set(false) }
    fun isLocked(): Boolean = locked.get()
}
