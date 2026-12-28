package com.openminis.app.backup.remote

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito.mock
import java.io.File
import java.nio.file.Files

/**
 * Failure injection for the rclone transfer lifecycle.
 *
 * These are the paths a real server produces exactly when it matters — a
 * refused final rename, a delete that itself fails, a progress callback that
 * throws while the job is running — and none of them can be produced against a
 * live backend. The RPC seam lets the test answer for rclone.
 */
class RcloneTransferLifecycleTest {

    private lateinit var dir: File
    private val remote = RcloneRemoteStore.Remote(name = "nas", backend = "webdav", path = "backups")

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("rclone-lifecycle").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    /** A clock that only moves when the code under test sleeps. */
    private class FakeClock(var millis: Long = 0L) : () -> Long {
        override fun invoke(): Long = millis
        fun advance(ms: Long) {
            millis += ms
        }
    }

    private fun uploader(
        clock: FakeClock,
        rpc: (String, Map<String, Any?>) -> JSONObject,
    ) = RcloneChunkedUpload(mock(Context::class.java), rpc, clock, { ms -> clock.advance(ms) })

    private fun packageFile(bytes: Int = 32): File =
        File(dir, "backup-20261228-1200-abc123.minisbak").apply { writeBytes(ByteArray(bytes)) }

    /**
     * Cancel must stop the job FIRST and delete the scratch object second.
     * Deleting it while rclone still writes is how a cancelled upload leaves a
     * half-file behind under the real package name.
     */
    @Test
    fun `cancelling an upload stops the job before the scratch object is deleted`() {
        val clock = FakeClock()
        val calls = mutableListOf<String>()
        var polls = 0
        var cancelled = false
        var jobRunning = false
        var deletedWhileRunning = false

        val rpc: (String, Map<String, Any?>) -> JSONObject = { method, params ->
            calls += method
            when (method) {
                "operations/copyfile" -> {
                    if (params["_async"] == true) {
                        jobRunning = true
                        JSONObject().put("jobid", 7)
                    } else {
                        JSONObject()
                    }
                }
                "job/status" -> {
                    polls += 1
                    // The user taps Cancel while the transfer is in flight.
                    if (polls == 2) cancelled = true
                    JSONObject().put("finished", !jobRunning)
                }
                "job/stop" -> {
                    jobRunning = false
                    JSONObject()
                }
                "core/stats" -> JSONObject().put("bytes", 0L)
                "operations/deletefile" -> {
                    if (jobRunning) deletedWhileRunning = true
                    JSONObject()
                }
                "operations/list" -> JSONObject().put("list", JSONArray())
                else -> JSONObject()
            }
        }

        try {
            uploader(clock, rpc).upload(packageFile(), remote, isCancelled = { cancelled })
            fail("a cancelled upload must throw")
        } catch (_: RcloneChunkedUpload.CancelledException) {
        }

        assertFalse("the scratch object was deleted while the job still ran", deletedWhileRunning)
        val stop = calls.indexOf("job/stop")
        val delete = calls.indexOf("operations/deletefile")
        assertTrue("the job must be stopped, calls=$calls", stop >= 0)
        assertTrue("the scratch object must be cleaned up, calls=$calls", delete >= 0)
        assertTrue("job/stop must come before the delete, calls=$calls", stop < delete)
    }

    /** The final rename is what makes the package visible; refusing it fails the upload. */
    @Test
    fun `a refused final rename fails the upload and removes the scratch object`() {
        val clock = FakeClock()
        val size = 32L
        var deletes = 0

        val rpc: (String, Map<String, Any?>) -> JSONObject = { method, params ->
            when (method) {
                "operations/copyfile" ->
                    if (params["_async"] == true) JSONObject().put("jobid", 3) else JSONObject()
                "job/status" -> JSONObject().put("finished", true)
                "core/stats" -> JSONObject().put("bytes", size)
                "operations/stat" -> JSONObject().put("item", JSONObject().put("Size", size))
                "operations/movefile" -> throw IllegalStateException("rename refused")
                "operations/deletefile" -> {
                    deletes += 1
                    JSONObject()
                }
                "operations/list" -> JSONObject().put("list", JSONArray())
                else -> JSONObject()
            }
        }

        try {
            uploader(clock, rpc).upload(packageFile(), remote)
            fail("a refused rename must fail the upload")
        } catch (e: RcloneChunkedUpload.UploadException) {
            assertTrue("the server's reason must survive, was: ${e.message}", e.message!!.contains("rename refused"))
        }

        assertEquals("each attempt must clean its own scratch object", 2, deletes)
    }

    /**
     * A cleanup that fails must not replace the transfer error. The user needs
     * to see WHY the backup did not upload, not that housekeeping also failed.
     */
    @Test
    fun `a failing cleanup does not mask the transfer error`() {
        val clock = FakeClock()
        val size = 32L

        val rpc: (String, Map<String, Any?>) -> JSONObject = { method, params ->
            when (method) {
                "operations/copyfile" ->
                    if (params["_async"] == true) JSONObject().put("jobid", 4) else JSONObject()
                "job/status" -> JSONObject().put("finished", true)
                "core/stats" -> JSONObject().put("bytes", size)
                "operations/stat" -> JSONObject().put("item", JSONObject().put("Size", size))
                "operations/movefile" -> throw IllegalStateException("rename refused")
                "operations/deletefile" -> throw IllegalStateException("delete refused")
                "operations/list" -> JSONObject().put("list", JSONArray())
                else -> JSONObject()
            }
        }

        try {
            uploader(clock, rpc).upload(packageFile(), remote)
            fail("the upload must fail")
        } catch (e: RcloneChunkedUpload.UploadException) {
            assertTrue(
                "the transfer error must win over the cleanup error, was: ${e.message}",
                e.message!!.contains("rename refused"),
            )
        }
    }

