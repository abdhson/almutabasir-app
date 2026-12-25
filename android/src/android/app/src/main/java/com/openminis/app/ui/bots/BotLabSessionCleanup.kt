package com.openminis.app.ui.bots

/**
 * Owns one effect's immutable session, not the current value of Compose state.
 * The initial (null) effect must never delete a session created on a later frame.
 */
internal class BotLabSessionCleanup(
    private val sessionId: String?,
    private val cancelStream: () -> Unit,
    private val discardSession: (String) -> Unit,
) {
    private var disposed = false

    fun dispose() {
        if (disposed) return
        disposed = true
        cancelStream()
        sessionId?.let(discardSession)
    }
}
