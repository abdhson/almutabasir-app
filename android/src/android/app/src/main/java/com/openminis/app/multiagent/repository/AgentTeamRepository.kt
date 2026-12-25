package com.openminis.app.multiagent.repository

import androidx.room.withTransaction
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.multiagent.db.AgentTeamEntity
import com.openminis.app.multiagent.db.TeamSessionEntity
import com.openminis.app.multiagent.model.AgentTeamConfig
import com.openminis.app.multiagent.model.OrchestrationMode
import com.openminis.app.multiagent.model.TeamSessionStatus
import com.openminis.app.multiagent.model.clamped
import org.json.JSONArray
import java.util.UUID
import kotlinx.coroutines.flow.first

class AgentTeamRepository(private val database: AppDatabase) {
    private val dao = database.agentTeamDao()
    fun observeTeams() = dao.observeTeams()
    suspend fun getTeam(id: String) = dao.getTeam(id)

    suspend fun teamsUsingBot(botId: String): List<AgentTeamEntity> =
        observeTeams().first().filter { team ->
            team.captainBotId == botId || runCatching {
                val ids = JSONArray(team.memberBotIdsJson)
                (0 until ids.length()).any { ids.getString(it) == botId }
            }.getOrDefault(false)
        }

    suspend fun sessionIdsForTeam(teamId: String): List<String> =
        dao.observeSessions(teamId).first().map { it.id }

    suspend fun latestSessionForTeam(teamId: String): TeamSessionEntity? = dao.latestSession(teamId)

    /** Reuse the team session belonging to this unified-chat thread; serialize create-on-miss. */
    suspend fun getOrCreateChatSession(team: AgentTeamEntity, title: String): TeamSessionEntity = database.withTransaction {
        findSessionForTitle(dao.observeSessions(team.id).first(), title) ?: createSession(team, title)
    }

    suspend fun save(config: AgentTeamConfig): AgentTeamEntity {
        val value = config.clamped()
        val entity = AgentTeamEntity(value.id, value.name.trim(), value.description.trim(), value.orchestrationMode.name, value.captainBotId, JSONArray(value.memberBotIds).toString(), value.autoSendEnabled, value.requireApprovalForDestructiveTools, value.maxRounds, value.maxHopsPerTurn, value.maxTokensPerRun, value.maxCostUsdPerRun, value.perAgentTimeoutSec, value.showInternalDeliberationByDefault, value.createdAt, System.currentTimeMillis())
        dao.upsertTeam(entity)
        return entity
    }

    suspend fun createSession(team: AgentTeamEntity, title: String): TeamSessionEntity {
        val now = System.currentTimeMillis()
        return TeamSessionEntity(UUID.randomUUID().toString(), team.id, title, TeamSessionStatus.IDLE.name, null, 0, 0, 0.0, 0, 0, now, now).also { dao.upsertSession(it) }
    }

    suspend fun deleteTeam(id: String) = database.withTransaction {
        dao.deleteMessagesForTeam(id)
        dao.deleteBlackboardForTeam(id)
        dao.deleteSubtasksForTeam(id)
        dao.deleteTracesForTeam(id)
        dao.deleteSessionsForTeam(id)
        dao.deleteTeam(id)
    }

    fun config(entity: AgentTeamEntity): AgentTeamConfig? = runCatching {
        val parsedMembers = runCatching {
            JSONArray(entity.memberBotIdsJson).let { ids ->
                List(ids.length()) { index -> (ids.opt(index) as? String)?.trim().orEmpty() }
                    .filter { it.isNotEmpty() }.distinct()
            }
        }.getOrDefault(emptyList())
        val captain = entity.captainBotId.trim().takeIf { it.isNotEmpty() }
            ?: parsedMembers.firstOrNull()
            ?: error("Legacy team has no usable captain or member")
        val membersWithCaptain = (parsedMembers + captain).distinct()
        val memberBotIds = when {
            membersWithCaptain.size <= 6 -> membersWithCaptain
            captain in membersWithCaptain.take(6) -> membersWithCaptain.take(6)
            else -> listOf(captain) + membersWithCaptain.filterNot { it == captain }.take(5)
        }
        AgentTeamConfig(
        id = entity.id,
        name = entity.name,
        description = entity.description,
        orchestrationMode = runCatching { OrchestrationMode.valueOf(entity.orchestrationMode) }.getOrDefault(OrchestrationMode.DEBATE_4PHASE),
        captainBotId = captain,
        memberBotIds = memberBotIds,
        autoSendEnabled = entity.autoSendEnabled,
        requireApprovalForDestructiveTools = entity.requireApprovalForDestructiveTools,
        maxRounds = entity.maxRounds.coerceIn(1, 10),
        maxHopsPerTurn = entity.maxHopsPerTurn.coerceIn(1, 20),
        maxTokensPerRun = entity.maxTokensPerRun.coerceAtLeast(1),
        maxCostUsdPerRun = entity.maxCostUsdPerRun?.takeIf { it.isFinite() && it >= 0.0 },
        perAgentTimeoutSec = entity.perAgentTimeoutSec.coerceAtLeast(1),
        showInternalDeliberationByDefault = entity.showInternalDeliberationByDefault,
        createdAt = entity.createdAt,
        updatedAt = entity.updatedAt,
        )
    }.getOrNull()
}

internal fun findSessionForTitle(sessions: List<TeamSessionEntity>, title: String): TeamSessionEntity? =
    sessions.firstOrNull { it.title == title }
