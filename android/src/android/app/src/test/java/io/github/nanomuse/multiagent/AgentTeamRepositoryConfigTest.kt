package io.github.nanomuse.multiagent

import com.openminis.app.data.db.AppDatabase
import com.openminis.app.multiagent.db.AgentTeamDao
import com.openminis.app.multiagent.db.AgentTeamEntity
import com.openminis.app.multiagent.repository.AgentTeamRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
}
