package io.github.nanomuse.backup

import com.openminis.app.backup.BackupBlobStore
import com.openminis.app.backup.BackupExporter
import com.openminis.app.backup.BackupHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.File

class BackupRunCancellationTest {
    @Test
    fun `cancellation terminal record retains summary and only completed destination outcomes`() {
        val running = BackupHistory.Record(
            backupId = "",
            startedAt = 10,
            status = BackupHistory.Status.RUNNING,
        )
        val summary = BackupExporter.Summary(
            packageFile = File("package.minisbak"),
            backupId = "backup-42",
            totalBytes = 4096,
            categories = emptyMap(),
            skippedFiles = 1,
            skippedBytes = 12,
            skippedPaths = listOf(BackupBlobStore.SkippedPath("shared/lost.txt", 12)),
            durationMillis = 50,
        )
        val completed = listOf(
            BackupHistory.DestinationOutcome("nas", succeeded = true),
        )
        val log = listOf(BackupHistory.LogEntry(100, "cancelled", isProblem = true))

        val terminal = cancelledBackupRecord(running, summary, completed, log, finishedAt = 200)

        assertEquals(BackupHistory.Status.FAILED, terminal.status)
        assertEquals(200L, terminal.finishedAt)
        assertEquals("cancelled", terminal.errorMessage)
        assertEquals("backup-42", terminal.backupId)
        assertEquals(4096L, terminal.totalBytes)
        assertEquals("package.minisbak", terminal.packageName)
        assertEquals(1, terminal.skippedFiles)
        assertNotNull(terminal.skippedEntries.singleOrNull())
        assertEquals(completed, terminal.destinations)
        assertEquals(log, terminal.log)
    }
}