    /** A short write is a failed upload even when every RPC returned 200. */
    @Test
    fun `a size mismatch fails the upload`() {
        val clock = FakeClock()
        val size = 32L
        var deletes = 0

        val rpc: (String, Map<String, Any?>) -> JSONObject = { method, params ->
            when (method) {
                "operations/copyfile" ->
                    if (params["_async"] == true) JSONObject().put("jobid", 5) else JSONObject()
                "job/status" -> JSONObject().put("finished", true)
                "core/stats" -> JSONObject().put("bytes", size)
                "operations/stat" -> JSONObject().put("item", JSONObject().put("Size", size - 1))
                "operations/deletefile" -> {
                    deletes += 1
                    JSONObject()
                }
                "operations/list" -> JSONObject().put("list", JSONArray())
                else -> JSONObject()
            }
        }

        try {
            uploader(clock, rpc).upload(packageFile(), remote)
            fail("a short upload must fail")
        } catch (e: RcloneChunkedUpload.UploadException) {
            assertTrue("expected a verification failure, was: ${e.message}", e.message!!.contains("verification failed"))
        }
        assertEquals(2, deletes)
    }

    /**
     * A job that never reports `finished` used to hang the restore forever.
     * The stall budget must fire, stop the job, and report a timeout.
     */
    @Test
    fun `a job that never finishes is stopped and reported as timed out`() {
        val clock = FakeClock()
        var stops = 0

        val rpc: (String, Map<String, Any?>) -> JSONObject = { method, _ ->
            when (method) {
                "job/status" -> JSONObject().put("finished", false)
                "job/stop" -> {
                    stops += 1
                    JSONObject()
                }
                "core/stats" -> JSONObject().put("bytes", 0L)
                else -> JSONObject()
            }
        }

        val outcome = RcloneJob.await(
            jobId = 1,
            group = "g",
            isCancelled = { false },
            rpc = rpc,
            timeoutMs = 1_000,
            stallTimeoutMs = 500,
            pollIntervalMs = 250,
            stopGraceMs = 1_000,
            now = clock,
            sleep = { clock.advance(it) },
        )

        assertTrue("the stall budget must report a timeout", outcome.timedOut)
        assertTrue("the job must be stopped", stops >= 1)
        assertFalse(outcome.finished)
        assertTrue("a stop rclone never acknowledges must be flagged", outcome.unconfirmed)
    }

    /**
     * The `finally` guarantee: a progress callback that throws must not leave
     * the job running. This is the case the old download loop leaked.
     */
    @Test
    fun `a throwing progress callback still stops the job`() {
        val clock = FakeClock()
        var stops = 0
        var running = true
        var statusCalls = 0

        val rpc: (String, Map<String, Any?>) -> JSONObject = { method, _ ->
            when (method) {
                "job/status" -> {
                    statusCalls += 1
                    JSONObject().put("finished", !running)
                }
                "job/stop" -> {
                    stops += 1
                    running = false
                    JSONObject()
                }
                "core/stats" -> JSONObject().put("bytes", 0L)
                else -> JSONObject()
            }
        }

        try {
            RcloneJob.await(
                jobId = 2,
                group = "g",
                isCancelled = { false },
                rpc = rpc,
                timeoutMs = 60_000,
                stallTimeoutMs = 60_000,
                pollIntervalMs = 250,
                stopGraceMs = 1_000,
                onProgress = { _, _, _ -> throw IllegalStateException("ui blew up") },
                now = clock,
                sleep = { clock.advance(it) },
            )
            fail("the callback's exception must propagate")
        } catch (e: IllegalStateException) {
            assertEquals("ui blew up", e.message)
        }

        assertEquals("the job must be stopped exactly once", 1, stops)
        assertTrue("the waiter must poll until the job reports finished", statusCalls >= 2)
        assertFalse("the job must not be left running", running)
    }

    /**
     * A download whose progress callback throws must still stop the remote job
     * and remove the local partial — otherwise the next restore reads a
     * truncated file as a package.
     */
    @Test
    fun `a failed download stops the job and removes the partial file`() {
        val clock = FakeClock()
        var stops = 0
        var running = true
        val destination = File(dir, "restore-server.minisbak")

        val rpc: (String, Map<String, Any?>) -> JSONObject = { method, params ->
            when (method) {
                "operations/copyfile" ->
                    if (params["_async"] == true) JSONObject().put("jobid", 9) else JSONObject()
                "job/status" -> JSONObject().put("finished", !running)
                "job/stop" -> {
                    stops += 1
                    running = false
                    JSONObject()
                }
                "core/stats" -> JSONObject().put("bytes", 10L)
                else -> JSONObject()
            }
        }

        try {
            uploader(clock, rpc).download(
                RcloneChunkedUpload.RemotePackage(
                    key = "backups/backup.minisbak",
                    displayName = "backup.minisbak",
                    size = 100,
                    modified = null,
                    partCount = 1,
                ),
                remote,
                destination,
            ) { _ -> throw IllegalStateException("ui blew up") }
            fail("the callback's exception must propagate")
        } catch (e: IllegalStateException) {
            assertEquals("ui blew up", e.message)
        }

        assertTrue("the remote job must be stopped", stops >= 1)
        assertFalse("the partial download must be removed", destination.exists())
    }
}
