package com.openminis.app.live

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
    var onChanged: (() -> Unit)? = null

    fun toggle(activity: Activity) {
        if (session != null) { stop(); return }
        val key = findGeminiKey()
        if (key.isNullOrBlank()) { message = "أضف مفتاح Gemini API أولاً من إعدادات المزوّدين"; onChanged?.invoke(); return }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            message = "يلزم السماح بالميكروفون لتشغيل جيمني لايف"; activity.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_AUDIO); return
        }
        if (!accessibilityEnabled()) { message = "فعّل خدمة إمكانية الوصول للتحكم بالأفعال"; activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); onChanged?.invoke(); return }
        if (!Settings.canDrawOverlays(context)) { message = "اسمح بالظهور فوق التطبيقات لإظهار زر الإيقاف العائم"; activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)); onChanged?.invoke(); return }
        context.startService(Intent(context, LiveForegroundService::class.java))
        session = LiveSession(key, listener = this).also { it.start() }
        message = "جاري الاتصال…"; onChanged?.invoke()
    }

    fun stop() { session?.stop(); session = null; context.stopService(Intent(context, LiveForegroundService::class.java)); state = LiveSession.State.STOPPED; onChanged?.invoke() }
    private fun findGeminiKey(): String? {
        val repo = (context.applicationContext as? MinisApp)?.providerRepository ?: return null
        val instance = repo.instances.firstOrNull { it.providerType == ProviderType.gemini && it.isEnabled && it.credentialType.name == "apiKey" }
        return instance?.let { repo.loadApiKey(it.id) }
    }
    private fun accessibilityEnabled(): Boolean = MinisAccessibilityService.getInstance() != null
    override fun onState(state: LiveSession.State) { this.state = state; message = if (state == LiveSession.State.ACTIVE) "مباشر" else state.name; onChanged?.invoke() }
    override fun onText(text: String) { message = text.take(120); onChanged?.invoke() }
    override fun onToolCall(call: LiveProtocol.FunctionCall) {
        // The adapter is deliberately conservative: tool execution is routed back through the existing service only after UI confirmation.
        if (ConfirmationGate().requiresConfirmation(call.name)) { message = "يتطلب هذا الفعل تأكيدك أولاً"; onChanged?.invoke(); return }
        session?.sendToolResponse(call, JSONObject().put("error", "الأداة غير مفعلة في هذه النسخة"))
    }
    override fun onError(message: String) { this.message = message; stop() }
    companion object { const val REQUEST_AUDIO = 4801 }
}
