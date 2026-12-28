package io.github.nanomuse.backup

import com.openminis.app.backup.BackupBlobStore
import com.openminis.app.backup.BackupExporter
import com.openminis.app.backup.BackupHistory
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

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

    /**
     * Cancelled BEFORE the export produced a package: the record must still be
     * terminal (never left RUNNING, which the history screen would show as an
     * in-flight backup forever) and must not claim a package name it never got.
     */
    @Test
    fun `cancellation during the export keeps completed destinations and no package name`() {
        val running = BackupHistory.Record(
            backupId = "",
            startedAt = 10,
            status = BackupHistory.Status.RUNNING,
            categories = listOf("chats"),
        )
        val delivered = listOf(BackupHistory.DestinationOutcome("nas", succeeded = true))

        val terminal = cancelledBackupRecord(
            current = running,
            summary = null,
            completedOutcomes = delivered,
            log = listOf(BackupHistory.LogEntry(150, "cancelled", true)),
            finishedAt = 300,
        )

        assertEquals(BackupHistory.Status.FAILED, terminal.status)
        assertEquals("cancelled", terminal.errorMessage)
        assertEquals(300L, terminal.finishedAt)
        assertNull("no package was produced", terminal.packageName)
        assertEquals(delivered, terminal.destinations)
        assertTrue("a terminal record must be removable", terminal.canBeRemoved)
    }

    /**
     * Stopping a run mid-delivery is not the destination refusing. Treating the
     * two the same marked a healthy server as broken and lost the "the user
     * stopped this" distinction in history.
     */
    @Test
    fun `a failure during a cancelled run is a cancellation`() {
        assertTrue(
            "a coroutine cancellation is always a stop",
            deliveryWasCancelled(CancellationException("stopped"), isCancelled = { false }),
        )
        assertTrue(
            "a blocking transfer that noticed the stop flag is still a stop",
            deliveryWasCancelled(IOException("connection reset"), isCancelled = { true }),
        )
        assertFalse(
            "a refusal from a live run is a destination failure",
            deliveryWasCancelled(IOException("permission denied"), isCancelled = { false }),
        )
    }
}
