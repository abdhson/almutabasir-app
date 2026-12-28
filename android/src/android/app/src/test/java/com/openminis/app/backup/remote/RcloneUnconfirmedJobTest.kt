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
 * Wave 3.1: the three ways the rclone lifecycle used to lie about being done.
 *
 * `job/stop` is a request. rclone confirms with `finished=true`, and the old
 * code treated "the grace period expired" as "stopped" — so the caller deleted
 * the scratch file of a transfer that might still be writing it. The same
 * silence covered a refused `_async` request, which fell back to a blocking
 * copy that cannot be cancelled at all.
 */
class RcloneUnconfirmedJobTest {

    private lateinit var dir: File
    private val remote = RcloneRemoteStore.Remote(name = "nas", backend = "webdav", path = "backups")

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("rclone-unconfirmed").toFile()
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

    private fun remotePackage(size: Long = 100) = RcloneChunkedUpload.RemotePackage(
        key = "backups/backup.minisbak",
        displayName = "backup.minisbak",
        size = size,
        modified = null,
        partCount = 1,
    )

    /**
     * The requirement this class exists for: a job rclone never confirms ended
     * must NOT cost the user the file. The scratch object is the only evidence
     * of what the transfer is still writing.
     */
    @Test
    fun `an upload job that never confirms is reported and keeps its scratch object`() {
        val clock = FakeClock()
        var copyfileCalls = 0
        var deletes = 0
        var stops = 0

        val rpc: (String, Map<String, Any?>) -> JSONObject = { method, params ->
            when (method) {
                "operations/copyfile" -> {
                    if (params["_async"] == true) {
                        copyfileCalls += 1
                        JSONObject().put("jobid", 11)
                    } else {
                        throw AssertionError("must not fall back to a blocking copy")
                    }
                }
                // rclone never acknowledges: the job is wedged, not finished.
                "job/status" -> JSONObject().put("finished", false)
                "job/stop" -> {
                    stops += 1
                    JSONObject()
                }
                "core/stats" -> JSONObject().put("bytes", 0L)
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
            fail("an unconfirmed job must not be reported as a clean stop")
        } catch (e: RcloneChunkedUpload.JobUnconfirmedException) {
            assertEquals("the failure must name the job", 11, e.jobId)
            assertTrue("the job id must be in the message, was: ${e.message}", e.message!!.contains("11"))
        }

        assertTrue("the job must have been asked to stop", stops >= 1)
        assertEquals("the scratch object must survive an unconfirmed job", 0, deletes)
        assertEquals("no retry may start a second transfer", 1, copyfileCalls)
    }

    /** Same rule for a download: the partial file may still be written. */
    @Test
    fun `a download job that never confirms keeps the partial file`() {
        val clock = FakeClock()
        val destination = File(dir, "restore-server.minisbak")
        var deletes = 0

        val rpc: (String, Map<String, Any?>) -> JSONObject = { method, params ->
            when (method) {
                "operations/copyfile" -> {
                    if (params["_async"] != true) throw AssertionError("blocking fallback")
                    // Simulate the bytes the live job already wrote locally.
                    destination.writeBytes(ByteArray(10))
                    JSONObject().put("jobid", 12)
                }
                "job/status" -> JSONObject().put("finished", false)
                "job/stop" -> JSONObject()
                "core/stats" -> JSONObject().put("bytes", 10L)
                "operations/deletefile" -> {
                    deletes += 1
                    JSONObject()
                }
                else -> JSONObject()
            }
        }

        try {
            uploader(clock, rpc).download(remotePackage(), remote, destination)
            fail("an unconfirmed download must fail")
        } catch (e: RcloneChunkedUpload.JobUnconfirmedException) {
            assertEquals(12, e.jobId)
        }

        assertTrue("the partial file must survive", destination.exists())
        assertEquals(0, deletes)
    }

    /**
     * A cleanup failure must never erase the fact that a job is still out
     * there: the job id is the only handle anyone has on it.
     */
    @Test
    fun `a failing cleanup cannot hide the unconfirmed job id`() {
        val clock = FakeClock()

        val rpc: (String, Map<String, Any?>) -> JSONObject = { method, params ->
            when (method) {
                "operations/copyfile" ->
                    if (params["_async"] == true) JSONObject().put("jobid", 13)
                    else throw AssertionError("blocking fallback")
                "job/status" -> JSONObject().put("finished", false)
                "job/stop" -> JSONObject()
                "core/stats" -> JSONObject().put("bytes", 0L)
                // If the code tried to clean up it would hit this and be tempted
                // to report the cleanup failure instead.
                "operations/deletefile" -> throw IllegalStateException("delete refused")
                "operations/list" -> JSONObject().put("list", JSONArray())
                else -> JSONObject()
            }
        }

        try {
            uploader(clock, rpc).upload(packageFile(), remote)
            fail("the upload must fail")
        } catch (e: RcloneChunkedUpload.JobUnconfirmedException) {
            assertEquals(13, e.jobId)
            assertTrue("the job id must survive, was: ${e.message}", e.message!!.contains("13"))
            assertFalse(
                "a cleanup error must not replace the unconfirmed-job report, was: ${e.message}",
                e.message!!.contains("delete refused"),
            )
        }
    }

    /**
     * A refused `_async` used to fall back to a blocking copy. That copy cannot
     * be cancelled, so Cancel would be accepted and ignored for the length of a
     * multi-gigabyte upload.
     */
    @Test
    fun `a refused async upload fails instead of starting an uncancellable copy`() {
        val clock = FakeClock()
        var copyfileCalls = 0

        val rpc: (String, Map<String, Any?>) -> JSONObject = { method, _ ->
            when (method) {
                "operations/copyfile" -> {
                    copyfileCalls += 1
                    JSONObject() // no jobid: the request was refused
                }
                "operations/list" -> JSONObject().put("list", JSONArray())
                else -> JSONObject()
            }
        }

        try {
            uploader(clock, rpc).upload(packageFile(), remote)
            fail("a refused async request must fail the upload")
        } catch (e: RcloneChunkedUpload.UploadException) {
            assertTrue(
                "the reason must be explicit, was: ${e.message}",
                e.message!!.contains("background job"),
            )
        }

        assertEquals("no second, blocking copy may be attempted", 1, copyfileCalls)
    }

    /** The same refusal on the download path. */
    @Test
    fun `a refused async download fails instead of starting an uncancellable copy`() {
        val clock = FakeClock()
        val destination = File(dir, "restore-server.minisbak")
        var copyfileCalls = 0

        val rpc: (String, Map<String, Any?>) -> JSONObject = { method, _ ->
            when (method) {
                "operations/copyfile" -> {
                    copyfileCalls += 1
                    JSONObject()
                }
                else -> JSONObject()
            }
        }

        try {
            uploader(clock, rpc).download(remotePackage(), remote, destination)
            fail("a refused async request must fail the download")
        } catch (e: RcloneChunkedUpload.UploadException) {
            assertTrue(e.message!!.contains("background job"))
        }

        assertEquals(1, copyfileCalls)
        assertFalse("nothing may be left behind", destination.exists())
    }

    /**
     * An earlier uploader instance can leave a live rclone job behind. A fresh
     * uploader's housekeeping must keep that job's path while still reclaiming
     * unrelated old partials.
     */
    @Test
    fun `sweep preserves a registered unconfirmed partial and deletes an unrelated stale one`() {
        val clock = FakeClock()
        val testRemote = remote.copy(path = "wave32-${dir.name}")
        val packageA = File(dir, "A.minisbak").apply { writeBytes(ByteArray(32)) }
        val packageB = File(dir, "B.minisbak").apply { writeBytes(ByteArray(32)) }
        val aPartial = testRemote.join("${packageA.name}.${RcloneChunkedUpload.PARTIAL_SUFFIX}")
        val stalePartial = testRemote.join("old.minisbak.${RcloneChunkedUpload.PARTIAL_SUFFIX}")
        val deleted = mutableListOf<String>()
        var listings = 0

        val rpc: (String, Map<String, Any?>) -> JSONObject = { method, params ->
            when (method) {
                "operations/list" -> {
                    listings++
                    val entries = if (listings == 1) {
                        JSONArray()
                    } else {
                        JSONArray()
                            .put(JSONObject().put("Name", "${packageA.name}.${RcloneChunkedUpload.PARTIAL_SUFFIX}").put("Size", 32))
                            .put(JSONObject().put("Name", "old.minisbak.${RcloneChunkedUpload.PARTIAL_SUFFIX}").put("Size", 8))
                    }
                    JSONObject().put("list", entries)
                }
                "operations/copyfile" -> {
                    val id = when (params["dstRemote"]) {
                        aPartial -> 31
                        testRemote.join("${packageB.name}.${RcloneChunkedUpload.PARTIAL_SUFFIX}") -> 32
                        else -> throw AssertionError("unexpected remote path: ${params["dstRemote"]}")
                    }
                    JSONObject().put("jobid", id)
                }
                "job/status" -> {
                    val id = (params["jobid"] as Number).toInt()
                    JSONObject().put("finished", id == 32)
                }
                "job/stop" -> JSONObject()
                "core/stats" -> JSONObject().put("bytes", 0L)
                "operations/deletefile" -> {
                    deleted += params["remote"].toString()
                    JSONObject()
                }
                "operations/stat" -> JSONObject().put(
                    "item", JSONObject().put("Size", packageB.length()),
                )
                "operations/movefile" -> JSONObject()
                else -> JSONObject()
            }
        }

        try {
            uploader(clock, rpc).upload(packageA, testRemote)
            fail("upload A must fail while its rclone job is unconfirmed")
        } catch (e: RcloneChunkedUpload.JobUnconfirmedException) {
            assertEquals(31, e.jobId)
        }

        // This is a new RcloneChunkedUpload instance; the process-wide registry
        // must still protect A while B sweeps the remote.
        uploader(clock, rpc).upload(packageB, testRemote)

        assertFalse("A.partial must survive while job 31 is unconfirmed", deleted.contains(aPartial))
        assertTrue("an unrelated old partial should still be reclaimed", deleted.contains(stalePartial))
    }

    /**
     * The waiter's own contract: "the grace period expired" is not "finished".
     */
    @Test
    fun `await reports an unconfirmed job when the stop is never acknowledged`() {
        val clock = FakeClock()

        val rpc: (String, Map<String, Any?>) -> JSONObject = { method, _ ->
            when (method) {
                "job/status" -> JSONObject().put("finished", false)
                "job/stop" -> JSONObject()
                "core/stats" -> JSONObject().put("bytes", 0L)
                else -> JSONObject()
            }
        }

        val outcome = RcloneJob.await(
            jobId = 21,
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

        assertTrue("an unacknowledged stop must be flagged", outcome.unconfirmed)
        assertFalse("the job must not be reported as finished", outcome.finished)

        val stopped = RcloneJob.stopAndAwait(
            jobId = 21,
            rpc = rpc,
            pollIntervalMs = 250,
            stopGraceMs = 1_000,
            now = clock,
            sleep = { clock.advance(it) },
        )
        assertFalse("stopAndAwait must not claim a stop rclone never confirmed", stopped)
    }
}
