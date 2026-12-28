package com.openminis.app.multiagent.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.openminis.app.MainActivity
import com.openminis.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Process/application-owned scope for foreground-backed team runs. */
object TeamExecutionScope {
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}

/** Keeps a team run alive independently from Compose and persists its latest event. */
class AgentTeamForegroundService : Service() {
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.IO + serviceJob)
    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val wasTimedOut = prefs.getBoolean(KEY_RESUME_PENDING, false)
        if (wasTimedOut) prefs.edit().remove(KEY_RESUME_PENDING).putString(KEY_STATUS, "جاهز لاستئناف الفريق").apply()
        try {
            startForeground(NOTIFICATION_ID, notification(prefs.getString(KEY_STATUS, "تشغيل فريق")))
        } catch (_: SecurityException) {
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            prefs.edit().putString(KEY_STATUS, "متوقف").apply()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val status = intent?.getStringExtra(EXTRA_STATUS) ?: prefs.getString(KEY_STATUS, "تشغيل فريق") ?: "تشغيل فريق"
        persistStatus(status)
        return START_STICKY
    }

    /** Android 15+ dataSync timeout: persist only a resume marker, then stop cleanly. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        prefs.edit()
            .putString(KEY_STATUS, "توقف تلقائي: انتهت مهلة المزامنة؛ يمكن الاستئناف")
            .putLong(KEY_UPDATED_AT, System.currentTimeMillis())
            .putBoolean(KEY_RESUME_PENDING, true)
            .apply()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(startId)
    }

    fun persistStatus(status: String) {
        serviceScope.launch {
            prefs.edit().putString(KEY_STATUS, status).putLong(KEY_UPDATED_AT, System.currentTimeMillis()).apply()
            if (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(this@AgentTeamForegroundService, android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(status)) }
            }
        }
    }

    private fun notification(status: String?): Notification {
        val stop = PendingIntent.getService(this, 1, Intent(this, AgentTeamForegroundService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("ALMUTABASIR — الفريق")
            .setContentText(status ?: "تشغيل فريق")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_media_pause, "إيقاف", stop)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL_ID, "حالة فريق الوكلاء", NotificationManager.IMPORTANCE_LOW))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() { serviceScope.cancel(); serviceJob.cancel(); super.onDestroy() }

    companion object {
        private const val PREFS = "agent_team_foreground"
        private const val KEY_STATUS = "status"
        private const val KEY_UPDATED_AT = "updated_at"
        private const val KEY_RESUME_PENDING = "resume_pending"
        private const val CHANNEL_ID = "agent_team_status"
        private const val NOTIFICATION_ID = 9011
        const val ACTION_STOP = "com.openminis.app.multiagent.STOP_TEAM"
        const val EXTRA_STATUS = "status"
    }
}
