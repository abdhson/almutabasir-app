package com.openminis.app.live

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import org.json.JSONObject

class LiveController(private val context: Context) : LiveSession.Listener {
    private val settings = LiveSettingsStore(context)
    private val pendingToolCalls = mutableSetOf<String>()
    var session: LiveSession? = null; private set
    var state: LiveSession.State = LiveSession.State.STOPPED; private set
    var message: String = ""; private set
    var audioEnabled: Boolean = false
    var model: String = settings.model()
    var thinkingLevel: String = settings.thinkingLevel()
    var inactivityMs: Long = settings.inactivityMs()
    var askFirst: Boolean = settings.askFirst()
    var onChanged: (() -> Unit)? = null
    var requestConfirmation: ((LiveProtocol.FunctionCall, () -> Unit) -> Unit)? = null
    var onToolCallsCancelled: ((List<String>) -> Unit)? = null
    private var waitingForProjection = false

    fun hasIndependentKey(): Boolean = settings.isAvailable() && !settings.apiKey().isNullOrBlank()
    fun keyStatus(): String = when {
        !settings.isAvailable() -> "التخزين المشفّر غير متاح على هذا الجهاز"
        hasIndependentKey() -> "محفوظ ومشفّر"
        else -> "غير مضاف"
    }
    fun saveIndependentKey(value: String): Boolean {
        val saved = value.isNotBlank() && settings.saveApiKey(value)
        if (!saved) fail("تعذر حفظ المفتاح في التخزين المشفّر؛ لم يُحفظ كنص عادي")
        return saved
    }
    fun clearIndependentKey(): Boolean {
        val cleared = settings.clearApiKey()
        if (!cleared) fail("تعذر مسح المفتاح من التخزين المشفّر")
        return cleared
    }
    fun persistSettings() {
        settings.saveModel(model)
        settings.saveThinkingLevel(thinkingLevel)
        settings.saveInactivityMs(inactivityMs)
        settings.saveAskFirst(askFirst)
    }

    fun toggle(activity: Activity, requestProjection: () -> Unit) {
        if (session != null) { stop(); return }
        val key = settings.apiKey()
        if (key.isNullOrBlank()) return fail("أضف مفتاح Gemini Live المستقل أولاً")
        if (audioEnabled && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return fail("يلزم السماح بالميكروفون لتشغيل الصوت")
        if (com.openminis.app.accessibility.MinisAccessibilityService.getInstance() == null) { fail("فعّل خدمة إمكانية الوصول للتحكم بالأفعال"); activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); return }
        if (!Settings.canDrawOverlays(context)) { fail("اسمح بالظهور فوق التطبيقات لإظهار زر الإيقاف العائم"); activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)); return }
        waitingForProjection = true; message = "اسمح بالتقاط الشاشة للبدء"; onChanged?.invoke(); requestProjection()
    }

    fun startAfterProjection(resultCode: Int, data: Intent?) {
        if (!waitingForProjection || resultCode != Activity.RESULT_OK || data == null) {
            waitingForProjection = false
            return fail("لم تتم الموافقة على التقاط الشاشة")
        }
        if (settings.apiKey().isNullOrBlank()) {
            waitingForProjection = false
            return fail("مفتاح Gemini Live المستقل غير موجود")
        }
        persistSettings()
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
        onChanged?.invoke()
    }

    /** Called only after the service has entered foreground mode. */
    fun startAfterForegroundService(resultCode: Int, data: Intent?) {
        if (!waitingForProjection || resultCode != Activity.RESULT_OK || data == null || session != null) return
        waitingForProjection = false
        val key = settings.apiKey() ?: return fail("مفتاح Gemini Live المستقل غير موجود")
        val capture = runCatching {
            LiveScreenCapture(context, resultCode, data) { frame, _ -> session?.sendScreenJpeg(frame) }
        }.getOrElse {
            context.stopService(Intent(context, LiveForegroundService::class.java))
            return fail("تعذر بدء التقاط الشاشة")
        }
        val liveSession = LiveSession(
            context = context,
            apiKey = key,
            model = model,
            audioEnabled = audioEnabled,
            thinkingLevel = thinkingLevel,
            inactivityTimeoutMs = inactivityMs,
            screenCapture = capture,
            listener = this,
        )
        session = liveSession
        liveSession.start()
        message = "جاري الاتصال…"
        onChanged?.invoke()
    }

    private fun execute(call: LiveProtocol.FunctionCall) {
        if (!pendingToolCalls.remove(call.id)) return
        val result = LiveAccessibilityAdapter(context).execute(call.name, call.args) { session?.requestScreenFrameAfterAction() }
        session?.sendToolResponse(call, result)
    }

    fun rejectToolCall(call: LiveProtocol.FunctionCall) {
        if (!pendingToolCalls.remove(call.id)) return
        session?.sendToolResponse(call, JSONObject().put("ok", false).put("error", "user_denied"))
    }

    fun toggleMicrophone(): Boolean {
        val muted = session?.toggleMicrophone() ?: false
        onChanged?.invoke()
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
        onChanged?.invoke()
    }
    private fun fail(text: String) { message = text; onChanged?.invoke() }
    override fun onState(state: LiveSession.State) {
        this.state = state
        if (state == LiveSession.State.STOPPED) {
            session = null
            pendingToolCalls.clear()
            waitingForProjection = false
            message = "متوقف"
            context.stopService(Intent(context, LiveForegroundService::class.java))
        } else message = if (state == LiveSession.State.ACTIVE) "مباشر" else state.name
        onChanged?.invoke()
    }
    override fun onText(text: String) { message = text.take(120); onChanged?.invoke() }
    override fun onToolCall(call: LiveProtocol.FunctionCall) {
        if (!pendingToolCalls.add(call.id)) return
        if (askFirst && ConfirmationGate().requiresConfirmation(call.name)) {
            requestConfirmation?.invoke(call) { execute(call) }
                ?: rejectToolCall(call)
        } else execute(call)
    }
    override fun onToolCallCancellation(ids: List<String>) {
        val cancelled = ids.filter { pendingToolCalls.remove(it) }
        if (cancelled.isNotEmpty()) onToolCallsCancelled?.invoke(cancelled)
    }
    override fun onError(message: String) { stop(); fail(message) }

    companion object {
        const val REQUEST_AUDIO = 4801
        fun projectionIntent(context: Context): Intent = context.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent()
    }
}
