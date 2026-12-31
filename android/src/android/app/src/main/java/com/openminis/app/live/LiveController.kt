package com.openminis.app.live

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LiveController(
    private val context: Context,
    private val modelRepository: GeminiModelRepository = GeminiModelRepository(),
    private val connectionTester: LiveConnectionTester = LiveConnectionTester(),
) : LiveSession.Listener {
    private val settings = LiveSettingsStore(context)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingToolCalls = mutableSetOf<String>()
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
    var thinkingLevel: String = "MINIMAL"
    var inactivityMs: Long = LiveProtocol.INACTIVITY_TIMEOUT_MS
    var askFirst: Boolean = true
    var catalog: GeminiModelCatalog = GeminiModelCatalog(emptyList()); private set
    var catalogStatus: String = "لم تُحدّث قائمة النماذج"; private set
    var keyStatusText: String = "جارٍ تحميل حالة التخزين…"; private set
    var keyActionLoading: Boolean = false; private set
    var loadingModels: Boolean = false; private set
    var checkingConnection: Boolean = false; private set
    var diagnosticError: String? = null; private set
    var onChanged: (() -> Unit)? = null
    var requestConfirmation: ((LiveProtocol.FunctionCall, () -> Unit) -> Unit)? = null
    var onToolCallsCancelled: ((List<String>) -> Unit)? = null
    private var waitingForProjection = false

    suspend fun loadSettings() {
        if (initialized) return
        val snapshot = withContext(Dispatchers.IO) { settings.snapshot() }
        storeAvailable = snapshot.available
        apiKeyValue = snapshot.apiKey
        model = snapshot.model.ifBlank { LiveProtocol.MODEL }
        thinkingLevel = snapshot.thinkingLevel.uppercase().takeIf { it in THINKING_LEVELS } ?: "MINIMAL"
        inactivityMs = snapshot.inactivityMs.coerceIn(30_000L, 600_000L)
        askFirst = snapshot.askFirst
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

    fun hasIndependentKey(): Boolean = storeAvailable && !apiKeyValue.isNullOrBlank()
    fun keyStatus(): String = keyStatusText
    fun events(): List<String> = synchronized(eventsLock) { mutableEvents.toList() }
    fun diagnosticsText(): String = events().joinToString("\n")

    suspend fun saveIndependentKey(value: String): Boolean {
        if (value.isBlank()) return false
        keyActionLoading = true
        diagnosticError = null
        keyStatusText = "جارٍ حفظ المفتاح مشفّراً…"
        notifyChanged()
        val saved = withContext(Dispatchers.IO) { settings.saveApiKey(value.trim()) }
        keyActionLoading = false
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
        refreshModels()
        return true
    }

    suspend fun clearIndependentKey(): Boolean {
        keyActionLoading = true
        notifyChanged()
        val cleared = withContext(Dispatchers.IO) { settings.clearApiKey() }
        keyActionLoading = false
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
    }

    suspend fun persistSettings() {
        val selectedModel = model.trim().ifBlank { LiveProtocol.MODEL }
        val selectedThinking = thinkingLevel.uppercase().takeIf { it in THINKING_LEVELS } ?: "MINIMAL"
        val timeout = inactivityMs.coerceIn(30_000L, 600_000L)
        val confirmation = askFirst
        withContext(Dispatchers.IO) {
            settings.saveModel(selectedModel)
            settings.saveThinkingLevel(selectedThinking)
            settings.saveInactivityMs(timeout)
            settings.saveAskFirst(confirmation)
        }
    }

    suspend fun refreshModels() {
        val key = apiKeyValue
        if (key.isNullOrBlank()) {
            catalogStatus = "أضف مفتاح Gemini أولاً"
            notifyChanged()
            return
        }
        if (loadingModels) return
        loadingModels = true
        diagnosticError = null
        catalogStatus = "جارٍ الجلب…"
        addEvent("بدء GET /v1beta/models عبر x-goog-api-key")
        notifyChanged()
        try {
            val fresh = modelRepository.fetch(key)
            withContext(Dispatchers.IO) { settings.saveCatalog(key, fresh) }
            catalog = fresh
            keyStatusText = "صالح ومرتبط"
            catalogStatus = buildString {
                append("${fresh.models.size} نموذج متاح — ${fresh.liveModels.size} يدعم Live")
                if (fresh.truncatedAtPageLimit) append(" (توقف الجلب عند الحد الآمن: 10 صفحات)")
            }
            selectDefaultIfNeeded()
            withContext(Dispatchers.IO) { settings.saveModel(model) }
            addEvent("نجح جلب النماذج وتصنيفها: ${fresh.liveModels.size} Live، ${fresh.transcriptionModels.size} تفريغ، ${fresh.restModels.size} REST")
        } catch (failure: ModelApiException) {
            applyHttpFailure(failure.httpStatus, failure.safeMessage)
        } catch (_: Exception) {
            catalogStatus = "تعذر جلب النماذج؛ تحقق من الشبكة ثم أعد المحاولة"
            if (keyStatusText != "غير صالح (401/403)" && keyStatusText != "تجاوز الحصة (429)") keyStatusText = "محفوظ (لم يُفحص)"
            reportError(catalogStatus)
        } finally {
            loadingModels = false
            notifyChanged()
        }
    }

    suspend fun checkKeyAndConnection() {
        if (checkingConnection) return
        val key = apiKeyValue
        if (key.isNullOrBlank()) {
            reportError("أضف مفتاح Gemini أولاً")
            return
        }
        checkingConnection = true
        diagnosticError = null
        addEvent("بدء فحص المفتاح: قائمة النماذج ثم WebSocket setupComplete")
        notifyChanged()
        try {
            val fresh = modelRepository.fetch(key)
            catalog = fresh
            withContext(Dispatchers.IO) { settings.saveCatalog(key, fresh) }
            selectDefaultIfNeeded()
            val selectedId = model.removePrefix("models/")
            val knownModel = fresh.models.firstOrNull { it.id == selectedId }
            if ((knownModel != null && knownModel.compatibility != GeminiLiveModel.Compatibility.BIDI_LIVE) ||
                (!isManualModel && fresh.liveModels.none { it.id == selectedId })) {
                val explanation = "النموذج المحدد لا يدعم BidiGenerateContent؛ اختر نموذج Live متوافقاً"
                keyStatusText = "صالح للمفتاح؛ النموذج غير متوافق"
                reportError(explanation)
                return
            }
            addEvent("نجح فحص HTTP؛ بدء اتصال WebSocket سريع بلا مدخلات")
            val result = connectionTester.test(key, model)
            if (result.success) {
                keyStatusText = "صالح ومرتبط"
                message = result.safeMessage
                addEvent("نجح WebSocket واستُلم setupComplete؛ أُغلق الاتصال نظيفاً")
            } else {
                applyHttpFailure(result.code, result.safeMessage)
            }
            if (!result.success) diagnosticError = result.safeMessage
        } catch (failure: ModelApiException) {
            applyHttpFailure(failure.httpStatus, failure.safeMessage)
        } catch (_: Exception) {
            keyStatusText = "محفوظ (لم يُفحص)"
            reportError("تعذر إكمال فحص المفتاح والاتصال")
        } finally {
            checkingConnection = false
            notifyChanged()
        }
    }

    private fun selectDefaultIfNeeded() {
        val valid = catalog.liveModels.any { it.id == model.removePrefix("models/") }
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
        message = if (manual && catalog.liveModels.none { it.id == model }) "نموذج يدوي تجريبي؛ توافق Bidi غير متحقق" else ""
        notifyChanged()
    }

    private fun addEvent(detail: String) {
        val safe = redact(detail)
        val time = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())
        synchronized(eventsLock) {
            mutableEvents.addLast("$time · $safe")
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
        return safe.take(240)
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
        if (!hasIndependentKey()) return fail("أضف مفتاح Gemini Live المستقل أولاً")
        val selectedId = model.removePrefix("models/")
        val knownModel = catalog.models.firstOrNull { it.id == selectedId }
        if ((knownModel != null && knownModel.compatibility != GeminiLiveModel.Compatibility.BIDI_LIVE) ||
            (!isManualModel && catalog.models.isNotEmpty() && catalog.liveModels.none { it.id == selectedId })) {
            return fail("النموذج المحدد لا يدعم BidiGenerateContent؛ اختر نموذج Live متوافقاً")
        }
        if (audioEnabled && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return fail("يلزم السماح بالميكروفون لتشغيل الصوت")
        if (com.openminis.app.accessibility.MinisAccessibilityService.getInstance() == null) { fail("فعّل خدمة إمكانية الوصول للتحكم بالأفعال"); activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); return }
        if (!Settings.canDrawOverlays(context)) { fail("اسمح بالظهور فوق التطبيقات لإظهار زر الإيقاف العائم"); activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)); return }
        waitingForProjection = true
        message = "اسمح بالتقاط الشاشة للبدء"
        addEvent("طلب موافقة MediaProjection جديدة لهذه الجلسة")
        notifyChanged()
        requestProjection()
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
        val key = apiKeyValue ?: return fail("مفتاح Gemini Live المستقل غير موجود")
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
                )
            },
            listener = this,
            onDiagnostic = ::addEvent,
        )
        session = liveSession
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
        if (!pendingToolCalls.remove(call.id)) return
        toolStatus = "جارٍ تنفيذ ${call.name}…"
        notifyChanged()
        val result = runCatching {
            LiveAccessibilityAdapter(context).execute(call.name, call.args) { session?.requestScreenFrameAfterAction() }
        }.getOrElse { JSONObject().put("ok", false).put("error", "tool_failed") }
        session?.sendToolResponse(call, result)
        toolStatus = if (result.optBoolean("ok")) "اكتمل ${call.name}" else "تعذر تنفيذ ${call.name}"
        notifyChanged()
    }

    fun rejectToolCall(call: LiveProtocol.FunctionCall) {
        if (!pendingToolCalls.remove(call.id)) return
        session?.sendToolResponse(call, JSONObject().put("ok", false).put("error", "user_denied"))
        toolStatus = "رفض المستخدم ${call.name}"
        notifyChanged()
    }

    fun toggleMicrophone(): Boolean {
        val muted = session?.toggleMicrophone() ?: false
        notifyChanged()
        return muted
    }

    fun stop() {
        waitingForProjection = false
        session?.stop()
        session = null
        pendingToolCalls.clear()
        context.stopService(Intent(context, LiveForegroundService::class.java))
        state = LiveSession.State.STOPPED
        message = "متوقف"
        toolStatus = "لا توجد أداة قيد التنفيذ"
        notifyChanged()
    }

    private fun fail(text: String) { reportError(text); notifyChanged() }

    override fun onState(state: LiveSession.State) = onMain {
        this.state = state
        if (state == LiveSession.State.STOPPED) {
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
        lastReply = text.takeLast(1000)
        message = "وصل رد من Gemini"
        addEvent("وصل نص رد من Gemini")
        notifyChanged()
    }

    override fun onInputText(text: String) = onMain {
        lastInputTranscript = text.takeLast(500)
        notifyChanged()
    }

    override fun onToolCall(call: LiveProtocol.FunctionCall) = onMain {
        if (!pendingToolCalls.add(call.id)) return@onMain
        toolStatus = if (askFirst && ConfirmationGate().requiresConfirmation(call.name)) "ينتظر تأكيدك: ${call.name}" else "جارٍ تنفيذ ${call.name}…"
        addEvent("طلب أداة ${call.name.take(40)}")
        if (askFirst && ConfirmationGate().requiresConfirmation(call.name)) {
            requestConfirmation?.invoke(call) { execute(call) }
                ?: rejectToolCall(call)
        } else execute(call)
        notifyChanged()
    }

    override fun onToolCallCancellation(ids: List<String>) = onMain {
        val cancelled = ids.filter { pendingToolCalls.remove(it) }
        if (cancelled.isNotEmpty()) {
            toolStatus = "ألغى Gemini ${cancelled.size} طلب أداة؛ لم يُرسل إلغاء عكسي"
            onToolCallsCancelled?.invoke(cancelled)
        }
        notifyChanged()
    }

    override fun onError(message: String) = onMain {
        val safeMessage = redact(message)
        when {
            safeMessage.contains("HTTP 401") || safeMessage.contains("HTTP 403") -> keyStatusText = "غير صالح (401/403)"
            safeMessage.contains("HTTP 429") -> keyStatusText = "تجاوز الحصة (429)"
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
        val THINKING_LEVELS = setOf("MINIMAL", "LOW", "MEDIUM", "HIGH")
        fun projectionIntent(context: Context): Intent = context.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent()
    }
}
