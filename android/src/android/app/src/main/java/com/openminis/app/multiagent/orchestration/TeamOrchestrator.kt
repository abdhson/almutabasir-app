package com.openminis.app.multiagent.orchestration

import com.openminis.app.data.db.AppDatabase
import com.openminis.app.multiagent.db.*
import com.openminis.app.multiagent.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.currentCoroutineContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

fun interface AgentInvoker { suspend fun invoke(request: AgentInvocation): AgentInvocationResult }
typealias AgentInvocationResult = com.openminis.app.multiagent.model.AgentInvocationResult

internal fun hasSuccessfulTeamResponse(envelopes: List<TeamEnvelope>): Boolean =
    envelopes.any { it.kind != MessageKind.ERROR && it.message.isNotBlank() }

data class TeamRunResult(val sessionId: String, val finalEnvelope: TeamEnvelope?, val traces: List<AgentRunTrace>)
data class PendingToolAction(
    val id: String,
    val sessionId: String,
    val turnId: String,
    val botId: String,
    val call: ToolCallRequest,
    val note: String? = null,
    internal val completion: CompletableDeferred<ToolApproval> = CompletableDeferred(),
)

data class ToolApproval(val approved: Boolean, val result: String? = null, val note: String? = null)

class TeamOrchestrator(
    private val database: AppDatabase,
    private val toolPolicy: TeamToolPolicy = TeamToolPolicy(TeamToolPolicy.DEFAULT_DESTRUCTIVE_TOOL_IDS, true),
    private val executeApprovedTool: suspend (ToolCallRequest) -> String = { "Tool execution is not configured" },
) {
    private val dao = database.agentTeamDao()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val controls = ConcurrentHashMap<String, ControlState>()
    private val pending = ConcurrentHashMap<String, PendingToolAction>()
    private val activeRuns = ConcurrentHashMap<String, Job>()

    fun pause(sessionId: String) { controls.getOrPut(sessionId) { ControlState() }.paused = true; scope.launch { dao.updateSessionState(sessionId, TeamSessionStatus.PAUSED.name, 0, 0, System.currentTimeMillis()) } }
    fun resume(sessionId: String) { controls.getOrPut(sessionId) { ControlState() }.signal(); controls[sessionId]?.paused = false }
    fun cancel(sessionId: String) { controls.getOrPut(sessionId) { ControlState() }.cancelled = true; controls[sessionId]?.signal() }
    fun interruptWithUserMessage(sessionId: String, message: String) { controls.getOrPut(sessionId) { ControlState() }.interruption = message; controls[sessionId]?.paused = false; controls[sessionId]?.signal() }
    fun pendingActions(sessionId: String): List<PendingToolAction> = pending.values.filter { it.sessionId == sessionId }

    fun close() {
        activeRuns.values.forEach { it.cancel() }
        activeRuns.clear()
        pending.clear()
        controls.clear()
        scope.cancel()
    }

    suspend fun approvePendingAction(actionId: String, note: String? = null): String? {
        val action = pending.remove(actionId) ?: return null
        return try {
            val result = executeApprovedTool(action.call)
            dao.insertRunTrace(RunTraceEntity(UUID.randomUUID().toString(), action.sessionId, action.turnId, action.botId, "[]", "tool_approved", System.currentTimeMillis(), 0, 0, 0, null, JSONObject().put("tool", action.call.toolId).put("note", note).toString()))
            action.completion.complete(ToolApproval(true, result, note))
            result
        } catch (error: CancellationException) {
            action.completion.complete(ToolApproval(false, note = "تم إلغاء تنفيذ الأداة"))
            throw error
        } catch (error: Exception) {
            action.completion.complete(ToolApproval(false, note = "فشل تنفيذ الأداة: ${error.message.orEmpty()}"))
            null
        }
    }
    suspend fun rejectPendingAction(actionId: String, note: String? = null) {
        val action = pending.remove(actionId) ?: return
        dao.insertRunTrace(RunTraceEntity(UUID.randomUUID().toString(), action.sessionId, action.turnId, action.botId, "[]", "tool_rejected", System.currentTimeMillis(), 0, 0, 0, note, JSONObject().put("tool", action.call.toolId).toString()))
        action.completion.complete(ToolApproval(false, note = note))
    }

    fun runTurn(
        config: AgentTeamConfig, sessionId: String, userPrompt: String, botPrompts: Map<String, String>, invoker: AgentInvoker,
        allowedToolsByBot: Map<String, Set<String>> = emptyMap(), subTasks: List<TeamSubTaskSpec> = emptyList(), fallbackModelId: String? = null,
        modelIdsByBot: Map<String, String> = emptyMap(),
    ): Flow<AgentRunTrace> = flow {
        activeRuns[sessionId]?.cancel()
        val currentRun = currentCoroutineContext()[Job]
        if (currentRun != null) activeRuns[sessionId] = currentRun
        val safeConfig = config.clamped(); val safety = TeamSafety(safeConfig); val contextBuilder = TeamContextBuilder(); val turnId = UUID.randomUUID().toString()
        val state = controls.getOrPut(sessionId) { ControlState() }; state.cancelled = false; state.interruption = null; safety.resetTurn()
        val mailbox = safeConfig.memberBotIds.associateWith { Channel<ActorMessage>(Channel.BUFFERED) }
        val actors = mailbox.mapValues { (botId, channel) -> scope.launch {
            for (message in channel) {
                checkpoint(sessionId, state)
                val started = System.currentTimeMillis()
                try {
                    val prompt = contextBuilder.build(botPrompts[botId].orEmpty(), OUTPUT_CONTRACT, dao.blackboard(sessionId), dao.messages(sessionId), allowedToolsByBot[botId].orEmpty())
                    val effectivePrompt = state.interruption?.also { state.interruption = null } ?: message.prompt
                    val request = AgentInvocation(
                        botId = botId,
                        systemPrompt = prompt,
                        userPrompt = effectivePrompt,
                        allowedToolIds = allowedToolsByBot[botId].orEmpty(),
                        timeoutMs = safeConfig.perAgentTimeoutSec * 1_000L,
                        modelId = modelIdsByBot[botId],
                        fallbackModelId = fallbackModelId,
                        maxTokens = 1_536.coerceAtMost(safeConfig.maxTokensPerRun),
                    )
                    val result = invokeWithRetry(invoker, request)
                    var envelope = TeamOutputParser.parse(result.rawText)
                    val tokenDecision = safety.recordTokens(result.inputTokens, result.outputTokens)
                    val loopDecision = safety.recordEnvelope(botId, envelope)
                    val unauthorized = result.toolCalls.firstOrNull { !toolPolicy.allows(it.toolId, request.allowedToolIds) }
                    val destructive = result.toolCalls.firstOrNull { toolPolicy.allows(it.toolId, request.allowedToolIds) && toolPolicy.isDestructive(it.toolId) }
                    val toolApproval = destructive?.let { safety.beforeTool(it.toolId, toolPolicy.isDestructive(it.toolId)) }
                    val decision = when {
                        unauthorized != null -> TeamSafety.Decision(false, reason = "Tool ${unauthorized.toolId} is not allowed for this bot")
                        !tokenDecision.allowed -> tokenDecision
                        !loopDecision.allowed -> loopDecision
                        destructive != null && toolApproval?.awaitingApproval == true -> {
                            val action = PendingToolAction(UUID.randomUUID().toString(), sessionId, turnId, botId, destructive)
                            pending[action.id] = action
                            updateStatus(sessionId, TeamSessionStatus.AWAITING_APPROVAL, 0, 0)
                            val approval = try {
                                withTimeout(10 * 60 * 1_000L) { action.completion.await() }
                            } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                                action.completion.complete(ToolApproval(false, note = "انتهت مهلة الموافقة"))
                                throw timeout
                            } finally {
                                pending.remove(action.id, action)
                            }
                            envelope = envelope.copy(
                                kind = MessageKind.TOOL_RESULT,
                                message = if (approval.approved) approval.result.orEmpty() else "تم رفض تنفيذ الأداة: ${approval.note.orEmpty()}",
                                done = !approval.approved,
                            )
                            TeamSafety.Decision(approval.approved, reason = if (approval.approved) null else "Human approval rejected")
                        }
                        envelope.needsHumanApproval -> TeamSafety.Decision(false, awaitingApproval = true, reason = "Agent requested human approval")
                        else -> TeamSafety.Decision(true)
                    }
                    val trace = AgentRunTrace(sessionId, turnId, botId, envelope.mentions, "agent_response", started, result.latencyMs, result.inputTokens, result.outputTokens, decision.reason, JSONObject().put("model", result.modelUsed).toString())
                    val actorResult = ActorResult(envelope, decision, trace)
                    runCatching { persistTrace(trace) }
                    runCatching { persistResponse(sessionId, turnId, botId, message, envelope, result) }
                    message.reply.complete(actorResult)
                } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) {
                    val trace = AgentRunTrace(sessionId, turnId, botId, emptyList(), "agent_error", started, System.currentTimeMillis() - started, error = error.message)
                    val actorResult = ActorResult(TeamEnvelope(MessageKind.ERROR, "agent failure", error.message ?: "فشل الوكيل"), TeamSafety.Decision(false, reason = error.message), trace)
                    runCatching { persistTrace(trace) }
                    message.reply.complete(actorResult)
                }
            }
        }}
        try {
            persistUserPrompt(sessionId, turnId, userPrompt)
            val results = when (safeConfig.orchestrationMode) {
                OrchestrationMode.PIPELINE_SEQUENTIAL -> runPipeline(safeConfig, mailbox, userPrompt, safety, sessionId, state)
                OrchestrationMode.GROUP_CHAT_MENTION -> runMentionChat(safeConfig, mailbox, userPrompt, safety, sessionId, state)
                OrchestrationMode.ORCHESTRATOR_WORKER -> runWorkers(safeConfig, mailbox, userPrompt, safety, sessionId, state, subTasks, turnId)
                OrchestrationMode.DEBATE_4PHASE -> runDebate(safeConfig, mailbox, userPrompt, safety, sessionId, state)
            }
            results.forEach { emit(it.trace) }
            val inputTokens = results.sumOf { it.trace.inputTokens }
            val outputTokens = results.sumOf { it.trace.outputTokens }
            dao.updateTokenTotals(sessionId, inputTokens, outputTokens)
            val successfulResponses = results.filter { it.decision.allowed && hasSuccessfulTeamResponse(listOf(it.envelope)) }
            if (successfulResponses.isEmpty()) {
                val reason = results.firstNotNullOfOrNull { it.trace.error }
                    ?: "لم يرد أي بوت على الطلب"
                val errorText = "فشل تشغيل الفريق: $reason"
                dao.insertMessage(TeamMessageEntity(UUID.randomUUID().toString(), sessionId, turnId, SenderType.SYSTEM.name, null, "[]", MessageKind.ERROR.name, errorText, null, false, 0, 0, null, inputTokens, outputTokens, null, null, TeamMessageStatus.FAILED.name, System.currentTimeMillis()))
                updateStatus(sessionId, TeamSessionStatus.FAILED, safeConfig.maxRounds, results.size)
                return@flow
            }
            val status = when { state.cancelled -> TeamSessionStatus.CANCELLED; results.any { it.decision.awaitingApproval } -> TeamSessionStatus.AWAITING_APPROVAL; else -> TeamSessionStatus.COMPLETED }
            updateStatus(sessionId, status, safeConfig.maxRounds, results.size)
            val complete = AgentRunTrace(sessionId, turnId, "orchestrator", emptyList(), "run_complete", System.currentTimeMillis(), 0)
            persistTrace(complete); emit(complete)
        } catch (cancelled: CancellationException) { updateStatus(sessionId, TeamSessionStatus.CANCELLED, 0, 0); throw cancelled
        } catch (error: Exception) { updateStatus(sessionId, TeamSessionStatus.FAILED, 0, 0); throw error
        } finally {
            mailbox.values.forEach { it.close() }
            actors.values.forEach { it.cancel() }
            pending.values.filter { it.sessionId == sessionId }.forEach { action ->
                action.completion.complete(ToolApproval(false, note = "انتهت الجولة"))
                pending.remove(action.id, action)
            }
            controls.remove(sessionId)
            if (currentRun != null) activeRuns.remove(sessionId, currentRun)
        }
    }

    private suspend fun invokeWithRetry(invoker: AgentInvoker, request: AgentInvocation): AgentInvocationResult {
        var attempt = 0
        while (true) try { return withTimeout(request.timeoutMs) { invoker.invoke(request) } } catch (e: Throwable) {
            if (e is CancellationException) throw e
            val retryable = (e as? com.openminis.app.data.model.LLMError)?.isRetryable == true ||
                e.message?.contains("429") == true || Regex("\\b5\\d{2}\\b").containsMatchIn(e.message.orEmpty())
            if (!retryable || ++attempt >= 3) throw e
            delay((250L * (1L shl (attempt - 1))).coerceAtMost(4_000L))
        }
    }

    private suspend fun runDebate(
        c: AgentTeamConfig,
        mailboxes: Map<String, Channel<ActorMessage>>,
        prompt: String,
        safety: TeamSafety,
        sessionId: String,
        state: ControlState,
    ): List<ActorResult> {
        val output = mutableListOf<ActorResult>()
        val workers = c.memberBotIds.filter { it != c.captainBotId }
        for (round in 1..c.maxRounds) {
            checkpoint(sessionId, state)
            if (!safety.beforeRound(round).allowed) break
            val responses = coroutineScope {
                workers.map { botId ->
                    async { dispatch(mailboxes.getValue(botId), prompt, safety, sessionId, state) }
                }.awaitAll()
            }
            output += responses
            if (responses.any { !it.decision.allowed }) break
        }
        output += dispatch(
            mailboxes.getValue(c.captainBotId),
            "Synthesize the team findings for: $prompt",
            safety,
            sessionId,
            state,
        )
        return output
    }

    private suspend fun runPipeline(
        c: AgentTeamConfig,
        mailboxes: Map<String, Channel<ActorMessage>>,
        prompt: String,
        safety: TeamSafety,
        sessionId: String,
        state: ControlState,
    ): List<ActorResult> {
        val output = mutableListOf<ActorResult>()
        var carry = prompt
        for (botId in c.memberBotIds) {
            val response = dispatch(mailboxes.getValue(botId), carry, safety, sessionId, state)
            output += response
            carry = response.envelope.message
            if (!response.decision.allowed) break
        }
        return output
    }

    private suspend fun runMentionChat(
        c: AgentTeamConfig,
        mailboxes: Map<String, Channel<ActorMessage>>,
        prompt: String,
        safety: TeamSafety,
        sessionId: String,
        state: ControlState,
    ): List<ActorResult> {
        val output = mutableListOf<ActorResult>()
        var nextBotId = c.captainBotId
        var currentPrompt = prompt
        repeat(c.maxHopsPerTurn) {
            checkpoint(sessionId, state)
            if (!safety.beforeHop().allowed) return@repeat
            val response = dispatch(mailboxes.getValue(nextBotId), currentPrompt, safety, sessionId, state)
            output += response
            if (!response.decision.allowed || response.envelope.done) return output
            nextBotId = response.envelope.mentions
                .firstOrNull { it.removePrefix("@") in c.memberBotIds }
                ?.removePrefix("@")
                ?: return output
            currentPrompt = response.envelope.message
        }
        return output
    }

    private suspend fun runWorkers(c: AgentTeamConfig, m: Map<String, Channel<ActorMessage>>, p: String, s: TeamSafety, sid: String, st: ControlState, supplied: List<TeamSubTaskSpec>, turnId: String): List<ActorResult> {
        val tasks = if (supplied.isNotEmpty()) supplied else c.memberBotIds.filter { it != c.captainBotId }.map { TeamSubTaskSpec(assignedBotId = it, title = "Worker $it", instructions = p) }
        require(tasks.map { it.id }.distinct().size == tasks.size) { "DAG contains duplicate task ids" }
        val taskIds = tasks.map { it.id }.toSet()
        require(tasks.all { task -> task.dependsOnTaskIds.all { it in taskIds && it != task.id } }) {
            "DAG contains a missing or self dependency"
        }
        tasks.forEach { task ->
            dao.upsertSubtask(
                TeamSubTaskEntity(
                    id = task.id,
                    sessionId = sid,
                    turnId = turnId,
                    parentTaskId = null,
                    assignedBotId = task.assignedBotId,
                    title = task.title,
                    instructions = task.instructions,
                    expectedOutputFormat = "text",
                    dependsOnTaskIdsJson = JSONArray(task.dependsOnTaskIds).toString(),
                    status = SubTaskStatus.PENDING.name,
                    resultArtifactKey = null,
                    retryCount = 0,
                    maxRetries = task.maxRetries,
                    errorMessage = null,
                ),
            )
        }
        val done = mutableSetOf<String>(); val output = mutableListOf<ActorResult>(); val remaining = tasks.toMutableList()
        while (remaining.isNotEmpty()) { checkpoint(sid, st); val ready = remaining.filter { it.dependsOnTaskIds.all(done::contains) }; if (ready.isEmpty()) error("DAG has a cycle or missing dependency")
            val wave: List<ActorResult> = coroutineScope {
                ready.map { task ->
                    async { dispatchWorkerWithRetry(task, m, s, sid, st) }
                }.awaitAll()
            }
            output.addAll(wave)
            ready.forEach { done += it.id; remaining.remove(it) }
        }
        output += dispatch(m.getValue(c.captainBotId), "Review worker outputs and provide the final answer for: $p", s, sid, st)
        return output
    }

    private suspend fun dispatchWorkerWithRetry(
        task: TeamSubTaskSpec,
        mailboxes: Map<String, Channel<ActorMessage>>,
        safety: TeamSafety,
        sessionId: String,
        state: ControlState,
    ): ActorResult {
        var attempt = 0
        while (true) {
            try {
                val workerMailbox = mailboxes[task.assignedBotId]
                    ?: error("No mailbox for worker ${task.assignedBotId}")
                val result = dispatch(workerMailbox, task.instructions, safety, sessionId, state)
                dao.updateSubtask(task.id, SubTaskStatus.DONE.name, attempt, task.id, null)
                return result
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                if (++attempt > task.maxRetries) {
                    dao.updateSubtask(task.id, SubTaskStatus.FAILED.name, attempt, null, error.message)
                    throw error
                }
                dao.updateSubtask(task.id, SubTaskStatus.RETRYING.name, attempt, null, error.message)
                delay(safety.retryDelayMs(attempt - 1))
            }
        }
        throw IllegalStateException("Worker retry loop ended unexpectedly")
    }

    private suspend fun dispatch(channel: Channel<ActorMessage>, prompt: String, safety: TeamSafety, sessionId: String, state: ControlState): ActorResult {
        checkpoint(sessionId, state)
        val reply = CompletableDeferred<ActorResult>()
        channel.send(ActorMessage(prompt, reply))
        return withTimeout(120_000L) { reply.await() }
    }
    private suspend fun checkpoint(sessionId: String, state: ControlState) {
        if (state.cancelled) throw CancellationException("team cancelled")
        while (state.paused && !state.cancelled) state.awaitResume()
        if (state.cancelled) throw CancellationException("team cancelled")
    }
    private suspend fun persistTrace(trace: AgentRunTrace) { dao.insertRunTrace(RunTraceEntity(UUID.randomUUID().toString(), trace.sessionId, trace.turnId, trace.actorBotId, JSONArray(trace.targetBotIds).toString(), trace.event, trace.startedAt, trace.durationMs, trace.inputTokens, trace.outputTokens, trace.error, trace.metadataJson)) }
    private suspend fun persistUserPrompt(sessionId: String, turnId: String, prompt: String) = dao.insertMessage(TeamMessageEntity(UUID.randomUUID().toString(), sessionId, turnId, SenderType.USER.name, null, "[]", MessageKind.USER_PROMPT.name, prompt, null, false, 0, 0, null, 0, 0, null, null, TeamMessageStatus.SENT.name, System.currentTimeMillis()))
    private suspend fun persistResponse(sessionId: String, turnId: String, botId: String, request: ActorMessage, envelope: TeamEnvelope, result: AgentInvocationResult) { envelope.blackboardUpdates.map { BlackboardEntryEntity(UUID.randomUUID().toString(), sessionId, it.key, it.category.name, JSONObject.quote(it.value), botId, 1, System.currentTimeMillis()) }.forEach { dao.upsertBlackboard(it) }; dao.insertMessage(TeamMessageEntity(UUID.randomUUID().toString(), sessionId, turnId, SenderType.AGENT.name, botId, JSONArray(envelope.mentions).toString(), envelope.kind.name, envelope.message, JSONObject().put("summary", envelope.summary).toString(), !envelope.done, 0, 0, result.modelUsed, result.inputTokens, result.outputTokens, result.latencyMs, null, TeamMessageStatus.SENT.name, System.currentTimeMillis())) }
    private suspend fun updateStatus(sessionId: String, status: TeamSessionStatus, round: Int, hop: Int) = dao.updateSessionState(sessionId, status.name, round, hop, System.currentTimeMillis())
    private data class ActorMessage(val prompt: String, val reply: CompletableDeferred<ActorResult>)
    private data class ActorResult(val envelope: TeamEnvelope, val decision: TeamSafety.Decision, val trace: AgentRunTrace)
    private class ControlState {
        @Volatile var paused = false
        @Volatile var cancelled = false
        @Volatile var interruption: String? = null
        private val resumeLock = Any()
        private var resume = CompletableDeferred<Unit>()

        suspend fun awaitResume() {
            val waiter = synchronized(resumeLock) { resume }
            waiter.await()
        }

        fun signal() {
            synchronized(resumeLock) {
                if (!resume.isCompleted) resume.complete(Unit)
                resume = CompletableDeferred()
            }
        }
    }
    companion object { private const val OUTPUT_CONTRACT = "Return JSON with kind, summary, message, mentions, blackboard_updates, needs_human_approval, confidence, done." }
}
