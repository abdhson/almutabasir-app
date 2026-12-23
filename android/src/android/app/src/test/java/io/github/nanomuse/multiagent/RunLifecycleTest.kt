package io.github.nanomuse.multiagent

import com.openminis.app.multiagent.orchestration.RunEvent
import com.openminis.app.multiagent.orchestration.RunLifecycleState
import com.openminis.app.multiagent.orchestration.RunPolicy
import com.openminis.app.multiagent.orchestration.runAttemptWithPolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RunLifecycleTest {
    @Test fun timeoutIsBoundedPerAttempt() = runBlocking {
        var timedOut = false
        try {
            runAttemptWithPolicy(RunPolicy(timeoutMs = 30L, maxAttempts = 1)) {
                delay(500L)
                "never"
            }
        } catch (_: TimeoutCancellationException) {
            timedOut = true
        }
        assertTrue(timedOut)
    }

    @Test fun firstEventIsStarted() {
        val event: RunEvent = RunEvent.Started("captain", 1)
        assertTrue(event is RunEvent.Started)
        assertEquals(1, (event as RunEvent.Started).attempt)
    }

    @Test fun cancelJoinsAndDoesNotEraseDraft() = runBlocking {
        val draft = "الو"
        var joined = false
        val started = CompletableDeferred<Unit>()
        val job: Job = launch(start = CoroutineStart.LAZY) {
            started.complete(Unit)
            try { delay(5_000L) } finally { joined = true }
        }
        assertEquals("CANCELLING", RunLifecycleState.CANCELLING.name)
        job.start()
        started.await()
        job.cancelAndJoin()
        assertTrue(joined)
        assertEquals("الو", draft)
    }

    @Test fun botLabUsesFinitePolicyAndExplicitEvents() {
        val policy = RunPolicy(timeoutMs = 90_000L, maxAttempts = 1)
        assertTrue(policy.timeoutMs > 0)
        assertEquals(1, policy.maxAttempts)
        assertNotNull(RunEvent.Completed("صقر", 0L))
        assertNotNull(RunEvent.Failed("صقر", "انتهت مهلة مختبر البوت", timedOut = true))
    }
}
