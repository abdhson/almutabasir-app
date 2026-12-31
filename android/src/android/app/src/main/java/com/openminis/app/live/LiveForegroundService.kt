package com.openminis.app.live

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.openminis.app.MainActivity

class LiveForegroundService : Service() {
    private var floating: LinearLayout? = null
    private var windowManager: WindowManager? = null
    override fun onCreate() { super.onCreate(); getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "Gemini Live", NotificationManager.IMPORTANCE_LOW)); showFloatingStop() }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { LiveRegistry.controller?.stop(); stopSelf(); return START_NOT_STICKY }
        val stop = PendingIntent.getService(this, 2, Intent(this, LiveForegroundService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(this, 3, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("جيمني لايف").setContentText("جلسة مباشرة نشطة").setContentIntent(open).setOngoing(true).addAction(android.R.drawable.ic_menu_close_clear_cancel, "إيقاف", stop).build()
        val foregroundStarted = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                    if (intent?.getBooleanExtra(EXTRA_AUDIO, false) == true) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
                startForeground(ID, notification, types)
            } else startForeground(ID, notification)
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
            LiveRegistry.controller?.startAfterForegroundService(resultCode, resultData)
        }
        return START_NOT_STICKY
    }
    private fun showFloatingStop() {
        if (!Settings.canDrawOverlays(this)) return
        val density = resources.displayMetrics.density
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * density).toInt(), (8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 28 * density
                setColor(Color.rgb(23, 35, 59))
                setStroke((1 * density).toInt(), Color.rgb(255, 197, 66))
            }
        }
        val status = TextView(this).apply {
            text = "● مباشر"; textSize = 13f; setTextColor(Color.rgb(255, 207, 93)); gravity = Gravity.CENTER
            setPadding(0, 0, (8 * density).toInt(), 0)
        }
        val mute = TextView(this).apply {
            text = "كتم"; textSize = 13f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setPadding((8 * density).toInt(), 0, (8 * density).toInt(), 0)
        }
        val stop = TextView(this).apply {
            text = "إيقاف"; textSize = 13f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setPadding((10 * density).toInt(), (7 * density).toInt(), (10 * density).toInt(), (7 * density).toInt())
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
        windowManager = getSystemService(WindowManager::class.java)
        val statusBarInset = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowManager?.currentWindowMetrics?.windowInsets?.getInsets(WindowInsets.Type.statusBars())?.top ?: 0
        } else {
            val id = resources.getIdentifier("status_bar_height", "dimen", "android")
            if (id != 0) resources.getDimensionPixelSize(id) else 0
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.RIGHT; x = (8 * density).toInt(); y = statusBarInset + (8 * density).toInt() }
        runCatching { windowManager?.addView(panel, params); floating = panel }
    }
    override fun onDestroy() {
        floating?.let { runCatching { windowManager?.removeView(it) } }
        floating = null
        LiveRegistry.controller?.onForegroundServiceDestroyed()
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
    companion object {
        const val ACTION_STOP = "com.openminis.app.live.STOP"
        const val EXTRA_AUDIO = "audio_enabled"
        const val EXTRA_PROJECTION_RESULT = "projection_result"
        const val EXTRA_PROJECTION_DATA = "projection_data"
        private const val CHANNEL = "gemini_live"
        private const val ID = 4802
    }
}
object LiveRegistry { var controller: LiveController? = null }
