package com.openminis.app.backup.remote

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class LegacyChunkedDownloadTest {
    private lateinit var root: File
    private lateinit var destination: File
    private lateinit var scratch: File

    @Before
    fun setUp() {
        root = File.createTempFile("legacy-download", "").apply { delete(); mkdirs() }
        destination = File(root, "restore.minisbak")
        scratch = File(root, "scratch")
    }

    @After
    fun tearDown() { root.deleteRecursively() }

    @Test
    fun `reassembles parts in order and publishes only after complete`() {
        LegacyChunkedDownload.reassemble(
            names = listOf("000000", "000001"),
            expectedBytes = 6,
            destination = destination,
            scratch = scratch,
            isCancelled = { false },
            onProgress = null,
        ) { name, dir -> File(dir, name).writeText(if (name == "000000") "abc" else "def") }

        assertEquals("abcdef", destination.readText())
        assertFalse(scratch.exists())
        assertTrue(root.listFiles().orEmpty().none { it.name.contains("partial-") })
    }

    @Test
    fun `cancellation after a synchronous part RPC removes staged destination`() {
        var cancelled = false
        var fetches = 0
        try {
            LegacyChunkedDownload.reassemble(
                names = listOf("000000", "000001"),
                expectedBytes = 6,
                destination = destination,
                scratch = scratch,
                isCancelled = { cancelled },
                onProgress = null,
            ) { name, dir ->
                fetches++
                File(dir, name).writeText("abc")
                cancelled = true // observed as soon as the RPC callback returns
            }
            throw AssertionError("expected cancellation")
        } catch (_: RcloneChunkedUpload.CancelledException) {
            // expected
        }
        assertEquals(1, fetches)
        assertFalse(destination.exists())
        assertFalse(scratch.exists())
        assertTrue(root.listFiles().orEmpty().none { it.name.contains("partial-") })
    }

    @Test
    fun `failed part fetch cleans partial staging and leaves no destination`() {
        try {
            LegacyChunkedDownload.reassemble(
                names = listOf("000000", "000001"),
                expectedBytes = 6,
                destination = destination,
                scratch = scratch,
                isCancelled = { false },
                onProgress = null,
            ) { name, dir ->
                if (name == "000000") File(dir, name).writeText("abc")
                else error("remote RPC failed")
            }
            throw AssertionError("expected failure")
        } catch (e: IllegalStateException) {
            assertEquals("remote RPC failed", e.message)
        }
        assertFalse(destination.exists())
        assertFalse(scratch.exists())
        assertTrue(root.listFiles().orEmpty().none { it.name.contains("partial-") })
    }

    @Test
    fun `upload predicate rejects a cancelled run`() {
        try {
            throwIfUploadCancelled { true }
            throw AssertionError("expected cancellation")
        } catch (_: RcloneChunkedUpload.CancelledException) {
            // expected
        }
    }
}
