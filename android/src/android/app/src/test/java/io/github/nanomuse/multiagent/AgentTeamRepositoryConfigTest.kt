package io.github.nanomuse.multiagent

import com.openminis.app.data.db.AppDatabase
import com.openminis.app.multiagent.db.AgentTeamDao
import com.openminis.app.multiagent.db.AgentTeamEntity
import com.openminis.app.multiagent.repository.AgentTeamRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class AgentTeamRepositoryConfigTest {
    @Test fun `legacy persisted team receives runtime safety defaults`() {
        val database = mock(AppDatabase::class.java)
        `when`(database.agentTeamDao()).thenReturn(mock(AgentTeamDao::class.java))
        val repository = AgentTeamRepository(database)
        val oldEntity = AgentTeamEntity(
            id = "legacy-team", name = "Old team", description = "", orchestrationMode = "PIPELINE_SEQUENTIAL",
            captainBotId = "captain", memberBotIdsJson = "[\"captain\",\"coder\"]", autoSendEnabled = true,
            requireApprovalForDestructiveTools = true, maxRounds = 3, maxHopsPerTurn = 6, maxTokensPerRun = 40_000,
            maxCostUsdPerRun = null, perAgentTimeoutSec = 60, showInternalDeliberationByDefault = false,
            createdAt = 1L, updatedAt = 1L,
        )
        val config = repository.config(oldEntity)
        assertNotNull(config)
        assertEquals(24, config!!.maxApiCallsPerRun)
        assertEquals(12, config.maxRetriesPerRun)
        assertEquals(900, config.maxDurationSec)
    }

    @Test fun `legacy negative and zero runtime limits are clamped before model validation`() {
        val config = repository().config(entity(maxRounds = 0, maxHops = -2, maxTokens = -5, timeout = 0))!!
        assertEquals(1, config.maxRounds)
        assertEquals(1, config.maxHopsPerTurn)
        assertEquals(1, config.maxTokensPerRun)
        assertEquals(1, config.perAgentTimeoutSec)
    }

    @Test fun `legacy oversized round and hop limits are bounded`() {
        val config = repository().config(entity(maxRounds = 100, maxHops = 200))!!
        assertEquals(10, config.maxRounds)
        assertEquals(20, config.maxHopsPerTurn)
    }

    @Test fun `unknown legacy mode falls back to supported debate mode`() {
        assertEquals("DEBATE_4PHASE", repository().config(entity(mode = "OLD_MODE"))!!.orchestrationMode.name)
    }

    @Test fun `captain missing from legacy membership is reinserted`() {
        val config = repository().config(entity(captain = "captain", members = "[\"coder\"]"))!!
        assertTrue("captain" in config.memberBotIds)
        assertTrue(config.memberBotIds.size <= 6)
    }

    @Test fun `damaged member JSON falls back to a usable single captain`() {
        val config = repository().config(entity(members = "{truncated"))!!
        assertEquals(listOf("captain"), config.memberBotIds)
        assertEquals("captain", config.captainBotId)
    }

    @Test fun `null numeric blank and wrong-type legacy membership entries are ignored`() {
        val config = repository().config(entity(members = "[null,4,\" \",\"coder\"]"))!!
        assertEquals(setOf("captain", "coder"), config.memberBotIds.toSet())
    }

    @Test fun `legacy member list over six keeps captain within runtime maximum`() {
        val members = (1..8).joinToString(prefix = "[\"bot-1\"", postfix = "]") { "\"bot-$it\"" }
        val config = repository().config(entity(captain = "bot-8", members = members))!!
        assertEquals(6, config.memberBotIds.size)
        assertTrue("bot-8" in config.memberBotIds)
    }

    @Test fun `blank legacy captain falls back to first usable member`() {
        val config = repository().config(entity(captain = "  ", members = "[\"coder\",\"critic\"]"))!!
        assertEquals("coder", config.captainBotId)
        assertTrue(config.captainBotId in config.memberBotIds)
    }

    @Test fun `legacy team with no usable captain or membership is rejected clearly`() {
        assertNull(repository().config(entity(captain = " ", members = "[]")))
    }

    @Test fun `non-finite or negative legacy cost cap is discarded`() {
        assertNull(repository().config(entity(cost = Double.NaN))!!.maxCostUsdPerRun)
        assertNull(repository().config(entity(cost = -2.0))!!.maxCostUsdPerRun)
    }

    private fun repository(): AgentTeamRepository {
        val database = mock(AppDatabase::class.java)
        `when`(database.agentTeamDao()).thenReturn(mock(AgentTeamDao::class.java))
        return AgentTeamRepository(database)
    }

    private fun entity(
        captain: String = "captain",
        members: String = "[\"captain\",\"coder\"]",
        mode: String = "PIPELINE_SEQUENTIAL",
        maxRounds: Int = 3,
        maxHops: Int = 6,
        maxTokens: Int = 40_000,
        timeout: Int = 60,
        cost: Double? = null,
    ) = AgentTeamEntity(
        id = "legacy-team", name = "Old team", description = "", orchestrationMode = mode,
        captainBotId = captain, memberBotIdsJson = members, autoSendEnabled = true,
        requireApprovalForDestructiveTools = true, maxRounds = maxRounds, maxHopsPerTurn = maxHops,
        maxTokensPerRun = maxTokens, maxCostUsdPerRun = cost, perAgentTimeoutSec = timeout,
        showInternalDeliberationByDefault = false, createdAt = 1L, updatedAt = 1L,
    )
}
