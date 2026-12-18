package com.openminis.app.backup.drive

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.util.Calendar

object DriveBackupScheduler {
    private const val REQUEST_CODE = 0x5dfd
    private const val UNIQUE_WORK_NAME = "almutabasir-google-drive-backup"

    fun set(context: Context, frequency: DriveBackupSettings.Frequency, hour: Int = 3, minute: Int = 0) {
        DriveBackupSettings.setTime(context, hour, minute)
        DriveBackupSettings.setFrequency(context, frequency)
        if (frequency == DriveBackupSettings.Frequency.OFF) {
            DriveBackupSettings.clearScheduledPassphrase(context)
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME)
        }
        reschedule(context)
    }

    fun reschedule(context: Context) {
        val app = context.applicationContext
        val alarm = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pending = pendingIntent(app)
        alarm.cancel(pending)
        val frequency = DriveBackupSettings.frequency(app)
        if (frequency == DriveBackupSettings.Frequency.OFF) return
        val triggerAt = nextTriggerMillis(
            frequency,
            System.currentTimeMillis(),
            DriveBackupSettings.hour(app),
            DriveBackupSettings.minute(app),
        )
        try {
            alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
        } catch (_: SecurityException) {
            // Android 12+ may revoke exact-alarm access. Keep the backup scheduled inexactly.
            alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
        }
    }

    internal fun nextTriggerMillis(
        frequency: DriveBackupSettings.Frequency,
        now: Long,
        hour: Int,
        minute: Int,
    ): Long {
        val next = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
            set(Calendar.MINUTE, minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        when (frequency) {
            DriveBackupSettings.Frequency.OFF -> return 0L
            DriveBackupSettings.Frequency.DAILY -> if (next.timeInMillis <= now) next.add(Calendar.DAY_OF_YEAR, 1)
            DriveBackupSettings.Frequency.WEEKLY -> {
                next.set(Calendar.DAY_OF_WEEK, Calendar.SUNDAY)
                while (next.timeInMillis <= now) next.add(Calendar.WEEK_OF_YEAR, 1)
            }
            DriveBackupSettings.Frequency.MONTHLY -> {
                next.set(Calendar.DAY_OF_MONTH, 1)
                if (next.timeInMillis <= now) next.add(Calendar.MONTH, 1)
            }
        }
        return next.timeInMillis
    }

    private fun enqueueBackup(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<DriveScheduledBackupWorker>()
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    private fun pendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, DriveBackupReceiver::class.java)
            .setAction(DriveBackupSettings.ACTION_RUN_BACKUP)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        return PendingIntent.getBroadcast(context, REQUEST_CODE, intent, flags)
    }

    internal fun onAlarm(context: Context) {
        reschedule(context)
        enqueueBackup(context.applicationContext)
    }
}

/** Re-arms the next alarm after reboot, time changes, or application replacement. */
class DriveBackupBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> DriveBackupScheduler.reschedule(context)
        }
    }
}

/** AlarmManager entry point; heavy work is handed to WorkManager immediately. */
class DriveBackupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == DriveBackupSettings.ACTION_RUN_BACKUP) {
            DriveBackupScheduler.onAlarm(context)
        }
    }
}
