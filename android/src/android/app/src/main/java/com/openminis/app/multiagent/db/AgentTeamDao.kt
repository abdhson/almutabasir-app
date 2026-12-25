package com.openminis.app.multiagent.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface AgentTeamDao {
    @Query("SELECT * FROM agent_teams ORDER BY updated_at DESC") fun observeTeams(): Flow<List<AgentTeamEntity>>
    @Query("SELECT * FROM agent_teams WHERE id = :id LIMIT 1") suspend fun getTeam(id: String): AgentTeamEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertTeam(team: AgentTeamEntity)
    @Query("DELETE FROM agent_teams WHERE id = :id") suspend fun deleteTeam(id: String)
    @Query("DELETE FROM team_messages WHERE session_id IN (SELECT id FROM team_sessions WHERE team_id = :teamId)") suspend fun deleteMessagesForTeam(teamId: String)
    @Query("DELETE FROM blackboard_entries WHERE session_id IN (SELECT id FROM team_sessions WHERE team_id = :teamId)") suspend fun deleteBlackboardForTeam(teamId: String)
    @Query("DELETE FROM team_subtasks WHERE session_id IN (SELECT id FROM team_sessions WHERE team_id = :teamId)") suspend fun deleteSubtasksForTeam(teamId: String)
    @Query("DELETE FROM team_run_traces WHERE session_id IN (SELECT id FROM team_sessions WHERE team_id = :teamId)") suspend fun deleteTracesForTeam(teamId: String)
    @Query("DELETE FROM team_sessions WHERE team_id = :teamId") suspend fun deleteSessionsForTeam(teamId: String)
    @Query("SELECT * FROM team_sessions WHERE id = :id LIMIT 1") suspend fun getSession(id: String): TeamSessionEntity?
    @Query("SELECT * FROM team_sessions WHERE id = :id LIMIT 1") fun observeSession(id: String): Flow<TeamSessionEntity?>
    @Query("SELECT * FROM team_sessions WHERE team_id = :teamId ORDER BY updated_at DESC") fun observeSessions(teamId: String): Flow<List<TeamSessionEntity>>
    @Query("SELECT * FROM team_sessions WHERE team_id = :teamId ORDER BY updated_at DESC LIMIT 1") suspend fun latestSession(teamId: String): TeamSessionEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertSession(session: TeamSessionEntity)
    /** Claim only an idle/terminal session; active_turn_id fences writes from older runs. */
    @Query("UPDATE team_sessions SET active_turn_id = :turnId, status = 'RUNNING', updated_at = :updatedAt WHERE id = :sessionId AND (status IN ('IDLE','COMPLETED','FAILED','CANCELLED') OR (status = 'INTERRUPTED' AND active_turn_id IS NOT NULL)) AND (active_turn_id IS NULL OR status = 'INTERRUPTED')")
    suspend fun claimSessionTurn(sessionId: String, turnId: String, updatedAt: Long): Int
    @Query("UPDATE team_sessions SET status = :status, current_round = :round, current_hop = :hop, updated_at = :updatedAt WHERE id = :sessionId AND active_turn_id = :turnId")
    suspend fun updateSessionStateForTurn(sessionId: String, turnId: String, status: String, round: Int, hop: Int, updatedAt: Long): Int
    @Query("UPDATE team_sessions SET updated_at = :updatedAt WHERE id = :sessionId AND active_turn_id = :turnId AND status IN ('RUNNING','PAUSED','AWAITING_APPROVAL')")
    suspend fun heartbeatSessionTurn(sessionId: String, turnId: String, updatedAt: Long): Int
    @Query("UPDATE team_sessions SET status = 'INTERRUPTED', updated_at = :updatedAt WHERE id = :sessionId AND active_turn_id = :turnId AND status IN ('RUNNING','PAUSED','AWAITING_APPROVAL') AND updated_at <= :staleBefore")
    suspend fun markSessionInterrupted(sessionId: String, turnId: String, staleBefore: Long, updatedAt: Long): Int
    @Query("UPDATE team_sessions SET active_turn_id = NULL, status = :status, current_round = :round, current_hop = :hop, updated_at = :updatedAt WHERE id = :sessionId AND active_turn_id = :turnId")
    suspend fun finishSessionTurn(sessionId: String, turnId: String, status: String, round: Int, hop: Int, updatedAt: Long): Int
    @Query("UPDATE team_sessions SET total_input_tokens = :inputTokens, total_output_tokens = :outputTokens, updated_at = :updatedAt WHERE id = :sessionId") suspend fun updateTokenTotals(sessionId: String, inputTokens: Int, outputTokens: Int, updatedAt: Long = System.currentTimeMillis())
    @Query("UPDATE team_sessions SET total_input_tokens = total_input_tokens + :inputTokens, total_output_tokens = total_output_tokens + :outputTokens, updated_at = :updatedAt WHERE id = :sessionId AND active_turn_id = :turnId") suspend fun incrementTokenTotalsForTurn(sessionId: String, turnId: String, inputTokens: Int, outputTokens: Int, updatedAt: Long = System.currentTimeMillis()): Int
    @Query("UPDATE team_sessions SET title = :title, updated_at = :updatedAt WHERE id = :sessionId") suspend fun renameSession(sessionId: String, title: String, updatedAt: Long = System.currentTimeMillis())
    @Query("DELETE FROM team_messages WHERE session_id = :sessionId") suspend fun deleteMessagesForSession(sessionId: String)
    @Query("SELECT * FROM team_messages WHERE session_id = :sessionId ORDER BY created_at ASC") suspend fun messages(sessionId: String): List<TeamMessageEntity>
    @Query("SELECT * FROM team_messages WHERE session_id = :sessionId ORDER BY created_at ASC") fun observeMessages(sessionId: String): Flow<List<TeamMessageEntity>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertMessage(message: TeamMessageEntity)
    /** Persist a message only while its turn still owns the session. */
    @Transaction
    suspend fun insertMessageForTurn(sessionId: String, turnId: String, message: TeamMessageEntity): Int {
        if (getSession(sessionId)?.activeTurnId != turnId) return 0
        insertMessage(message)
        return 1
    }
    @Query("SELECT * FROM team_messages WHERE session_id = :sessionId AND is_internal_deliberation = 0 ORDER BY created_at ASC") suspend fun visibleMessages(sessionId: String): List<TeamMessageEntity>
    @Query("SELECT * FROM blackboard_entries WHERE session_id = :sessionId ORDER BY updated_at ASC") suspend fun blackboard(sessionId: String): List<BlackboardEntryEntity>
    @Query("SELECT * FROM blackboard_entries WHERE session_id = :sessionId ORDER BY updated_at ASC") fun observeBlackboard(sessionId: String): Flow<List<BlackboardEntryEntity>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertBlackboard(entry: BlackboardEntryEntity)
    /** Atomically fence the agent response, its trace, and its blackboard updates. */
    @Transaction
    suspend fun persistAgentResponseForTurn(
        sessionId: String,
        turnId: String,
        trace: RunTraceEntity,
        message: TeamMessageEntity,
        updates: List<BlackboardEntryEntity>,
    ): Int {
        if (getSession(sessionId)?.activeTurnId != turnId) return 0
        insertRunTrace(trace)
        for (entry in updates) upsertBlackboard(entry)
        insertMessage(message)
        return 1
    }
    @Query("DELETE FROM blackboard_entries WHERE session_id = :sessionId") suspend fun clearBlackboard(sessionId: String)
    @Query("SELECT * FROM team_subtasks WHERE session_id = :sessionId ORDER BY rowid ASC") suspend fun subtasks(sessionId: String): List<TeamSubTaskEntity>
    @Query("SELECT * FROM team_subtasks WHERE session_id = :sessionId ORDER BY rowid ASC") fun observeSubtasks(sessionId: String): Flow<List<TeamSubTaskEntity>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsertSubtask(task: TeamSubTaskEntity)
    @Query("UPDATE team_subtasks SET status = :status, retry_count = :retryCount, result_artifact_key = :resultArtifactKey, error_message = :errorMessage WHERE id = :taskId") suspend fun updateSubtask(taskId: String, status: String, retryCount: Int, resultArtifactKey: String?, errorMessage: String?)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertRunTrace(trace: RunTraceEntity)
    /** Stale attempts cannot append traces after another turn has claimed the session. */
    @Transaction
    suspend fun insertRunTraceForTurn(sessionId: String, turnId: String, trace: RunTraceEntity): Int {
        if (getSession(sessionId)?.activeTurnId != turnId) return 0
        insertRunTrace(trace)
        return 1
    }
    @Query("SELECT * FROM team_run_traces WHERE session_id = :sessionId ORDER BY created_at ASC") suspend fun runTraces(sessionId: String): List<RunTraceEntity>
    @Query("SELECT * FROM team_run_traces WHERE session_id = :sessionId ORDER BY created_at ASC") fun observeRunTraces(sessionId: String): Flow<List<RunTraceEntity>>
    @Transaction
    suspend fun appendEvent(session: TeamSessionEntity, message: TeamMessageEntity, updates: List<BlackboardEntryEntity>) {
        upsertSession(session)
        insertMessage(message)
        for (entry in updates) upsertBlackboard(entry)
    }
}
