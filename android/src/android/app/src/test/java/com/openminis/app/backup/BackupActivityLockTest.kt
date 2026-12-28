package com.openminis.app.backup

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Collections

/**
 * Wave 2 left `BackupExporter` and `BackupImporter` with a `Mutex` each, which
 * excludes an export from another export — and nothing else. An export and a
 * restore could overlap on the same staging tree, the same session directories
 * and the same provider config, which is precisely the state the lock exists to
 * prevent (iOS review I3).
 *
 * These tests pin the replacement: one lock, both entry points, and deletion
 * queued behind it rather than exempt from it.
 */
class BackupActivityLockTest {

    @Test
    fun `export and restore never overlap`() = runBlocking {
        val order = Collections.synchronizedList(mutableListOf<String>())
        val exportEntered = CompletableDeferred<Unit>()
        val releaseExport = CompletableDeferred<Unit>()

        val export = async(Dispatchers.Default) {
            BackupActivityLock.withActivity(BackupActivityLock.Activity.EXPORT) {
                order += "export-enter"
                exportEntered.complete(Unit)
                releaseExport.await()
                order += "export-exit"
            }
        }
        withTimeout(5_000) { exportEntered.await() }
        assertEquals(BackupActivityLock.Activity.EXPORT, BackupActivityLock.current)
        assertTrue("the lock must report itself held", BackupActivityLock.isHeld)

        val restore = async(Dispatchers.Default) {
            BackupActivityLock.withActivity(BackupActivityLock.Activity.RESTORE) {
                order += "restore-enter"
            }
        }
        // Give the restore every chance to (wrongly) enter while the export holds it.
        repeat(20) { delay(10) }
        assertFalse("a restore must wait for the export", order.contains("restore-enter"))
        assertEquals(BackupActivityLock.Activity.EXPORT, BackupActivityLock.current)

        releaseExport.complete(Unit)
        withTimeout(5_000) { export.await() }
        withTimeout(5_000) { restore.await() }

        assertEquals(listOf("export-enter", "export-exit", "restore-enter"), order.toList())
        assertNull("the lock must be free afterwards", BackupActivityLock.current)
        assertFalse(BackupActivityLock.isHeld)
    }

    /** Deleting a package from the history screen must not land inside a restore. */
    @Test
    fun `cleanup waits for a running restore`() = runBlocking {
        val order = Collections.synchronizedList(mutableListOf<String>())
        val restoreEntered = CompletableDeferred<Unit>()
        val releaseRestore = CompletableDeferred<Unit>()

        val restore = async(Dispatchers.Default) {
            BackupActivityLock.withActivity(BackupActivityLock.Activity.RESTORE) {
                order += "restore-enter"
                restoreEntered.complete(Unit)
                releaseRestore.await()
                order += "restore-exit"
            }
        }
        withTimeout(5_000) { restoreEntered.await() }

        val cleanup = async(Dispatchers.Default) {
            BackupActivityLock.withActivity(BackupActivityLock.Activity.CLEANUP) {
                order += "cleanup-enter"
            }
        }
        repeat(20) { delay(10) }
        assertFalse("cleanup must wait for the restore", order.contains("cleanup-enter"))

        releaseRestore.complete(Unit)
        withTimeout(5_000) { restore.await() }
        withTimeout(5_000) { cleanup.await() }

        assertEquals(listOf("restore-enter", "restore-exit", "cleanup-enter"), order.toList())
    }

    /** A throwing activity must not leave the lock held. */
    @Test
    fun `a failed activity releases the lock`() = runBlocking {
        try {
            BackupActivityLock.withActivity(BackupActivityLock.Activity.EXPORT) {
                throw IllegalStateException("export failed")
            }
        } catch (_: IllegalStateException) {
        }
        assertNull(BackupActivityLock.current)
        assertFalse(BackupActivityLock.isHeld)
        // And the next activity gets in immediately.
        var ran = false
        withTimeout(5_000) {
            BackupActivityLock.withActivity(BackupActivityLock.Activity.RESTORE) { ran = true }
        }
        assertTrue(ran)
    }

    /**
     * The mutex that made Wave 2's lock local must be GONE, not merely unused:
     * a leftover field is how a later change silently reintroduces the second
     * lock. Reflection is used because the field is private.
     */
    @Test
    fun `neither exporter nor importer owns an activity mutex`() {
        for (type in listOf(BackupExporter::class.java, BackupImporter::class.java)) {
            val companion = type.declaredClasses.firstOrNull { it.simpleName == "Companion" }
            assertNotNull("${type.simpleName} must keep its companion object", companion)
            val fields = companion!!.declaredFields.map { it.name }
            assertFalse(
                "${type.simpleName} must not declare its own activity mutex, found $fields",
                "activityLock" in fields,
            )
        }
    }

    /**
     * ...and both entry points must actually take the shared one. Checked on the
     * source because "calls BackupActivityLock" leaves no runtime trace until a
     * real export or restore runs, and neither can be driven from a JVM test.
     */
    @Test
    fun `both entry points route through the shared lock`() {
        for (name in listOf("BackupExporter.kt", "BackupImporter.kt")) {
            val source = moduleFile("src/main/java/com/openminis/app/backup/$name")
            val text = source.readText()
            assertTrue(
                "$name must take BackupActivityLock",
                text.contains("BackupActivityLock.withActivity"),
            )
            assertFalse(
                "$name must not declare its own activity mutex",
                text.contains("private val activityLock = Mutex()"),
            )
        }
    }

    /** The module directory, wherever Gradle started the test JVM. */
    private fun moduleFile(relative: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relative)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        throw AssertionError("could not locate $relative from ${File("").absolutePath}")
    }
}
