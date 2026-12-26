package com.openminis.app.multiagent.orchestration

import com.openminis.app.data.db.AppDatabase
import com.openminis.app.multiagent.db.*
import com.openminis.app.multiagent.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

fun interface AgentInvoker { suspend fun invoke(request: AgentInvocation): AgentInvocationResult }
typealias AgentInvocationResult = com.openminis.app.multiagent.model.AgentInvocationResult

internal fun hasSuccessfulTeamResponse(envelopes: List<TeamEnvelope>): Boolean =
    envelopes.any { it.kind != MessageKind.ERROR && it.message.isNotBlank() }

/** Match the whole utterance, never a greeting prefix on a substantive request. */
internal fun isSimpleTeamGreeting(prompt: String): Boolean {
    val normalized = normalizeTeamText(prompt)
    return normalized in setOf("مرحبا", "مرحباً", "هلا", "سلام", "شكرا", "شكرًا", "شكراً", "شكراً لك", "شكرا لك", "كيفكن", "كيفكم", "كيفك", "شلونكم", "شلونك", "اخباركم", "أخباركم", "مساء الخير", "صباح الخير", "يسلمو", "تمام")
}

internal fun isSimpleTeamRosterQuestion(prompt: String): Boolean {
    val normalized = normalizeTeamText(prompt).lowercase()
    return normalized in setOf("مين معي", "مين معي حاليا", "مين انتو", "شو ادواركم", "عرفوني على حالكم", "اعضاء الفريق", "مين بالفريق", "who is here") ||
        (normalized.contains("مين") && (normalized.contains("معي") || normalized.contains("انتو") || normalized.contains("بالفريق"))) ||
        (normalized.contains("شو") && normalized.contains("ادوار"))
}

internal fun normalizeTeamText(prompt: String): String = Normalizer.normalize(prompt, Normalizer.Form.NFKC)
    .replace(Regex("[\\p{M}ـ]"), "")
    .replace(Regex("[\\p{P}\\p{S}]"), " ")
    .trim().replace(Regex("\\s+"), " ")

internal fun isLightTeamChat(prompt: String): Boolean {
    val normalized = normalizeTeamText(prompt).lowercase()
    return normalized.split(' ').size <= 8 && normalized.startsWith("طيب") &&
        !normalized.contains("كود") && !normalized.contains("قارن") && !normalized.contains("حلل")
}

internal fun normalizeTeamMessage(message: String): String = Normalizer.normalize(message, Normalizer.Form.NFKC)
    .replace(Regex("[\\p{M}ـ]"), "")
    .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا').replace('ة', 'ه').replace('ى', 'ي')
    .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
    .trim().replace(Regex("\\s+"), " ").lowercase()

private fun isSimpleTeamThanks(prompt: String): Boolean =
    Normalizer.normalize(prompt, Normalizer.Form.NFKC).replace(Regex("[\\p{M}ـ]"), "").contains("شكر")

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

