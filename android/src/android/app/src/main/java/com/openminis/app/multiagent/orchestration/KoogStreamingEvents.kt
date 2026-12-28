/*
 * Adapted from JetBrains Koog (Apache License 2.0).
 * Source pattern: LLMStreamingEventContext.kt.
 * This project intentionally does not depend on Koog at runtime.
 */
package com.openminis.app.multiagent.orchestration

internal sealed interface KoogStreamingEvent {
    val sessionId: String
    val botId: String

    data class Starting(override val sessionId: String, override val botId: String) : KoogStreamingEvent
    data class Delta(override val sessionId: String, override val botId: String, val text: String) : KoogStreamingEvent
    data class Failed(override val sessionId: String, override val botId: String, val error: String) : KoogStreamingEvent
    data class Completed(override val sessionId: String, override val botId: String) : KoogStreamingEvent
}

internal class KoogStreamingEventBuffer {
    private val chunks = LinkedHashMap<String, StringBuilder>()

    fun accept(event: KoogStreamingEvent): String? = when (event) {
        is KoogStreamingEvent.Starting -> { chunks.getOrPut(event.botId) { StringBuilder() }; null }
        is KoogStreamingEvent.Delta -> chunks.getOrPut(event.botId) { StringBuilder() }.append(event.text).toString()
        is KoogStreamingEvent.Failed -> null
        is KoogStreamingEvent.Completed -> chunks.remove(event.botId)?.toString()
    }
}
