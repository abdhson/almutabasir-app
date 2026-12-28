package com.openminis.app.backup

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * The staged swap's failure paths.
 *
 * The happy path was already covered. What Wave 3 fixed is the fallback: the
 * old code did `dest.delete()` and then retried the move, so a second failure
 * left the user with NO file — not the old bytes, not the new ones. These tests
 * force that second failure and assert the old content survives.
 */
class BackupRestoreSwapFailureTest {

    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("restore-swap").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun oldFile(): File = File(dir, "a.md").apply {
        writeText("previous")
        setLastModified(1_000)
    }

    private fun newSource(): File = File(dir, "incoming").apply { writeText("new content") }

    private fun scratch(): List<String> =
        dir.listFiles().orEmpty().map { it.name }.filter { it.startsWith(".restore-") }

    /**
     * Both attempts to place the new file fail. The old file must be back at its
     * own path, byte for byte — this is the exact case the old code lost.
     */
    @Test
    fun `a move that fails twice never loses the previous file`() {
        val dest = oldFile()
        val source = newSource()
        var stagedAttempts = 0

        val mover = BackupRestoreFiles.FileMover { from, to ->
            if (from.name.startsWith(".restore-") && from.name.endsWith(".tmp")) {
                stagedAttempts += 1
                false // the new file never lands
            } else {
                from.renameTo(to) // parking and putting the old file back still work
            }
        }

        val written = BackupRestoreFiles.writeViaStagedSwap(source, dest, "shared/a.md", null, mover)

        assertFalse("the write must report failure", written)
        assertEquals("both attempts must be made", 2, stagedAttempts)
        assertTrue("the previous file must still exist", dest.isFile)
        assertEquals("previous", dest.readText())
        assertEquals("no scratch may survive", emptyList<String>(), scratch())
    }

    /**
     * The worst case: the new file cannot land AND the parked old file cannot be
     * moved back. Its bytes must still exist on disk — a leftover `.bak` is
     * recoverable, a deleted file is not.
     */
    @Test
    fun `when the old file cannot be moved back its bytes are kept beside it`() {
        val dest = oldFile()
        val source = newSource()

        val mover = BackupRestoreFiles.FileMover { from, to ->
            when {
                from.name.endsWith(".tmp") -> false // never place the new file
                from.name.endsWith(".bak") -> false // and never put the old one back
                else -> from.renameTo(to) // parking the old file works
            }
        }

        val written = BackupRestoreFiles.writeViaStagedSwap(source, dest, "shared/a.md", null, mover)

        assertFalse(written)
        assertFalse("the destination itself is gone", dest.exists())
        val kept = dir.listFiles().orEmpty().singleOrNull { it.name.endsWith(".bak") }
        assertTrue("the previous bytes must be kept somewhere", kept != null)
        assertEquals("previous", kept!!.readText())
        assertTrue("the failed attempt leaves no .tmp behind", scratch().none { it.endsWith(".tmp") })
    }

    /**
     * One failed move is recoverable: park the old file, put the new one in
     * place, drop the parked copy. The fallback must not degrade the result.
     */
    @Test
    fun `a single failed move still replaces the file and drops the aside copy`() {
        val dest = oldFile()
        val source = newSource()
        var attempts = 0

        val mover = BackupRestoreFiles.FileMover { from, to ->
            if (from.name.endsWith(".tmp")) {
                attempts += 1
                if (attempts == 1) false else from.renameTo(to)
            } else {
                from.renameTo(to)
            }
        }

        val written = BackupRestoreFiles.writeViaStagedSwap(source, dest, "shared/a.md", null, mover)

        assertTrue(written)
        assertEquals("new content", dest.readText())
        assertEquals("no scratch may survive", emptyList<String>(), scratch())
    }

    /** A refusal to even park the old file must abort before anything is removed. */
    @Test
    fun `an unsettable destination is left untouched`() {
        val dest = oldFile()
        val source = newSource()

        val mover = BackupRestoreFiles.FileMover { _, _ -> false }

        val written = BackupRestoreFiles.writeViaStagedSwap(source, dest, "shared/a.md", null, mover)

        assertFalse(written)
        assertTrue(dest.isFile)
        assertEquals("previous", dest.readText())
        assertEquals(emptyList<String>(), scratch())
    }

}
