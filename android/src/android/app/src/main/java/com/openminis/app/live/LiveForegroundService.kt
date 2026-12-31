package com.openminis.app.live

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.openminis.app.MainActivity

class LiveForegroundService : Service() {
    private var floating: TextView? = null
    private var windowManager: WindowManager? = null
    override fun onCreate() { super.onCreate(); getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "Gemini Live", NotificationManager.IMPORTANCE_LOW)); showFloatingStop() }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { LiveRegistry.controller?.stop(); stopSelf(); return START_NOT_STICKY }
        val stop = PendingIntent.getService(this, 2, Intent(this, LiveForegroundService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(this, 3, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("جيمني لايف").setContentText("جلسة مباشرة نشطة").setContentIntent(open).setOngoing(true).addAction(android.R.drawable.ic_menu_close_clear_cancel, "إيقاف", stop).build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                if (intent?.getBooleanExtra(EXTRA_AUDIO, false) == true) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            startForeground(ID, notification, types)
        } else startForeground(ID, notification)
        return START_NOT_STICKY
    }
    private fun showFloatingStop() {
        if (!Settings.canDrawOverlays(this)) return
        val button = TextView(this).apply { text = "×"; textSize = 22f; setTextColor(Color.WHITE); setBackgroundColor(0xCCB3261E.toInt()); gravity = Gravity.CENTER; setOnClickListener { LiveRegistry.controller?.stop(); stopSelf() } }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        val params = WindowManager.LayoutParams(52, 52, type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.RIGHT; x = 8; y = 180 }
        runCatching { windowManager = getSystemService(WindowManager::class.java); windowManager?.addView(button, params); floating = button }
    }
    override fun onDestroy() { floating?.let { runCatching { windowManager?.removeView(it) } }; floating = null; super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
    companion object { const val ACTION_STOP = "com.openminis.app.live.STOP"; const val EXTRA_AUDIO = "audio_enabled"; private const val CHANNEL = "gemini_live"; private const val ID = 4802 }
}
object LiveRegistry { var controller: LiveController? = null }
