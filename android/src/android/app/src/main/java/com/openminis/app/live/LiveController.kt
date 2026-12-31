package com.openminis.app.live

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.openminis.app.MinisApp
import com.openminis.app.accessibility.MinisAccessibilityService
import com.openminis.app.data.model.ProviderType
import org.json.JSONObject

class LiveController(private val context: Context) : LiveSession.Listener {
    var session: LiveSession? = null; private set
    var state: LiveSession.State = LiveSession.State.STOPPED; private set
    var message: String = ""; private set
    var audioEnabled: Boolean = false
    var onChanged: (() -> Unit)? = null
    var requestConfirmation: ((LiveProtocol.FunctionCall, () -> Unit) -> Unit)? = null
    private var waitingForProjection = false

    fun toggle(activity: Activity, requestProjection: () -> Unit) {
        if (session != null) { stop(); return }
        val key = findGeminiKey()
        if (key.isNullOrBlank()) return fail("أضف مفتاح Gemini API أولاً من إعدادات المزوّدين")
        if (audioEnabled && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return fail("يلزم السماح بالميكروفون لتشغيل الصوت")
        if (MinisAccessibilityService.getInstance() == null) { fail("فعّل خدمة إمكانية الوصول للتحكم بالأفعال"); activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); return }
        if (!Settings.canDrawOverlays(context)) { fail("اسمح بالظهور فوق التطبيقات لإظهار زر الإيقاف العائم"); activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)); return }
        waitingForProjection = true; message = "اسمح بالتقاط الشاشة للبدء"; onChanged?.invoke(); requestProjection()
    }
    fun startAfterProjection(resultCode: Int, data: Intent?) {
        if (!waitingForProjection || data == null) return fail("لم تتم الموافقة على التقاط الشاشة")
        waitingForProjection = false
        val key = findGeminiKey() ?: return fail("مفتاح Gemini API غير موجود")
        val capture = runCatching { LiveScreenCapture(context, resultCode, data) { frame, _ -> session?.sendScreenJpeg(frame) } }.getOrElse { return fail("تعذر بدء التقاط الشاشة") }
        ContextCompat.startForegroundService(context, Intent(context, LiveForegroundService::class.java).putExtra(LiveForegroundService.EXTRA_AUDIO, audioEnabled))
        session = LiveSession(context, key, audioEnabled = audioEnabled, screenCapture = capture, listener = this).also { it.start() }
        message = "جاري الاتصال…"; onChanged?.invoke()
    }
    private fun execute(call: LiveProtocol.FunctionCall) {
        val result = LiveAccessibilityAdapter(context).execute(call.name, call.args) { session?.requestScreenFrameAfterAction() }
        session?.sendToolResponse(call, result)
    }
    fun stop() { session?.stop(); session = null; context.stopService(Intent(context, LiveForegroundService::class.java)); state = LiveSession.State.STOPPED; onChanged?.invoke() }
    private fun fail(text: String) { message = text; onChanged?.invoke() }
    private fun findGeminiKey(): String? { val repo = (context.applicationContext as? MinisApp)?.providerRepository ?: return null; val instance = repo.instances.firstOrNull { it.providerType == ProviderType.gemini && it.isEnabled && it.credentialType.name == "apiKey" }; return instance?.let { repo.loadApiKey(it.id) } }
    override fun onState(state: LiveSession.State) { this.state = state; message = if (state == LiveSession.State.ACTIVE) "مباشر" else state.name; onChanged?.invoke() }
    override fun onText(text: String) { message = text.take(120); onChanged?.invoke() }
    override fun onToolCall(call: LiveProtocol.FunctionCall) {
        if (ConfirmationGate().requiresConfirmation(call.name)) { requestConfirmation?.invoke(call) { execute(call) } ?: session?.sendToolResponse(call, JSONObject().put("ok", false).put("error", "confirmation_required")) } else execute(call)
    }
    override fun onError(message: String) { fail(message); stop() }
    companion object { const val REQUEST_AUDIO = 4801; fun projectionIntent(context: Context): Intent = context.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent() }
}
