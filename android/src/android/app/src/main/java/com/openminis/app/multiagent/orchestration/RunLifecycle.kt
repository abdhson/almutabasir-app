package com.openminis.app.multiagent.orchestration

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

/** Per-attempt execution budget; deliberately local so no orchestration dependency is needed. */
data class RunPolicy(
    val timeoutMs: Long = 60_000L,
    val maxAttempts: Int = 3,
) {
    init {
        require(timeoutMs > 0) { "timeoutMs must be positive" }
        require(maxAttempts > 0) { "maxAttempts must be positive" }
    }
}

sealed interface RunEvent {
    data class Started(val actorId: String, val attempt: Int) : RunEvent
    data class Delta(val actorId: String, val text: String) : RunEvent
    data class Failed(val actorId: String, val error: String, val timedOut: Boolean = false) : RunEvent
    data class Completed(val actorId: String, val latencyMs: Long) : RunEvent
}

enum class RunLifecycleState { IDLE, RUNNING, CANCELLING, COMPLETED, FAILED, CANCELLED }

/** Shared timeout primitive. Timeout is retryable; caller cancellation is not. */
suspend fun <T> runAttemptWithPolicy(policy: RunPolicy, block: suspend () -> T): T =
    withTimeout(policy.timeoutMs) { block() }

internal fun isRetryableRunFailure(error: Throwable): Boolean =
    error is TimeoutCancellationException ||
        (error as? com.openminis.app.data.model.LLMError)?.isRetryable == true ||
        error.message?.contains("429") == true ||
        Regex("\\b5\\d{2}\\b").containsMatchIn(error.message.orEmpty())