class TeamOrchestrator internal constructor(
    private val dao: AgentTeamDao,
    private val toolPolicy: TeamToolPolicy = TeamToolPolicy(TeamToolPolicy.DEFAULT_DESTRUCTIVE_TOOL_IDS, true),
    private val executeApprovedTool: suspend (ToolCallRequest) -> String = { "Tool execution is not configured" },
) {
    constructor(
        database: AppDatabase,
        toolPolicy: TeamToolPolicy = TeamToolPolicy(TeamToolPolicy.DEFAULT_DESTRUCTIVE_TOOL_IDS, true),
        executeApprovedTool: suspend (ToolCallRequest) -> String = { "Tool execution is not configured" },
    ) : this(database.agentTeamDao(), toolPolicy, executeApprovedTool)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val controls = ConcurrentHashMap<String, ControlState>()
    private val pending = ConcurrentHashMap<String, PendingToolAction>()
    private val activeRuns = ConcurrentHashMap<String, Job>()
    private val runLocks = ConcurrentHashMap<String, Mutex>()
    private val activeHandlesBySession = ConcurrentHashMap<String, MutableStateFlow<List<String>>>()

    fun activeHandles(sessionId: String): MutableStateFlow<List<String>> =
        activeHandlesBySession.getOrPut(sessionId) { MutableStateFlow(emptyList()) }

    fun pause(sessionId: String) = changeControl(sessionId) { it.paused.value = true }
    fun resume(sessionId: String) = changeControl(sessionId) { it.paused.value = false }
    fun cancel(sessionId: String) {
        changeControl(sessionId) { it.cancelled = true; it.paused.value = false }
        activeRuns[sessionId]?.cancel(CancellationException("team cancelled"))
    }
    fun interruptWithUserMessage(sessionId: String, message: String) = changeControl(sessionId) {
        it.interruption = message
        it.paused.value = false
    }
    fun pendingActions(sessionId: String): List<PendingToolAction> = pending.values.filter { it.sessionId == sessionId }

    /** Provider usage snapshots are cumulative within one invocation attempt, not per-chunk deltas. */
    suspend fun recordStreamingUsage(
        sessionId: String,
        turnId: String,
        invocationKey: String,
        attempt: Int,
        inputTokens: Int,
        outputTokens: Int,
    ) {
        val state = controls[sessionId] ?: return
        if (state.turnId != turnId) return
        accountUsage(sessionId, state, "$invocationKey:$attempt", inputTokens, outputTokens)
    }

    private suspend fun accountUsage(sessionId: String, state: ControlState, invocationAttemptKey: String, input: Int, output: Int) {
        state.usage.withLock {
            val previous = state.usageByInvocationAttempt[invocationAttemptKey] ?: (0 to 0)
            val next = input.coerceAtLeast(previous.first) to output.coerceAtLeast(previous.second)
            val inputDelta = next.first - previous.first
            val outputDelta = next.second - previous.second
            if (inputDelta != 0 || outputDelta != 0) {
                if (dao.incrementTokenTotalsForTurn(sessionId, state.turnId, inputDelta, outputDelta) != 1) return
                state.addTokens(inputDelta, outputDelta)
                state.usageByInvocationAttempt[invocationAttemptKey] = next
            }
        }
    }

    private fun changeControl(sessionId: String, change: (ControlState) -> Unit) {
        val state = controls[sessionId] ?: return
        synchronized(state) {
            if (state.terminalStatus != null) return
            change(state)
        }
        scope.launch {
            try { updateStatus(sessionId, state) }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                // A failed state write must fail the run, not leave the UI claiming success.
                state.controlFailure = error
                activeRuns[sessionId]?.cancel(CancellationException("Session state persistence failed", error))
            }
        }
    }

    fun close() {
        activeRuns.values.forEach { it.cancel() }
        scope.cancel()
    }

    suspend fun approvePendingAction(actionId: String, note: String? = null): String? {
        val action = pending.remove(actionId) ?: return null
        val result = try {
            executeApprovedTool(action.call)
        } catch (error: CancellationException) {
            action.completion.cancel(error)
            throw error
        } catch (error: Exception) {
            action.completion.complete(ToolApproval(false, note = "فشل تنفيذ الأداة: ${error.message.orEmpty()}"))
            return null
        }
        try {
            persistTrace(AgentRunTrace(action.sessionId, action.turnId, action.botId, emptyList(), "tool_approved", System.currentTimeMillis(), 0, metadataJson = JSONObject().put("tool", action.call.toolId).put("note", note).toString()))
        } catch (error: Exception) {
            action.completion.completeExceptionally(error)
            throw error
        }
        action.completion.complete(ToolApproval(true, result, note))
        return result
    }

    suspend fun rejectPendingAction(actionId: String, note: String? = null) {
        val action = pending.remove(actionId) ?: return
        try {
            persistTrace(AgentRunTrace(action.sessionId, action.turnId, action.botId, emptyList(), "tool_rejected", System.currentTimeMillis(), 0, error = note, metadataJson = JSONObject().put("tool", action.call.toolId).toString()))
            action.completion.complete(ToolApproval(false, note = note))
        } catch (error: Exception) {
            action.completion.completeExceptionally(error)
            throw error
        }
    }

    fun runTurn(
        config: AgentTeamConfig, sessionId: String, userPrompt: String, botPrompts: Map<String, String>, invoker: AgentInvoker,
        allowedToolsByBot: Map<String, Set<String>> = emptyMap(), subTasks: List<TeamSubTaskSpec> = emptyList(), fallbackModelId: String? = null,
        modelIdsByBot: Map<String, String> = emptyMap(),
        identitiesByBot: Map<String, TeamAgentIdentity>,
        memorySummaryByBot: Map<String, String> = emptyMap(),
        resumeFromTurnId: String? = null,
    ): Flow<AgentRunTrace> = channelFlow {
        val currentRun = currentCoroutineContext()[Job]
        runLocks.getOrPut(sessionId) { Mutex() }.withLock {
            activeRuns[sessionId]?.cancelAndJoin()
            currentCoroutineContext().ensureActive()
            if (currentRun != null) activeRuns[sessionId] = currentRun
        }
        val safeConfig = config.clamped()
        val safety = TeamSafety(safeConfig)
        val contextBuilder = TeamContextBuilder()
        val turnId = UUID.randomUUID().toString()
        val resumedFinalBots = resumeFromTurnId?.let { oldTurn ->
            dao.messages(sessionId).asSequence()
                .filter { it.turnId == oldTurn && it.senderType == SenderType.AGENT.name && it.messageKind == MessageKind.FINAL.name && it.status == TeamMessageStatus.SENT.name }
                .mapNotNull { it.senderBotId }
                .toSet()
        }.orEmpty()
        if (dao.claimSessionTurn(sessionId, turnId, System.currentTimeMillis()) != 1) {
            if (currentRun != null) activeRuns.remove(sessionId, currentRun)
            throw IllegalStateException("الجلسة قيد التشغيل أو لم تعد متاحة؛ أعد فتحها ثم حاول مجدداً")
        }
        val simpleGreeting = isSimpleTeamGreeting(userPrompt)
        val simpleRoster = isSimpleTeamRosterQuestion(userPrompt)
        val lightChat = isLightTeamChat(userPrompt)
        val simpleRequest = simpleGreeting || simpleRoster || lightChat
        val effectiveMaxTokensPerRun = if (containsAllMention(userPrompt)) {
            maxOf(safeConfig.maxTokensPerRun, ALL_MENTION_MIN_TOKEN_BUDGET)
        } else safeConfig.maxTokensPerRun
        val state = ControlState(
            effectiveMaxTokensPerRun, safeConfig.perAgentTimeoutSec * 1_000L, identitiesByBot,
            safeConfig.maxApiCallsPerRun, safeConfig.maxRetriesPerRun, safeConfig.maxDurationSec * 1_000L,
        )
        state.turnId = turnId
        controls[sessionId] = state
        val heartbeat = launch {
            while (true) {
                delay(20_000L)
                if (controls[sessionId] !== state) break
                dao.heartbeatSessionTurn(sessionId, turnId, System.currentTimeMillis())
            }
        }
        val mailbox = safeConfig.memberBotIds.associateWith { Channel<ActorMessage>(Channel.BUFFERED) }
        val actors = mailbox.mapValues { (botId, channel) -> launch {
            for (message in channel) {
                try {
                    checkpoint(state)
                    val started = System.currentTimeMillis()
                    val contract = OUTPUT_CONTRACT + when {
                        simpleGreeting -> SIMPLE_GREETING_CONTRACT
                        simpleRoster -> ROSTER_CONTRACT
                        lightChat -> LIGHT_CHAT_CONTRACT
                        else -> ""
                    }
                    val effectivePrompt = synchronized(state) { state.interruption?.also { state.interruption = null } } ?: message.prompt
                    val reservation = state.reserveTokens(when {
                        simpleGreeting -> 128
                        simpleRoster -> 768
                        lightChat -> 256
                        else -> 1_536
                    })
                    if (reservation == 0) {
                        state.stopReason = ControlState.TOKEN_BUDGET_EXCEEDED
                        val trace = AgentRunTrace(sessionId, turnId, botId, emptyList(), "budget_exhausted", started, 0, error = state.stopReason)
                        persistTrace(trace)
                        send(trace)
                        message.reply.complete(ActorResult(TeamEnvelope(MessageKind.ERROR, "token budget", "تم بلوغ حد رموز التشغيل"), TeamSafety.Decision(false, reason = trace.error), trace))
                        continue
                    }
                    val history = dao.messages(sessionId)
                    val prompt = contextBuilder.build(
                        botSystemPrompt = botPrompts[botId].orEmpty(),
                        outputContract = contract,
                        blackboard = dao.blackboard(sessionId),
                        relevantMessages = history,
                        allowedToolIds = if (simpleRequest) emptySet() else allowedToolsByBot[botId].orEmpty(),
                        memorySummary = memorySummaryByBot[botId],
                        identity = identitiesByBot[botId],
                        currentRequest = effectivePrompt,
                        latestDirectOutput = message.prompt.takeIf { it != userPrompt },
                        currentTurnId = turnId,
                        expectedOutputTokens = reservation,
                    )
                    val invocationKey = "${state.turnId}:${message.round}:${message.hop}:$botId"
                    var latestAttempt = 1
                    val request = AgentInvocation(botId, prompt, effectivePrompt,
                        if (simpleRequest) emptySet() else allowedToolsByBot[botId].orEmpty(),
                        minOf(safeConfig.perAgentTimeoutSec * 1_000L, state.remainingDurationMs()), modelIdsByBot[botId], fallbackModelId, reservation,
                        onAttemptStart = { attempt, isRetry -> latestAttempt = attempt; state.claimApiAttempt(isRetry) },
                        onAttemptTrace = { attempt, modelId, event, reason ->
                            val attemptTrace = AgentRunTrace(sessionId, turnId, botId, emptyList(), event, System.currentTimeMillis(), 0,
                                error = reason, metadataJson = JSONObject().put("attempt", attempt).put("model", modelId).toString())
                            persistTrace(attemptTrace)
                            send(attemptTrace)
                        },
                        onUsage = { attempt, input, output ->
                            recordStreamingUsage(sessionId, turnId, invocationKey, attempt, input, output)
                        })
                    val result = try {
                        val startedTrace = AgentRunTrace(sessionId, turnId, botId, emptyList(), "agent_started", started, 0)
                        persistTrace(startedTrace)
                        send(startedTrace)
                        invoker.invoke(request)
                    } catch (error: CancellationException) {
                        state.releaseTokens(reservation)
                        throw error
                    } catch (error: Exception) {
                        state.releaseTokens(reservation)
                        val trace = AgentRunTrace(sessionId, turnId, botId, emptyList(), "agent_error", started, System.currentTimeMillis() - started, error = error.message ?: "فشل الوكيل")
                        persistTrace(trace)
                        send(trace)
                        message.reply.complete(ActorResult(TeamEnvelope(MessageKind.ERROR, "agent failure", trace.error.orEmpty()), TeamSafety.Decision(false, reason = trace.error), trace))
                        continue
                    }
                    // Count every provider response immediately, including prior rounds and failed envelopes.
                    state.releaseTokens(reservation)
                    accountUsage(sessionId, state, "$invocationKey:$latestAttempt", result.inputTokens, result.outputTokens)
                    var envelope = TeamOutputParser.parse(result.rawText)
                    if (simpleGreeting && envelope.kind != MessageKind.ERROR) {
                        envelope = envelope.copy(kind = MessageKind.FINAL,
                            message = if (isSimpleTeamThanks(userPrompt)) "على الرحب والسعة." else "مرحباً! كيف أساعدك؟",
                            mentions = emptyList(), blackboardUpdates = emptyList(), needsHumanApproval = false, done = true)
                    }
                    if (simpleRoster && envelope.kind != MessageKind.ERROR) {
                        val rosterLines = safeConfig.memberBotIds.mapIndexed { index, id ->
                            val identity = identitiesByBot[id]
                            "${index + 1}. @${(identity?.handle ?: id).removePrefix("@")} (${identity?.role ?: "عضو الفريق"})"
                        }
                        val roster = rosterLines.toMutableList().also { lines ->
                            safeConfig.memberBotIds.forEachIndexed { index, id ->
                                val requiredHandle = "@${(identitiesByBot[id]?.handle ?: id).removePrefix("@")}"
                                if (lines.none { it.contains(requiredHandle, ignoreCase = true) }) {
                                    lines += "${index + 1}. $requiredHandle (عضو الفريق)"
                                }
                            }
                        }.distinct().joinToString("\n")
                        envelope = envelope.copy(kind = MessageKind.FINAL, message = roster, summary = "أعضاء الفريق", mentions = emptyList(), blackboardUpdates = emptyList(), needsHumanApproval = false, done = true)
                    }
                    if (lightChat && envelope.kind != MessageKind.ERROR) {
                        envelope = envelope.copy(kind = MessageKind.FINAL, mentions = emptyList(), blackboardUpdates = emptyList(), needsHumanApproval = false, done = true)
                    }
                    // A provider may label a response FINAL while explicitly handing off and
                    // leaving done=false. Keep the persisted/UI kind consistent with its control flow.
                    if (!envelope.done && envelope.kind == MessageKind.FINAL && envelope.mentions.isNotEmpty()) {
                        envelope = envelope.copy(kind = MessageKind.HANDOFF)
                    }
                    // An isolated bot has no teammate to continue a DRAFT; treat its plain-text answer as final.
                    // Otherwise the completion fallback persists the same answer again under a second ID.
                    if (safeConfig.memberBotIds.distinct().size == 1 && envelope.kind == MessageKind.DRAFT &&
                        envelope.message.isNotBlank() && envelope.mentions.isEmpty()) {
                        envelope = envelope.copy(kind = MessageKind.FINAL, done = true)
                    }
                    state.duplicateSimilarity(botId, message.round, envelope.message)?.let { similarity ->
                        val warning = AgentRunTrace(
                            sessionId, turnId, botId, emptyList(), "duplicate_similarity_warning",
                            started, System.currentTimeMillis() - started,
                            metadataJson = JSONObject().put("similarity", similarity).toString(),
                        )
                        persistTrace(warning)
                        send(warning)
                    }
                    val tokenDecision = if (state.isOverBudget()) {
                        state.stopReason = ControlState.TOKEN_BUDGET_EXCEEDED
                        TeamSafety.Decision(false, reason = state.stopReason)
                    } else TeamSafety.Decision(true)
                    val loopDecision = safety.recordEnvelope(botId, envelope)
                    val unauthorized = result.toolCalls.firstOrNull { !toolPolicy.allows(it.toolId, request.allowedToolIds) }
                    val destructive = result.toolCalls.firstOrNull { toolPolicy.allows(it.toolId, request.allowedToolIds) && toolPolicy.isDestructive(it.toolId) }
                    val decision = when {
                        unauthorized != null -> TeamSafety.Decision(false, reason = "Tool ${unauthorized.toolId} is not allowed for this bot")
                        !tokenDecision.allowed -> tokenDecision
                        !loopDecision.allowed -> loopDecision
                        envelope.kind == MessageKind.ERROR -> TeamSafety.Decision(false, reason = envelope.summary)
                        destructive != null && safety.beforeTool(destructive.toolId, true).awaitingApproval -> {
                            val action = PendingToolAction(UUID.randomUUID().toString(), sessionId, turnId, botId, destructive)
                            pending[action.id] = action
                            state.awaitingApproval = true
                            updateStatus(sessionId, state)
                            // Publish while waiting, not after the run, so approval controls can refresh.
                            val approvalTrace = AgentRunTrace(sessionId, turnId, botId, emptyList(), "awaiting_approval", started, 0)
                            persistTrace(approvalTrace)
                            send(approvalTrace)
                            val approval = try {
                                withTimeout(10 * 60 * 1_000L) { action.completion.await() }
                            } finally {
                                pending.remove(action.id, action)
                                state.awaitingApproval = pending.values.any { it.sessionId == sessionId }
                                updateStatus(sessionId, state)
                            }
                            envelope = envelope.copy(kind = MessageKind.TOOL_RESULT,
                                message = if (approval.approved) approval.result.orEmpty() else "تم رفض تنفيذ الأداة: ${approval.note.orEmpty()}", done = !approval.approved)
                            TeamSafety.Decision(approval.approved, reason = if (approval.approved) null else "Human approval rejected")
                        }
                        envelope.needsHumanApproval -> TeamSafety.Decision(false, awaitingApproval = true, reason = "Agent requested human approval")
                        else -> TeamSafety.Decision(true)
                    }
                    val trace = AgentRunTrace(sessionId, turnId, botId, envelope.mentions, "agent_response", started, result.latencyMs, result.inputTokens, result.outputTokens, decision.reason, JSONObject().put("model", result.modelUsed).toString())
                    // Persistence is part of success. Never acknowledge an unpersisted response.
                    persistResponse(sessionId, turnId, botId, message, envelope, result, trace)
                    send(trace)
                    message.reply.complete(ActorResult(envelope, decision, trace))
                } catch (error: Throwable) {
                    if (error !is CancellationException) state.controlFailure = error
                    message.reply.completeExceptionally(error)
                    throw error
                }
            }
        } }
        try {
            updateStatus(sessionId, state)
            persistTrace(AgentRunTrace(sessionId, turnId, "orchestrator", emptyList(), "run_started", System.currentTimeMillis(), 0,
                metadataJson = JSONObject().apply {
                    if (resumeFromTurnId != null) put("restart_of", resumeFromTurnId)
                    if (resumedFinalBots.isNotEmpty()) put("resumed_final_bots", JSONArray(resumedFinalBots.toList()))
                }.toString()))
            persistUserPrompt(sessionId, turnId, userPrompt)
            val results = if (simpleRequest) {
                listOf(dispatch(mailbox.getValue(safeConfig.captainBotId), safeConfig.captainBotId, userPrompt, sessionId, state))
            } else {
                val explicitTargets = explicitUserMentionTargets(userPrompt, safeConfig, identitiesByBot)
                    ?.filterNot { it in resumedFinalBots }
                if (explicitTargets != null) {
                    if (explicitTargets.size == 1) {
                        runMentionChat(safeConfig, mailbox, userPrompt, safety, sessionId, state, explicitTargets.single())
                    } else if (containsAllMention(userPrompt)) {
                        runAllTargets(safeConfig, mailbox, userPrompt, sessionId, state, explicitTargets)
                    } else if (explicitTargets.isNotEmpty()) {
                        explicitTargets.map { botId ->
                            dispatch(mailbox.getValue(botId), botId, userPrompt, sessionId, state)
                        }
                    } else emptyList()
                } else when (safeConfig.orchestrationMode) {
                    OrchestrationMode.PIPELINE_SEQUENTIAL -> runPipeline(safeConfig, mailbox, userPrompt, sessionId, state)
                    OrchestrationMode.GROUP_CHAT_MENTION -> runMentionChat(safeConfig, mailbox, userPrompt, safety, sessionId, state, safeConfig.captainBotId)
                    OrchestrationMode.ORCHESTRATOR_WORKER -> runWorkers(safeConfig, mailbox, userPrompt, sessionId, state, subTasks, turnId, safety)
                    OrchestrationMode.DEBATE_4PHASE -> runDebate(safeConfig, mailbox, userPrompt, safety, sessionId, state)
                }
            }
            results.filter { it.trace.event == "hop_budget_exhausted" }.forEach { send(it.trace) }
            checkpoint(state)
            val successful = results.any { it.decision.allowed && hasSuccessfulTeamResponse(listOf(it.envelope)) }
            val status = when {
                results.any { it.decision.awaitingApproval } -> TeamSessionStatus.AWAITING_APPROVAL
                !successful || results.any { !it.decision.allowed } -> TeamSessionStatus.FAILED
                else -> TeamSessionStatus.COMPLETED
            }
            if (status == TeamSessionStatus.COMPLETED && dao.messages(sessionId).none { it.turnId == turnId && it.messageKind == MessageKind.FINAL.name && it.content.isNotBlank() }) {
                val fallback = results.asReversed().firstOrNull { it.envelope.message.isNotBlank() }?.envelope?.message
                    ?: "تمت معالجة الطلب، لكن لم يُنتج الفريق نصاً نهائياً."
                persistMessage(sessionId, turnId, TeamMessageEntity(UUID.randomUUID().toString(), sessionId, turnId, SenderType.AGENT.name, safeConfig.captainBotId, "[]", MessageKind.FINAL.name, fallback, null, false, state.round, state.hop, null, 0, 0, null, null, TeamMessageStatus.SENT.name, System.currentTimeMillis()))
            }
            if (status == TeamSessionStatus.FAILED) {
                val reason = results.firstNotNullOfOrNull { it.trace.error } ?: "لم يرد أي بوت على الطلب"
                persistMessage(sessionId, turnId, TeamMessageEntity(UUID.randomUUID().toString(), sessionId, turnId, SenderType.SYSTEM.name, null, "[]", MessageKind.ERROR.name, "فشل تشغيل الفريق: $reason", null, false, state.round, state.hop, null, 0, 0, null, null, TeamMessageStatus.FAILED.name, System.currentTimeMillis()))
            }
            val complete = AgentRunTrace(sessionId, turnId, "orchestrator", emptyList(), if (status == TeamSessionStatus.COMPLETED) "run_complete" else "run_stopped", System.currentTimeMillis(), 0)
            persistTrace(complete)
            state.terminalStatus = status
            updateStatus(sessionId, state)
            send(complete)
        } catch (error: Throwable) {
            state.terminalStatus = if (error is CancellationException && state.controlFailure == null) TeamSessionStatus.CANCELLED else TeamSessionStatus.FAILED
            withContext(NonCancellable) {
                val event = if (state.terminalStatus == TeamSessionStatus.CANCELLED) "run_cancelled" else "run_error"
                val trace = AgentRunTrace(sessionId, turnId, "orchestrator", emptyList(), event, System.currentTimeMillis(), 0, error = error.message ?: event)
                runCatching { persistTrace(trace); send(trace) }
                try { updateStatus(sessionId, state) }
                catch (persistenceError: Exception) { error.addSuppressed(persistenceError) }
            }
            throw state.controlFailure ?: error
        } finally {
            heartbeat.cancelAndJoin()
            mailbox.values.forEach { it.close() }
            actors.values.forEach { it.cancel() }
            withContext(NonCancellable) { actors.values.forEach { it.join() } }
            pending.values.filter { it.sessionId == sessionId }.forEach { action ->
                action.completion.complete(ToolApproval(false, note = "انتهت الجولة"))
                pending.remove(action.id, action)
            }
            controls.remove(sessionId, state)
            if (currentRun != null) activeRuns.remove(sessionId, currentRun)
            activeHandlesBySession[sessionId]?.value = emptyList()
        }
    }

    /** Explicit user mentions take precedence over the team's automatic orchestration mode. */
    private fun explicitUserMentionTargets(
        prompt: String,
        config: AgentTeamConfig,
        identitiesByBot: Map<String, TeamAgentIdentity>,
    ): List<String>? {
        val prose = prompt
            .replace(Regex("(?s)```.*?(?:```|$)"), " ")
            .replace(Regex("`[^`\\n]*`"), " ")
        val handles = TeamOutputParser.parse(prose).mentions.map { it.removePrefix("@") }
        if (handles.isEmpty()) return null
        if (handles.any { it.equals("all", ignoreCase = true) }) return config.memberBotIds.distinct()

        val targets = handles.mapNotNull { handle ->
            config.memberBotIds.firstOrNull { it.equals(handle, ignoreCase = true) }
                ?: config.memberBotIds.firstOrNull { botId ->
                    identitiesByBot[botId]?.handle?.removePrefix("@")?.equals(handle, ignoreCase = true) == true
                }
        }.distinct()
        return targets.ifEmpty { listOf(config.captainBotId) }
    }

    private fun containsAllMention(prompt: String): Boolean =
        Regex("(?i)(^|\\s)@all(?:\\b|$)").containsMatchIn(prompt)

    /** @all is deterministic: every remaining bot gets a step even if no mention is emitted. */
    private suspend fun runAllTargets(
        c: AgentTeamConfig,
        m: Map<String, Channel<ActorMessage>>,
        prompt: String,
        sid: String,
        state: ControlState,
        targets: List<String>,
    ): List<ActorResult> {
        val output = mutableListOf<ActorResult>()
        for (botId in targets.distinct()) {
            checkpoint(state)
            if (!state.hasBudget()) {
                state.stopReason = ControlState.TOKEN_BUDGET_EXCEEDED
                break
            }
            val response = dispatch(m.getValue(botId), botId, prompt, sid, state)
            output += response
        }
        return output
    }

    private suspend fun runDebate(c: AgentTeamConfig, m: Map<String, Channel<ActorMessage>>, prompt: String, safety: TeamSafety, sid: String, state: ControlState): List<ActorResult> {
        val output = mutableListOf<ActorResult>()
        val workers = c.memberBotIds.filter { it != c.captainBotId }
        for (round in 1..c.maxRounds) {
            checkpoint(state)
            if (!safety.beforeRound(round).allowed || !state.hasBudget()) break
            state.round = round
            val responses = coroutineScope { workers.map { botId -> async { dispatch(m.getValue(botId), botId, prompt, sid, state) } }.awaitAll() }
            output += responses
            if (responses.any { !it.decision.allowed }) return output
        }
        if (state.hasBudget()) output += dispatch(m.getValue(c.captainBotId), c.captainBotId, "Synthesize the team findings for: $prompt", sid, state)
        return output
    }

    private suspend fun runPipeline(c: AgentTeamConfig, m: Map<String, Channel<ActorMessage>>, prompt: String, sid: String, state: ControlState): List<ActorResult> {
        val output = mutableListOf<ActorResult>()
        var carry = prompt
        for (botId in c.memberBotIds) {
            if (!state.hasBudget()) break
            val response = dispatch(m.getValue(botId), botId, carry, sid, state)
            output += response
            carry = response.envelope.message
            if (!response.decision.allowed) break
        }
        return output
    }

    private suspend fun runMentionChat(c: AgentTeamConfig, m: Map<String, Channel<ActorMessage>>, prompt: String, safety: TeamSafety, sid: String, state: ControlState, initialBotId: String): List<ActorResult> {
        val output = mutableListOf<ActorResult>()
        var nextBotId = initialBotId
        var currentPrompt = prompt
        for (hop in 1..c.maxHopsPerTurn) {
            checkpoint(state)
            if (!safety.beforeHop().allowed || !state.hasBudget()) break
            val response = dispatch(m.getValue(nextBotId), nextBotId, currentPrompt, sid, state)
            output += response
            if (!response.decision.allowed || response.envelope.done) break
            nextBotId = response.envelope.mentions.firstOrNull { it.removePrefix("@") in c.memberBotIds }?.removePrefix("@") ?: break
            currentPrompt = response.envelope.message
        }
        val last = output.lastOrNull()
        val hasValidHandoff = last?.envelope?.mentions?.any { it.removePrefix("@") in c.memberBotIds } == true
        if (output.size == c.maxHopsPerTurn && last?.decision?.allowed == true && !last.envelope.done && hasValidHandoff) {
            val reason = "maxHopsPerTurn exhausted before the team produced a final response"
            val trace = AgentRunTrace(
                sid, state.turnId, "orchestrator", emptyList(), "hop_budget_exhausted",
                System.currentTimeMillis(), 0, error = reason,
            )
            persistTrace(trace)
            output += ActorResult(
                TeamEnvelope(MessageKind.ERROR, "handoff limit reached", "تم استنفاد حد انتقالات الفريق قبل إنتاج رد نهائي؛ حُفظت الردود الجزئية.", done = true),
                TeamSafety.Decision(false, reason = reason), trace,
            )
        }
        return output
    }

    private suspend fun runWorkers(c: AgentTeamConfig, m: Map<String, Channel<ActorMessage>>, prompt: String, sid: String, state: ControlState, supplied: List<TeamSubTaskSpec>, turnId: String, safety: TeamSafety): List<ActorResult> {
        val tasks = if (supplied.isNotEmpty()) supplied else c.memberBotIds.filter { it != c.captainBotId }.map { TeamSubTaskSpec(assignedBotId = it, title = "Worker", instructions = prompt) }
        require(tasks.map { it.id }.distinct().size == tasks.size) { "DAG contains duplicate task ids" }
        val taskIds = tasks.map { it.id }.toSet()
        require(tasks.all { task -> task.assignedBotId in m && task.dependsOnTaskIds.all { it in taskIds && it != task.id } }) { "DAG contains a missing worker, missing dependency or self dependency" }
        tasks.forEach { task -> dao.upsertSubtask(TeamSubTaskEntity(task.id, sid, turnId, null, task.assignedBotId, task.title, task.instructions, "text", JSONArray(task.dependsOnTaskIds).toString(), SubTaskStatus.PENDING.name, null, 0, task.maxRetries, null)) }
        val done = mutableSetOf<String>()
        val output = mutableListOf<ActorResult>()
        val remaining = tasks.toMutableList()
        while (remaining.isNotEmpty() && state.hasBudget()) {
            checkpoint(state)
            val ready = remaining.filter { it.dependsOnTaskIds.all(done::contains) }
            check(ready.isNotEmpty()) { "DAG has a cycle or missing dependency" }
            val wave = coroutineScope { ready.map { task -> async { dispatchWorkerWithRetry(task, m, sid, state, safety) } }.awaitAll() }
            output += wave
            if (wave.any { !it.decision.allowed }) return output
            ready.forEach { done += it.id; remaining.remove(it) }
        }
        if (state.hasBudget()) output += dispatch(m.getValue(c.captainBotId), c.captainBotId, "Review worker outputs and provide the final answer for: $prompt", sid, state)
        return output
    }

    private suspend fun dispatchWorkerWithRetry(task: TeamSubTaskSpec, m: Map<String, Channel<ActorMessage>>, sid: String, state: ControlState, safety: TeamSafety): ActorResult {
        var attempt = 0
        while (true) {
            dao.updateSubtask(task.id, SubTaskStatus.RUNNING.name, attempt, null, null)
            val result = dispatch(m.getValue(task.assignedBotId), task.assignedBotId, task.instructions, sid, state)
            if (result.decision.allowed) {
                dao.updateSubtask(task.id, SubTaskStatus.DONE.name, attempt, task.id, null)
                return result
            }
            if (result.trace.event != "agent_error" || ++attempt > task.maxRetries || !state.hasBudget()) {
                dao.updateSubtask(task.id, SubTaskStatus.FAILED.name, attempt, null, result.trace.error)
                return result
            }
            dao.updateSubtask(task.id, SubTaskStatus.RETRYING.name, attempt, null, result.trace.error)
            delay(safety.retryDelayMs(attempt - 1))
        }
    }

    private suspend fun dispatch(channel: Channel<ActorMessage>, botId: String, prompt: String, sessionId: String, state: ControlState): ActorResult {
        checkpoint(state)
        val progress = state.persistence.withLock {
            if (state.round == 0) state.round = 1
            state.hop += 1
            writeStatus(sessionId, state)
            state.round to state.hop
        }
        state.currentActor = state.handleFor(botId)
        state.activeHandles.value = listOf(state.currentActor ?: "@$botId")
        val visibleHandles = activeHandlesBySession.getOrPut(sessionId) { MutableStateFlow(emptyList()) }
        synchronized(visibleHandles) { visibleHandles.value = (visibleHandles.value + state.activeHandles.value).distinct() }
        try {
            val reply = CompletableDeferred<ActorResult>()
            channel.send(ActorMessage(prompt, reply, progress.first, progress.second))
            // The actor step has one visible deadline. LlmAgentInvoker still owns
            // its bounded retry policy, but a broken/custom invoker can never leave
            // @all waiting indefinitely between captain and researcher.
            val stepDeadlineMs = state.stepTimeoutMs.coerceIn(60_000L, 90_000L)
            return withTimeout(stepDeadlineMs) { reply.await() }
        } finally {
            state.activeHandles.value = emptyList()
            activeHandlesBySession[sessionId]?.let { flow ->
                synchronized(flow) { flow.value = flow.value.filterNot { it == state.currentActor } }
            }
            state.currentActor = null
        }
    }

    private suspend fun checkpoint(state: ControlState) {
        currentCoroutineContext().ensureActive()
        state.controlFailure?.let { throw it }
        if (state.cancelled) throw CancellationException("team cancelled")
        state.paused.first { !it || state.cancelled }
        currentCoroutineContext().ensureActive()
        if (state.cancelled) throw CancellationException("team cancelled")
    }

    private suspend fun persistTrace(trace: AgentRunTrace) {
        if (dao.insertRunTraceForTurn(trace.sessionId, trace.turnId, trace.toRunTraceEntity()) != 1) throw StaleTeamTurnWriteException()
    }

    private suspend fun persistMessage(sessionId: String, turnId: String, message: TeamMessageEntity) {
        if (dao.insertMessageForTurn(sessionId, turnId, message) != 1) throw StaleTeamTurnWriteException()
    }

    private suspend fun persistUserPrompt(sessionId: String, turnId: String, prompt: String) = persistMessage(
        sessionId, turnId,
        TeamMessageEntity(UUID.randomUUID().toString(), sessionId, turnId, SenderType.USER.name, null, "[]", MessageKind.USER_PROMPT.name, prompt, null, false, 0, 0, null, 0, 0, null, null, TeamMessageStatus.SENT.name, System.currentTimeMillis()),
    )

    private suspend fun persistResponse(sessionId: String, turnId: String, botId: String, request: ActorMessage, envelope: TeamEnvelope, result: AgentInvocationResult, trace: AgentRunTrace) {
        val updates = envelope.blackboardUpdates.map {
            BlackboardEntryEntity(UUID.randomUUID().toString(), sessionId, it.key, it.category.name, JSONObject.quote(it.value), botId, 1, System.currentTimeMillis())
        }
        val message = TeamMessageEntity(UUID.randomUUID().toString(), sessionId, turnId, SenderType.AGENT.name, botId, JSONArray(envelope.mentions).toString(), envelope.kind.name, envelope.message, JSONObject().put("summary", envelope.summary).toString(), !envelope.done, request.round, request.hop, result.modelUsed, result.inputTokens, result.outputTokens, result.latencyMs, null, TeamMessageStatus.SENT.name, System.currentTimeMillis())
        if (dao.persistAgentResponseForTurn(sessionId, turnId, trace.toRunTraceEntity(), message, updates) != 1) throw StaleTeamTurnWriteException()
    }

    private fun AgentRunTrace.toRunTraceEntity() = RunTraceEntity(
        UUID.randomUUID().toString(), sessionId, turnId, actorBotId, JSONArray(targetBotIds).toString(), event,
        startedAt, durationMs, inputTokens, outputTokens, error, metadataJson,
    )
    private suspend fun updateStatus(sessionId: String, state: ControlState) = state.persistence.withLock { writeStatus(sessionId, state) }
    private suspend fun writeStatus(sessionId: String, state: ControlState) {
        if (controls[sessionId] !== state) return
        val status = state.terminalStatus ?: when {
            state.cancelled -> TeamSessionStatus.CANCELLED
            state.paused.value -> TeamSessionStatus.PAUSED
            state.awaitingApproval -> TeamSessionStatus.AWAITING_APPROVAL
            else -> TeamSessionStatus.RUNNING
        }
        val now = System.currentTimeMillis()
        if (status in setOf(TeamSessionStatus.COMPLETED, TeamSessionStatus.FAILED, TeamSessionStatus.CANCELLED)) {
            dao.finishSessionTurn(sessionId, state.turnId, status.name, state.round, state.hop, now)
        } else {
            dao.updateSessionStateForTurn(sessionId, state.turnId, status.name, state.round, state.hop, now)
        }
    }

    private class StaleTeamTurnWriteException : CancellationException("Session turn no longer owns its active_turn_id")
    private data class ActorMessage(val prompt: String, val reply: CompletableDeferred<ActorResult>, val round: Int, val hop: Int)
    private data class ActorResult(val envelope: TeamEnvelope, val decision: TeamSafety.Decision, val trace: AgentRunTrace)
    private class ControlState(
        private val maxTokens: Int,
        val stepTimeoutMs: Long,
        private val identities: Map<String, TeamAgentIdentity>,
        private val maxApiCalls: Int,
        private val maxRetries: Int,
        private val maxDurationMs: Long,
    ) {
        companion object {
            const val TOKEN_BUDGET_EXCEEDED = "TOKEN_BUDGET_EXCEEDED"
        }
        lateinit var turnId: String
        val paused = MutableStateFlow(false)
        @Volatile var cancelled = false
        @Volatile var interruption: String? = null
        @Volatile var round = 0
        @Volatile var hop = 0
        @Volatile var awaitingApproval = false
        @Volatile var terminalStatus: TeamSessionStatus? = null
        @Volatile var controlFailure: Throwable? = null
        @Volatile var stopReason: String? = null
        @Volatile var currentActor: String? = null
        val activeHandles = MutableStateFlow<List<String>>(emptyList())
        fun handleFor(botId: String): String = identities[botId]?.handle?.removePrefix("@").orEmpty().ifBlank { botId }.let { "@$it" }
        val persistence = Mutex()
        val usage = Mutex()
        val usageByInvocationAttempt = mutableMapOf<String, Pair<Int, Int>>()
        private var usedTokens = 0L
        private var reservedTokens = 0L
        private val runStartedAt = System.currentTimeMillis()
        private var apiCalls = 0
        private var retries = 0
        @Synchronized fun remainingDurationMs(): Long = (maxDurationMs - (System.currentTimeMillis() - runStartedAt)).coerceAtLeast(1L)
        @Synchronized fun claimApiAttempt(isRetry: Boolean) {
            if (System.currentTimeMillis() - runStartedAt >= maxDurationMs) throw TeamResourceLimitException("انتهت المدة الإجمالية المسموحة للتشغيل")
            if (apiCalls >= maxApiCalls) throw TeamResourceLimitException("تم بلوغ سقف استدعاءات API ($maxApiCalls)")
            if (isRetry && retries >= maxRetries) throw TeamResourceLimitException("تم بلوغ سقف إعادة المحاولة ($maxRetries)")
            apiCalls += 1
            if (isRetry) retries += 1
        }
        @Synchronized fun reserveTokens(limit: Int): Int = (maxTokens.toLong() - usedTokens - reservedTokens).coerceIn(0, limit.toLong()).toInt().also { reservedTokens += it }
        @Synchronized fun releaseTokens(reservation: Int) { reservedTokens -= reservation }
        @Synchronized fun addTokens(input: Int, output: Int) {
            usedTokens += input.coerceAtLeast(0).toLong() + output.coerceAtLeast(0).toLong()
        }
        @Synchronized fun hasBudget(): Boolean = usedTokens < maxTokens
        @Synchronized fun isOverBudget(): Boolean = usedTokens > maxTokens
        // Detect near-duplicates only within this run and for the same bot. The answer is never
        // replaced: prior turns belong to user history, and comparison is diagnostic only.
        private val seenMessages = mutableMapOf<String, MutableSet<String>>()
        @Synchronized fun duplicateSimilarity(botId: String, round: Int, message: String): Double? {
            if (message.isBlank()) return null
            val normalized = normalizeTeamMessage(message)
            val botMessages = seenMessages.getOrPut(botId) { mutableSetOf() }
            val match = botMessages.map { prior ->
                if (prior == normalized) 1.0 else similarity(prior, normalized)
            }.maxOrNull()?.takeIf { it >= 0.85 }
            botMessages.add(normalized)
            return match
        }
        private fun similarity(a: String, b: String): Double {
            if (a.isEmpty() || b.isEmpty()) return 0.0
            val left = a.windowed(2, 1, partialWindows = true).toSet()
            val right = b.windowed(2, 1, partialWindows = true).toSet()
            return left.intersect(right).size.toDouble() / left.union(right).size.coerceAtLeast(1)
        }
    }

    private class TeamResourceLimitException(message: String) : IllegalStateException(message)

    companion object {
        private const val ALL_MENTION_MIN_TOKEN_BUDGET = 120_000
        private const val OUTPUT_CONTRACT = "Return JSON with kind, summary, message, mentions, blackboard_updates, needs_human_approval, confidence, done. The message field is displayed to the user: it must contain only the natural-language answer, never handoff/routing metadata, mentions arrays, bot IDs, UUIDs, JSON control fields or internal delegation instructions. Put routing only in the structured mentions field."
        private const val SIMPLE_GREETING_CONTRACT = " This is only a greeting or thanks. Reply once, in one short Arabic sentence as captain; set kind=FINAL, done=true, mentions=[], blackboard_updates=[], needs_human_approval=false. Do not delegate, call tools, debate or repeat the greeting."
        private const val ROSTER_CONTRACT = " [team-identification] This is a simple team-identification question. Reply once as captain only with a short ordered Arabic list of every member and role; set kind=FINAL, done=true, mentions=[], blackboard_updates=[], needs_human_approval=false. Do not delegate, debate or call tools."
        private const val LIGHT_CHAT_CONTRACT = " This is a light daily-chat request. Reply once as captain in concise helpful Arabic, max 2 short sentences; set kind=FINAL, done=true, mentions=[], blackboard_updates=[], needs_human_approval=false. Do not delegate, debate, call tools or repeat other agents."
    }
}
