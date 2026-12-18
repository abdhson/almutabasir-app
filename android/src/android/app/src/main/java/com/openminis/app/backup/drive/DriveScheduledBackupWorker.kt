package com.openminis.app.backup.drive

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.openminis.app.backup.BackupCategory
import com.openminis.app.backup.BackupExporter
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.logging.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Durable worker used for scheduled uploads; no long-running work is done in a broadcast callback. */
class DriveScheduledBackupWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val account = DriveBackupSettings.account(applicationContext)
            ?: return Result.failure()
        val passphrase = DriveBackupSettings.scheduledPassphrase(applicationContext)
            ?: return Result.failure()
        var packageFile: java.io.File? = null
        return try {
            withContext(Dispatchers.IO) {
                val summary = BackupExporter(applicationContext, AppDatabase.getInstance(applicationContext)).export(
                    BackupExporter.Options(
                        categories = BackupCategory.backupable.toSet(),
                        includeCredentials = true,
                        passphrase = passphrase,
                        resumeInterrupted = true,
                    ),
                )
                packageFile = summary.packageFile
                GoogleDriveBackupClient.upload(applicationContext, account, summary.packageFile)
            }
            AppLogger.info("DriveBackup", "Scheduled encrypted backup uploaded.")
            Result.success()
        } catch (error: Exception) {
            AppLogger.error("DriveBackup", "Scheduled backup failed: ${error.message}")
            if (error.message?.contains("authorization expired", ignoreCase = true) == true) {
                Result.failure()
            } else {
                Result.retry()
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { packageFile?.delete() }
        }
    }
}
