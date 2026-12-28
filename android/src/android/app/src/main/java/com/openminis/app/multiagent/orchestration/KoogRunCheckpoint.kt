/*
 * Adapted from JetBrains Koog (Apache License 2.0).
 * Source patterns: Persistence.kt and DefaultHistoryCompressionStrategies.kt.
 * This project intentionally does not depend on Koog at runtime.
 */
package com.openminis.app.multiagent.orchestration

internal data class KoogRunCheckpoint(
    val runId: String,
    val node: String,
    val history: List<String>,
    val savedAtMs: Long = System.currentTimeMillis(),
)

internal interface KoogCheckpointStore {
    suspend fun save(checkpoint: KoogRunCheckpoint)
    suspend fun load(runId: String): KoogRunCheckpoint?
}

internal fun compressKoogHistory(history: List<String>, keepLast: Int = 12): List<String> {
    if (history.size <= keepLast) return history
    val omitted = history.size - keepLast
    return listOf("[تم ضغط $omitted رسالة سابقة]") + history.takeLast(keepLast)
}
