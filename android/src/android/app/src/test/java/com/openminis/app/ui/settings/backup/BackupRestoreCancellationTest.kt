package com.openminis.app.ui.settings.backup

import com.openminis.app.backup.BackupImporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class BackupRestoreCancellationTest {
    @Test
    fun `restore cancellation clears transient state and rethrows unchanged`() {
        val status = MutableStateFlow<String?>("Restoring…")
        val progress = MutableStateFlow<BackupImporter.Progress?>(BackupImporter.Progress("memory", 2, 5))
        val cancellation = CancellationException("user stop")

        try {
            rethrowRestoreCancellation(cancellation, status, progress)
            throw AssertionError("cancellation must propagate")
        } catch (actual: CancellationException) {
            assertSame(cancellation, actual)
        }

        assertNull(status.value)
        assertNull(progress.value)
    }
}
