package com.openminis.app.multiagent.orchestration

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

/** Shared deadline primitive. It enforces a timeout but never decides to retry. */
suspend fun <T> runAttemptWithPolicy(policy: RunPolicy, block: suspend () -> T): T =
    withTimeout(policy.timeoutMs) { block() }
