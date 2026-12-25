/*
 * Adapted from Google ADK Kotlin (Apache License 2.0).
 * Source patterns: AgentMode.kt, NodeConfig.kt, RetryConfig.kt.
 * This project intentionally does not depend on ADK at runtime.
 */
package com.openminis.app.multiagent.orchestration

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal enum class AdkAgentMode { SINGLE_TURN, CHAT, TASK }

internal data class AdkRetryConfig(
    val maxAttempts: Int = 3,
    val initialDelayMs: Long = 250L,
    val maxDelayMs: Long = 4_000L,
) {
    init { require(maxAttempts > 0) }

    fun delayFor(attempt: Int): Long =
        (initialDelayMs * (1L shl attempt.coerceIn(0, 20))).coerceAtMost(maxDelayMs)
}

internal data class AdkNodeConfig(
    val timeoutMs: Long = 30_000L,
    val retry: AdkRetryConfig = AdkRetryConfig(),
    val mode: AdkAgentMode = AdkAgentMode.TASK,
)

internal suspend fun <T> runAdkNode(
    config: AdkNodeConfig,
    isRetryable: (Throwable) -> Boolean = { true },
    block: suspend () -> T,
): T {
    var attempt = 0
    while (true) {
        try {
            return kotlinx.coroutines.withTimeout(config.timeoutMs) { block() }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            attempt++
            if (attempt >= config.retry.maxAttempts || !isRetryable(error)) throw error
            delay(config.retry.delayFor(attempt - 1))
        }
    }
}
