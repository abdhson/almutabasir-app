package com.openminis.app.live

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.openminis.app.MainActivity
import java.lang.ref.WeakReference
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

class LiveForegroundService : Service() {
    private var controls: LinearLayout? = null
    private var statusCapsule: LinearLayout? = null
    private var windowManager: WindowManager? = null
    private var controlsParams: WindowManager.LayoutParams? = null
    private var statusParams: WindowManager.LayoutParams? = null
    private var statusText: TextView? = null
    private var resultText: TextView? = null
    private var muteButton: TextView? = null
    private var foregroundStarted = false
    private var sessionReady = false
    private var appForeground = true
    private var notification: android.app.Notification? = null
    private val pendingConfirmations = mutableMapOf<String, PendingConfirmation>()
    private val mainHandler = Handler(Looper.getMainLooper())

    private data class PendingConfirmation(
        val id: String,
        val manager: WindowManager,
        val view: View,
        val callback: (String) -> Unit,
        val timeout: Runnable,
        var resolved: Boolean = false,
    )

    override fun onCreate() {
        super.onCreate()
        synchronized(companionLock) { activeService = WeakReference(this) }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Gemini Live", NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                LiveRegistry.controller?.stop()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SESSION_STATE -> {
                sessionReady = intent.getBooleanExtra(EXTRA_SESSION_ACTIVE, false)
                updateFloatingVisibility()
                updateNotification()
                return START_NOT_STICKY
            }
            ACTION_APP_VISIBILITY -> {
                appForeground = intent.getBooleanExtra(EXTRA_APP_FOREGROUND, true)
                updateFloatingVisibility()
                return START_NOT_STICKY
            }
            ACTION_TOOL_RESULT -> {
                latestToolResult = sanitizeSafeStatus(intent.getStringExtra(EXTRA_TOOL_RESULT).orEmpty())
                resultText?.text = latestToolResult
                return START_NOT_STICKY
            }
        }

        val stop = PendingIntent.getService(
            this, 2, Intent(this, LiveForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = PendingIntent.getActivity(
            this, 3, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val connectingNotification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("جيمني لايف")
            .setContentText("جارٍ الاتصال…")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "إيقاف", stop)
            .build()
        notification = connectingNotification
        foregroundStarted = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val types = (if (intent?.hasExtra(EXTRA_PROJECTION_RESULT) == true) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0) or
                    if (intent?.getBooleanExtra(EXTRA_AUDIO, false) == true) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
                startForeground(ID, connectingNotification, types)
            } else startForeground(ID, connectingNotification)
        }.isSuccess
        if (!foregroundStarted) {
            LiveRegistry.controller?.onForegroundServiceFailed()
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.hasExtra(EXTRA_PROJECTION_RESULT) == true) {
            val resultCode = intent.getIntExtra(EXTRA_PROJECTION_RESULT, 0)
            val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(EXTRA_PROJECTION_DATA)
            }
            // Controller constructs LiveSession only after this service has entered foreground.
            LiveRegistry.controller?.startAfterForegroundService(resultCode, resultData)
        } else {
            LiveRegistry.controller?.startAfterAccessibilityForegroundService()
        }
        return START_NOT_STICKY
    }

    private fun updateNotification() {
        if (!foregroundStarted) return
        val current = notification ?: return
        val text = if (sessionReady) "جلسة Live جاهزة" else "جارٍ الاتصال؛ بانتظار تهيئة Gemini…"
        val updated = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("جيمني لايف")
            .setContentText(text)
            .setContentIntent(current.contentIntent)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "إيقاف", current.actions.firstOrNull()?.actionIntent)
            .build()
        notification = updated
        getSystemService(NotificationManager::class.java).notify(ID, updated)
    }

    private fun updateFloatingVisibility() {
        if (sessionReady && !appForeground && Settings.canDrawOverlays(this)) showFloatingControls() else hideFloatingControls()
    }

    private fun showFloatingControls() {
        if (controls != null || !Settings.canDrawOverlays(this)) return
        val density = resources.displayMetrics.density
        val manager = getSystemService(WindowManager::class.java)
        windowManager = manager
        val (screenWidth, screenHeight, safeLeft, safeTop, safeRight, safeBottom) = safeDisplayBounds(manager)
        val gap = (6 * density).roundToInt()

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((5 * density).roundToInt(), (5 * density).roundToInt(), (6 * density).roundToInt(), (5 * density).roundToInt())
            background = capsuleBackground(density, Color.rgb(23, 35, 59), Color.rgb(255, 197, 66))
        }
        val handle = TextView(this).apply {
            text = "⠿"
            textSize = 18f
            setTextColor(Color.rgb(207, 216, 230))
            gravity = Gravity.CENTER
            contentDescription = "اسحب لتحريك عناصر Live"
            setPadding((3 * density).roundToInt(), 0, (5 * density).roundToInt(), 0)
        }
        val mute = TextView(this).apply {
            text = "كتم"
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding((8 * density).roundToInt(), (8 * density).roundToInt(), (8 * density).roundToInt(), (8 * density).roundToInt())
            contentDescription = "كتم الميكروفون"
        }
        val stop = TextView(this).apply {
            text = "إيقاف"
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding((10 * density).roundToInt(), (8 * density).roundToInt(), (10 * density).roundToInt(), (8 * density).roundToInt())
            background = GradientDrawable().apply { cornerRadius = 22 * density; setColor(Color.rgb(161, 45, 45)) }
            setOnClickListener { LiveRegistry.controller?.stop(); stopSelf() }
        }
        mute.setOnClickListener {
            val isMuted = LiveRegistry.controller?.toggleMicrophone() ?: false
            mute.text = if (isMuted) "تشغيل" else "كتم"
            mute.contentDescription = if (isMuted) "تشغيل الميكروفون" else "كتم الميكروفون"
        }
        panel.addView(handle)
        panel.addView(mute)
        panel.addView(stop)

        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((10 * density).roundToInt(), (5 * density).roundToInt(), (10 * density).roundToInt(), (5 * density).roundToInt())
            background = capsuleBackground(density, Color.rgb(23, 35, 59), Color.rgb(255, 197, 66))
        }
        val live = TextView(this).apply {
            text = "● مباشر"
            textSize = 13f
            setTextColor(Color.rgb(255, 207, 93))
            gravity = Gravity.CENTER_VERTICAL
        }
        val lastResult = TextView(this).apply {
            text = latestToolResult
            textSize = 11f
            setTextColor(Color.rgb(220, 226, 237))
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        info.addView(live)
        info.addView(lastResult)

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else WindowManager.LayoutParams.TYPE_PHONE
        val controlWindow = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.RIGHT
            x = safeRight + (8 * density).roundToInt()
            y = safeTop + (8 * density).roundToInt()
        }
        val infoWindow = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.RIGHT
            x = controlWindow.x + (150 * density).roundToInt() + gap
            y = controlWindow.y
        }

        controls = panel
        statusCapsule = info
        controlsParams = controlWindow
        statusParams = infoWindow
        statusText = live
        resultText = lastResult
        muteButton = mute
        installDrag(handle, panel, info, controlWindow, infoWindow, screenWidth, screenHeight, safeLeft, safeTop, safeRight, safeBottom, gap)
        try {
            manager.addView(info, infoWindow)
            manager.addView(panel, controlWindow)
            panel.post { positionStatusCapsule() }
        } catch (_: Throwable) {
            runCatching { manager.removeView(info) }
            runCatching { manager.removeView(panel) }
            clearFloatingReferences()
        }
    }

    private fun capsuleBackground(density: Float, fill: Int, stroke: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 24 * density
        setColor(fill)
        setStroke((1 * density).roundToInt(), stroke)
    }

    private fun safeDisplayBounds(manager: WindowManager): DisplayBounds {
        val density = resources.displayMetrics.density
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = manager.currentWindowMetrics
            val insetTypes = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            val insets = metrics.windowInsets.getInsets(insetTypes)
            return DisplayBounds(metrics.bounds.width(), metrics.bounds.height(), insets.left, insets.top, insets.right, insets.bottom)
        }
        val statusId = resources.getIdentifier("status_bar_height", "dimen", "android")
        val navId = resources.getIdentifier("navigation_bar_height", "dimen", "android")
        val top = if (statusId != 0) resources.getDimensionPixelSize(statusId) else 0
        val bottom = if (navId != 0) resources.getDimensionPixelSize(navId) else 0
        return DisplayBounds(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels, 0, top, 0, bottom)
    }

    private data class DisplayBounds(
        val width: Int,
        val height: Int,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
    )

    private fun installDrag(
        handle: View,
        panel: LinearLayout,
        info: LinearLayout,
        panelParams: WindowManager.LayoutParams,
        infoParams: WindowManager.LayoutParams,
        screenWidth: Int,
        screenHeight: Int,
        safeLeft: Int,
        safeTop: Int,
        safeRight: Int,
        safeBottom: Int,
        gap: Int,
    ) {
        var downX = 0f
        var downY = 0f
        var originX = 0
        var originY = 0
        var moved = false
        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    originX = panelParams.x
                    originY = panelParams.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (abs(dx) > 6f || abs(dy) > 6f) moved = true
                    if (moved) {
                        val totalWidth = panel.width + info.width + gap
                        val maxX = (screenWidth - safeLeft - safeRight - totalWidth).coerceAtLeast(0) + safeRight
                        panelParams.x = (originX - dx).roundToInt().coerceIn(safeRight, maxX)
                        val maxY = (screenHeight - safeBottom - panel.height).coerceAtLeast(safeTop)
                        panelParams.y = (originY + dy).roundToInt().coerceIn(safeTop, maxY)
                        infoParams.y = panelParams.y
                        positionStatusCapsule()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                else -> true
            }
        }
    }

    private fun positionStatusCapsule() {
        val manager = windowManager ?: return
        val panel = controls ?: return
        val info = statusCapsule ?: return
        val panelWindow = controlsParams ?: return
        val infoWindow = statusParams ?: return
        val density = resources.displayMetrics.density
        infoWindow.x = panelWindow.x + panel.width + (6 * density).roundToInt()
        infoWindow.y = panelWindow.y
        runCatching { manager.updateViewLayout(panel, panelWindow) }
        runCatching { manager.updateViewLayout(info, infoWindow) }
    }

    private fun hideFloatingControls() {
        statusCapsule?.let { view -> runCatching { windowManager?.removeView(view) } }
        controls?.let { view -> runCatching { windowManager?.removeView(view) } }
        clearFloatingReferences()
    }

    private fun clearFloatingReferences() {
        controls = null
        statusCapsule = null
        controlsParams = null
        statusParams = null
        statusText = null
        resultText = null
        muteButton = null
    }

    private fun showToolConfirmation(call: LiveProtocol.FunctionCall, callback: (String) -> Unit) {
        if (!Settings.canDrawOverlays(this) || call.id.isBlank()) {
            callback(RESULT_CANCELLED)
            return
        }
        if (pendingConfirmations.isNotEmpty() || pendingConfirmations.containsKey(call.id)) {
            callback(RESULT_CANCELLED)
            return
        }
        val manager = getSystemService(WindowManager::class.java)
        val density = resources.displayMetrics.density
        val title = when (call.name) {
            "tap" -> "النقر على الشاشة"
            "swipe" -> "السحب على الشاشة"
            "write", "type_text" -> "كتابة نص"
            "back" -> "الرجوع"
            "home" -> "الانتقال إلى الشاشة الرئيسية"
            "open_app" -> "فتح تطبيق"
            else -> "تنفيذ إجراء"
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * density).roundToInt(), (16 * density).roundToInt(), (20 * density).roundToInt(), (14 * density).roundToInt())
            background = capsuleBackground(density, Color.rgb(23, 35, 59), Color.rgb(255, 197, 66))
            elevation = 12 * density
        }
        card.addView(TextView(this).apply {
            text = "هل تسمح بـ$title؟"
            textSize = 17f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        })
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, (14 * density).roundToInt(), 0, 0)
        }
        val cancel = TextView(this).apply {
            text = "إلغاء"
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding((16 * density).roundToInt(), (10 * density).roundToInt(), (16 * density).roundToInt(), (10 * density).roundToInt())
            background = buttonBackground(density, Color.rgb(74, 85, 105))
        }
        val approve = TextView(this).apply {
            text = "تأكيد"
            textSize = 14f
            setTextColor(Color.rgb(23, 35, 59))
            gravity = Gravity.CENTER
            setPadding((16 * density).roundToInt(), (10 * density).roundToInt(), (16 * density).roundToInt(), (10 * density).roundToInt())
            background = buttonBackground(density, Color.rgb(255, 197, 66))
        }
        buttons.addView(cancel)
        buttons.addView(approve)
        card.addView(buttons)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else WindowManager.LayoutParams.TYPE_PHONE
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.CENTER }
        val timeout = Runnable { resolveConfirmation(call.id, RESULT_CANCELLED) }
        val pending = PendingConfirmation(call.id, manager, card, callback, timeout)
        try {
            manager.addView(card, params)
            pendingConfirmations[call.id] = pending
        } catch (_: Throwable) {
            callback(RESULT_CANCELLED)
            return
        }
        cancel.setOnClickListener { resolveConfirmation(call.id, RESULT_USER_DENIED) }
        approve.setOnClickListener { resolveConfirmation(call.id, RESULT_APPROVED) }
        mainHandler.postDelayed(timeout, CONFIRMATION_TIMEOUT_MS)
    }

    private fun resolveConfirmation(id: String, result: String) {
        val pending = pendingConfirmations.remove(id) ?: return
        if (pending.resolved) return
        pending.resolved = true
        mainHandler.removeCallbacks(pending.timeout)
        runCatching { pending.manager.removeView(pending.view) }
        pending.callback(result)
    }

    private fun buttonBackground(density: Float, fill: Int) = GradientDrawable().apply {
        cornerRadius = 18 * density
        setColor(fill)
    }

    override fun onDestroy() {
        pendingConfirmations.keys.toList().forEach { resolveConfirmation(it, RESULT_CANCELLED) }
        hideFloatingControls()
        synchronized(companionLock) {
            if (activeService?.get() === this) activeService = null
        }
        LiveRegistry.controller?.onForegroundServiceDestroyed()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.openminis.app.live.STOP"
        private const val ACTION_SESSION_STATE = "com.openminis.app.live.SESSION_STATE"
        private const val ACTION_APP_VISIBILITY = "com.openminis.app.live.APP_VISIBILITY"
        private const val ACTION_TOOL_RESULT = "com.openminis.app.live.TOOL_RESULT"
        const val EXTRA_AUDIO = "audio_enabled"
        const val EXTRA_PROJECTION_RESULT = "projection_result"
        const val EXTRA_PROJECTION_DATA = "projection_data"
        private const val EXTRA_SESSION_ACTIVE = "session_active"
        private const val EXTRA_APP_FOREGROUND = "app_foreground"
        private const val EXTRA_TOOL_RESULT = "safe_status"
        private const val CHANNEL = "gemini_live"
        private const val ID = 4802
        private const val CONFIRMATION_TIMEOUT_MS = 10_000L
        private const val TAP_INDICATOR_DURATION_MS = 400L
        const val RESULT_APPROVED = "approved"
        const val RESULT_USER_DENIED = "user_denied"
        const val RESULT_CANCELLED = "cancelled"
        private val mainHandler = Handler(Looper.getMainLooper())
        private val companionLock = Any()
        @Volatile private var activeService: WeakReference<LiveForegroundService>? = null
        @Volatile private var latestToolResult: String = "بانتظار الإجراء"

        fun reportSessionState(context: Context, active: Boolean) {
            if (LiveRegistry.controller?.session == null) return
            context.startService(Intent(context, LiveForegroundService::class.java)
                .setAction(ACTION_SESSION_STATE).putExtra(EXTRA_SESSION_ACTIVE, active))
        }

        fun reportAppVisibility(context: Context, foreground: Boolean) {
            if (LiveRegistry.controller?.session == null) return
            context.startService(Intent(context, LiveForegroundService::class.java)
                .setAction(ACTION_APP_VISIBILITY).putExtra(EXTRA_APP_FOREGROUND, foreground))
        }

        /** Display a short, already-safe action summary; never pass tool arguments or screen text. */
        fun reportToolResult(context: Context, safeStatus: String) {
            if (LiveRegistry.controller?.session == null) return
            val summary = sanitizeSafeStatus(safeStatus)
            val service = synchronized(companionLock) { activeService?.get() }
            if (service != null) {
                mainHandler.post { service.showToolResult(summary) }
            } else {
                runCatching {
                    context.startService(Intent(context, LiveForegroundService::class.java)
                        .setAction(ACTION_TOOL_RESULT).putExtra(EXTRA_TOOL_RESULT, summary))
                }
            }
        }

        /** Brief touch-through gold marker at physical display pixel coordinates. */
        fun showTapIndicator(context: Context, xPx: Int, yPx: Int) {
            val appContext = context.applicationContext
            mainHandler.post {
                if (!Settings.canDrawOverlays(appContext)) return@post
                val density = appContext.resources.displayMetrics.density
                val diameter = (22 * density).roundToInt()
                val marker = View(appContext).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.argb(105, 255, 190, 55))
                        setStroke((2 * density).roundToInt(), Color.rgb(255, 190, 55))
                    }
                    elevation = 8 * density
                }
                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else WindowManager.LayoutParams.TYPE_PHONE
                val params = WindowManager.LayoutParams(
                    diameter, diameter, type,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.LEFT
                    x = (xPx - diameter / 2).coerceAtLeast(0)
                    y = (yPx - diameter / 2).coerceAtLeast(0)
                }
                val manager = appContext.getSystemService(WindowManager::class.java)
                try {
                    manager.addView(marker, params)
                    mainHandler.postDelayed({ runCatching { manager.removeView(marker) } }, TAP_INDICATOR_DURATION_MS)
                } catch (_: Throwable) {
                    // Overlay permission can be revoked between the check and addView.
                }
            }
        }

        /** Ask once at a time; overlapping requests are explicitly resolved as cancelled. */
        fun requestToolConfirmation(context: Context, call: LiveProtocol.FunctionCall, onResult: (String) -> Unit) {
            val appContext = context.applicationContext
            if (!Settings.canDrawOverlays(appContext)) {
                mainHandler.post { onResult(RESULT_CANCELLED) }
                return
            }
            mainHandler.post {
                val service = synchronized(companionLock) { activeService?.get() }
                if (service == null) onResult(RESULT_CANCELLED) else service.showToolConfirmation(call, onResult)
            }
        }

        /** Explicitly dismiss a matching in-flight confirmation and resolve it as cancelled. */
        fun cancelToolConfirmation(context: Context, id: String) {
            mainHandler.post {
                synchronized(companionLock) { activeService?.get() }
                    ?.resolveConfirmation(id, RESULT_CANCELLED)
            }
        }

        /** Guidance text for the owner UI; this method never opens Settings. */
        fun overlayPermissionGuidance(context: Context): String = if (isXiaomiRedmi()) {
            "على Xiaomi/Redmi قد يلزم السماح بالظهور فوق التطبيقات من إعدادات الأذونات الخاصة."
        } else {
            "يتطلب الشريط العائم السماح بالظهور فوق التطبيقات."
        }

        fun isXiaomiRedmi(): Boolean {
            val brand = Build.BRAND.orEmpty().lowercase()
            val manufacturer = Build.MANUFACTURER.orEmpty().lowercase()
            val model = Build.MODEL.orEmpty().lowercase()
            return listOf(brand, manufacturer, model).any { it.contains("xiaomi") || it.contains("redmi") }
        }

        private fun sanitizeSafeStatus(value: String): String = value
            .filter { !it.isISOControl() }
            .trim()
            .take(64)
            .ifBlank { "اكتمل الإجراء" }
    }

    private fun showToolResult(summary: String) {
        latestToolResult = summary
        resultText?.text = summary
    }
}

object LiveRegistry {
    var controller: LiveController? = null
    val sessionActive = kotlinx.coroutines.flow.MutableStateFlow(false)
}
