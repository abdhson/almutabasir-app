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
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.WindowManager
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.openminis.app.MainActivity
import kotlin.math.roundToInt

class LiveForegroundService : Service() {
    private var floating: LinearLayout? = null
    private var windowManager: WindowManager? = null
    private var foregroundStarted = false
    private var sessionReady = false
    private var appForeground = true
    private var notification: android.app.Notification? = null

    override fun onCreate() {
        super.onCreate()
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
                val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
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
        if (sessionReady && !appForeground && Settings.canDrawOverlays(this)) showFloatingStop() else hideFloatingStop()
    }

    private fun showFloatingStop() {
        if (floating != null || !Settings.canDrawOverlays(this)) return
        val density = resources.displayMetrics.density
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * density).roundToInt(), (8 * density).roundToInt(), (8 * density).roundToInt(), (8 * density).roundToInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 28 * density
                setColor(Color.rgb(23, 35, 59))
                setStroke((1 * density).roundToInt(), Color.rgb(255, 197, 66))
            }
        }
        val status = TextView(this).apply {
            text = "● مباشر"; textSize = 13f; setTextColor(Color.rgb(255, 207, 93)); gravity = Gravity.CENTER
            setPadding(0, 0, (8 * density).roundToInt(), 0)
        }
        val mute = TextView(this).apply {
            text = "كتم"; textSize = 13f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setPadding((8 * density).roundToInt(), 0, (8 * density).roundToInt(), 0)
        }
        val stop = TextView(this).apply {
            text = "إيقاف"; textSize = 13f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setPadding((10 * density).roundToInt(), (7 * density).roundToInt(), (10 * density).roundToInt(), (7 * density).roundToInt())
            background = GradientDrawable().apply { cornerRadius = 22 * density; setColor(Color.rgb(161, 45, 45)) }
            setOnClickListener { LiveRegistry.controller?.stop(); stopSelf() }
        }
        mute.setOnClickListener {
            val isMuted = LiveRegistry.controller?.toggleMicrophone() ?: false
            mute.text = if (isMuted) "تشغيل" else "كتم"
            mute.contentDescription = if (isMuted) "تشغيل الميكروفون" else "كتم الميكروفون"
        }
        panel.addView(status)
        panel.addView(mute)
        panel.addView(stop)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        val manager = getSystemService(WindowManager::class.java)
        windowManager = manager
        val metrics = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) manager.currentWindowMetrics else null
        val statusBarInset = metrics?.windowInsets?.getInsets(WindowInsets.Type.statusBars())?.top ?: run {
            val id = resources.getIdentifier("status_bar_height", "dimen", "android")
            if (id != 0) resources.getDimensionPixelSize(id) else 0
        }
        val navInset = metrics?.windowInsets?.getInsets(WindowInsets.Type.navigationBars())?.bottom ?: 0
        val width = metrics?.bounds?.width() ?: resources.displayMetrics.widthPixels
        val height = metrics?.bounds?.height() ?: resources.displayMetrics.heightPixels
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.RIGHT; x = (8 * density).roundToInt(); y = statusBarInset + (8 * density).roundToInt() }
        installDrag(status, panel, params, width, height, statusBarInset, navInset)
        runCatching { manager.addView(panel, params); floating = panel }
    }

    private fun installDrag(
        handle: View,
        panel: LinearLayout,
        params: WindowManager.LayoutParams,
        screenWidth: Int,
        screenHeight: Int,
        topInset: Int,
        bottomInset: Int,
    ) {
        var downX = 0f
        var downY = 0f
        var originX = 0
        var originY = 0
        var moved = false
        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    originX = params.x; originY = params.y; moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (kotlin.math.abs(dx) > 6f || kotlin.math.abs(dy) > 6f) moved = true
                    if (moved) {
                        params.x = (originX - dx).roundToInt().coerceIn(0, (screenWidth - panel.width).coerceAtLeast(0))
                        val maxY = (screenHeight - bottomInset - panel.height).coerceAtLeast(topInset)
                        params.y = (originY + dy).roundToInt().coerceIn(topInset, maxY)
                        runCatching { windowManager?.updateViewLayout(panel, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                else -> true
            }
        }
    }

    private fun hideFloatingStop() {
        floating?.let { panel -> runCatching { windowManager?.removeView(panel) } }
        floating = null
    }

    override fun onDestroy() {
        hideFloatingStop()
        LiveRegistry.controller?.onForegroundServiceDestroyed()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.openminis.app.live.STOP"
        private const val ACTION_SESSION_STATE = "com.openminis.app.live.SESSION_STATE"
        private const val ACTION_APP_VISIBILITY = "com.openminis.app.live.APP_VISIBILITY"
        const val EXTRA_AUDIO = "audio_enabled"
        const val EXTRA_PROJECTION_RESULT = "projection_result"
        const val EXTRA_PROJECTION_DATA = "projection_data"
        private const val EXTRA_SESSION_ACTIVE = "session_active"
        private const val EXTRA_APP_FOREGROUND = "app_foreground"
        private const val CHANNEL = "gemini_live"
        private const val ID = 4802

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
    }
}

object LiveRegistry {
    var controller: LiveController? = null
    val sessionActive = kotlinx.coroutines.flow.MutableStateFlow(false)
}
