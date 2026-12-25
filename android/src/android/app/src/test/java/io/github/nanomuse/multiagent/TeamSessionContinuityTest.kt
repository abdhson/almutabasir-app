package io.github.nanomuse.multiagent

import com.openminis.app.multiagent.db.TeamSessionEntity
import com.openminis.app.multiagent.repository.findSessionForTitle
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class TeamSessionContinuityTest {
    private fun session(id: String, title: String) = TeamSessionEntity(
        id = id,
        teamId = "team-1",
        title = title,
        status = "IDLE",
        activeTurnId = null,
        totalInputTokens = 0,
        totalOutputTokens = 0,
        estimatedCost = 0.0,
        currentRound = 0,
        currentHop = 0,
        createdAt = 1L,
        updatedAt = 1L,
    )

    @Test fun `same unified chat reuses its existing session`() {
        val old = session("session-1", "دردشة موحدة · chat-1")
        val unrelated = session("session-2", "دردشة موحدة · chat-2")

        assertSame(old, findSessionForTitle(listOf(unrelated, old), "دردشة موحدة · chat-1"))
    }

    @Test fun `a different unified chat does not inherit another chat session`() {
        val old = session("session-1", "دردشة موحدة · chat-1")

        assertNull(findSessionForTitle(listOf(old), "دردشة موحدة · chat-2"))
    }
}
