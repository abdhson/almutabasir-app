package com.openminis.app.ui.chat

import android.content.Context
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.db.MessageEntity
import com.openminis.app.data.repository.BotRepository
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.multiagent.db.AgentTeamEntity
import com.openminis.app.multiagent.db.TeamMessageEntity
import com.openminis.app.multiagent.model.MessageKind
import com.openminis.app.multiagent.model.SenderType
import com.openminis.app.multiagent.orchestration.RunLifecycleState
import com.openminis.app.multiagent.repository.AgentTeamRepository
import com.openminis.app.multiagent.ui.TeamRoomController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicLong

internal data class UnifiedTeamRunState(
    val lifecycle: RunLifecycleState = RunLifecycleState.IDLE,
    val activeHandles: List<String> = emptyList(),
    val error: String? = null,
)

internal data class UnifiedTeamChatMessage(
    val id: String,
    val role: String,
    val content: String,
    val isStreaming: Boolean,
    val error: String? = null,
    val isQueued: Boolean = false,
    val agentId: String? = null,
)

internal fun buildUnifiedAttachmentContext(attachments: List<InputAttachment>): String =
    attachments.joinToString("\n") { attachment ->
        "- ${attachment.fileName} (${attachment.mimeType}) — ${attachment.uri}"
    }

internal fun unifiedTeamMessageId(turnId: String, senderBotId: String?, kind: String, round: Int, hop: Int): String =
    "unified-team-${turnId}-${senderBotId ?: "user"}-$kind-$round-$hop"

/** Preserve the target selected in the unified-chat sheet for the orchestrator. */
internal fun buildUnifiedTeamPrompt(target: String, prompt: String): String {
    val cleanPrompt = prompt.trim()
    val handle = target.trim().removePrefix("@").takeIf { it.isNotBlank() } ?: return cleanPrompt
    val mention = Regex("(?i)(^|\\s)@${Regex.escape(handle)}(?:\\b|$)")
    return if (mention.containsMatchIn(cleanPrompt)) cleanPrompt else "@$handle $cleanPrompt"
}

/** Drop an identical response briefly replayed by a Room/StateFlow refresh. */
internal fun deduplicateUnifiedTeamMessages(messages: List<UnifiedTeamChatMessage>): List<UnifiedTeamChatMessage> {
    val seen = HashSet<String>(messages.size)
    return messages.filter { message ->
        seen.add("${message.agentId.orEmpty()}|${message.role}|${message.content.trim()}|${message.error.orEmpty()}")
    }
}

/** Adapts unified-chat requests to a persisted team-room run. */
internal class UnifiedChatTeamBridge(
    private val context: Context,
    private val database: AppDatabase,
    private val chatSessionId: String,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val teamRepository = AgentTeamRepository(database)
    private val _state = MutableStateFlow(UnifiedTeamRunState())
    val state: StateFlow<UnifiedTeamRunState> = _state.asStateFlow()
    private val _messages = MutableStateFlow<List<UnifiedTeamChatMessage>>(emptyList())
    val messages: StateFlow<List<UnifiedTeamChatMessage>> = _messages.asStateFlow()
    private var controller: TeamRoomController? = null
    private var monitor: Job? = null
    private var runJob: Job? = null
    private val startGeneration = AtomicLong(0)
    private val queueIds = AtomicLong(0)
    private val queuedRuns = ArrayDeque<PendingRun>()

    private data class PendingRun(
        val id: Long,
        val target: String,
        val prompt: String,
        val attachments: List<InputAttachment>,
        val teams: List<AgentTeamEntity>,
        val botRepository: BotRepository,
        val providerRepository: ProviderRepository,
        val persistenceSessionId: String,
    )

    fun start(
        target: String,
        prompt: String,
        attachments: List<InputAttachment>,
        teams: List<AgentTeamEntity>,
        botRepository: BotRepository,
        providerRepository: ProviderRepository,
        persistenceSessionId: String = chatSessionId,
    ) {
        val pending = PendingRun(queueIds.incrementAndGet(), target, prompt, attachments, teams, botRepository, providerRepository, persistenceSessionId)
        if (runJob?.isActive == true) {
            queuedRuns.addLast(pending)
            _messages.value = _messages.value + UnifiedTeamChatMessage(
                id = queuedMessageId(pending.id), role = "user", content = pending.prompt,
                isStreaming = false, isQueued = true,
            )
            return
        }
        val generation = startGeneration.incrementAndGet()
        runJob = scope.launch {
            try {
                executeRun(pending, generation)
                while (startGeneration.get() == generation) {
                    if (queuedRuns.isEmpty()) break
                    val next = queuedRuns.removeFirst()
                    _messages.value = _messages.value.filterNot { it.id == queuedMessageId(next.id) }
                    executeRun(next, generation)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                _state.value = _state.value.copy(
                    lifecycle = RunLifecycleState.FAILED,
                    activeHandles = emptyList(),
                    error = error.message ?: "تعذر بدء تشغيل الفريق",
                )
            }
        }.also { job ->
            job.invokeOnCompletion { if (runJob === job) runJob = null }
        }
    }

    private suspend fun executeRun(pending: PendingRun, generation: Long) {
        if (startGeneration.get() != generation) return
        val previousController = controller
        if (previousController != null) {
            previousController.close()
            controller = null
        }
        monitor?.cancel()
        monitor = null

        val bots = pending.botRepository.observeBots().first()
        if (startGeneration.get() != generation) return
        val botNames = bots.associate { it.id to it.name }
        val team = chooseTeam(pending.target, pending.teams, botNames)
        val baseConfig = team?.let(teamRepository::config)
        val requestedBot = team?.let { resolveBotTarget(pending.target, it, botNames) }
        val config = when {
            baseConfig == null -> null
            requestedBot == null -> baseConfig
            else -> baseConfig.copy(captainBotId = requestedBot, memberBotIds = listOf(requestedBot))
        }
        if (team == null || config == null) {
            _state.value = UnifiedTeamRunState(RunLifecycleState.FAILED, error = "لا يوجد فريق صالح لهذا الهدف")
            return
        }
        val session = teamRepository.getOrCreateChatSession(team, "دردشة موحدة · $chatSessionId")
        if (startGeneration.get() != generation) return
        val teamController = TeamRoomController(
            context, database,
            com.openminis.app.multiagent.orchestration.TeamOrchestrator(database), session.id,
        )
        controller = teamController
        monitor = scope.launch {
            launch { teamController.lifecycle.collect { lifecycle -> _state.value = _state.value.copy(lifecycle = lifecycle) } }
            launch { teamController.activeHandles.collect { handles -> _state.value = _state.value.copy(activeHandles = handles) } }
            launch { teamController.runError.collect { error -> _state.value = _state.value.copy(error = error) } }
            launch {
                teamController.messages.collect { entities ->
                    val visibleEntities = entities.filterNot { it.isInternalDeliberation }
                    val visible = deduplicateUnifiedTeamMessages(visibleEntities.map(::toChatMessage))
                    runCatching { persistVisibleMessages(visible, visibleEntities, pending.persistenceSessionId) }
                        .onFailure { error ->
                            _state.value = _state.value.copy(
                                lifecycle = RunLifecycleState.FAILED,
                                error = "تعذر حفظ رد الفريق: ${error.message ?: "خطأ في قاعدة البيانات"}",
                            )
                        }
                    _messages.value = visible
                }
            }
        }
        val attachmentContext = buildUnifiedAttachmentContext(pending.attachments)
        val enrichedPrompt = buildString {
            append(buildUnifiedTeamPrompt(pending.target, pending.prompt))
            if (attachmentContext.isNotBlank()) {
                append("\n\n<user-attached-files>\n")
                append(attachmentContext)
                append("\n</user-attached-files>")
            }
        }
        teamController.startUsingRepositories(config, enrichedPrompt, pending.botRepository, pending.providerRepository)
        // Keep the bridge job alive for the whole controller run. Without this
        // await, a queued message could start while the first room is still
        // writing its turn and both runs would race on active_turn_id.
        teamController.lifecycle.first { lifecycle ->
            lifecycle == RunLifecycleState.COMPLETED ||
                lifecycle == RunLifecycleState.FAILED ||
                lifecycle == RunLifecycleState.CANCELLED
        }
    }

    fun cancel() {
        startGeneration.incrementAndGet()
        queuedRuns.clear()
        val pendingRun = runJob
        val activeController = controller
        pendingRun?.cancel()
        activeController?.cancel()
        scope.launch {
            pendingRun?.join()
            activeController?.cancelAndJoin()
            activeController?.close()
            monitor?.cancel()
            monitor = null
            if (controller === activeController) controller = null
            if (runJob === pendingRun) runJob = null
            _state.value = _state.value.copy(lifecycle = RunLifecycleState.CANCELLED, activeHandles = emptyList())
        }
    }

    /** Stops only the active run; queued requests remain serialized. */
    fun cancelActive() {
        controller?.cancel()
    }

    fun close() {
        cancel()
        controller?.close()
        scope.cancel()
    }

    private fun chooseTeam(target: String, teams: List<AgentTeamEntity>, botNames: Map<String, String>): AgentTeamEntity? {
        if (teams.isEmpty()) return null
        val normalized = target.trim().removePrefix("@").lowercase()
        if (normalized.isBlank() || normalized == "all") return teams.firstOrNull()
        return teams.firstOrNull { it.name.trim().removePrefix("@").equals(normalized, ignoreCase = true) }
            ?: runCatching {
                teams.firstOrNull { team ->
                    JSONArray(team.memberBotIdsJson).let { ids ->
                        (0 until ids.length()).any { index ->
                            botNames[ids.getString(index)].orEmpty().trim().removePrefix("@").equals(normalized, ignoreCase = true)
                        }
                    }
                }
            }.getOrNull()
    }

    private fun resolveBotTarget(target: String, team: AgentTeamEntity, botNames: Map<String, String>): String? {
        val normalized = target.trim().removePrefix("@").lowercase()
        if (normalized.isBlank() || normalized == "all") return null
        return runCatching {
            JSONArray(team.memberBotIdsJson).let { ids ->
                (0 until ids.length()).map { ids.getString(it) }.firstOrNull { botId ->
                    botNames[botId].orEmpty().trim().removePrefix("@").equals(normalized, ignoreCase = true)
                }
            }
        }.getOrNull()
    }

    private fun toChatMessage(message: TeamMessageEntity): UnifiedTeamChatMessage {
        val isError = message.messageKind == MessageKind.ERROR.name || message.status == "FAILED"
        return UnifiedTeamChatMessage(
            id = stableMessageId(message),
            role = if (message.senderType == SenderType.USER.name) "user" else "assistant",
            content = message.content,
            isStreaming = message.status == "STREAMING" && !isError,
            error = if (isError) message.content else null,
            agentId = message.senderBotId,
        )
    }

    private fun stableMessageId(message: TeamMessageEntity): String {
        return unifiedTeamMessageId(message.turnId, message.senderBotId, message.messageKind, message.roundIndex, message.hopIndex)
    }

    private fun queuedMessageId(id: Long): String = "unified-queued-$id"

    private suspend fun persistVisibleMessages(
        visible: List<UnifiedTeamChatMessage>,
        entities: List<TeamMessageEntity>,
        persistenceSessionId: String,
    ) {
        val dao = database.chatDao()
        val existing = dao.messageIdsForSession(persistenceSessionId).toHashSet()
        val persistedFingerprints = HashSet<String>(entities.size)
        entities.forEach { entity ->
            val id = stableMessageId(entity)
            if (!persistedFingerprints.add("${entity.turnId}|${entity.senderBotId}|${entity.messageKind}|${entity.content.trim()}")) return@forEach
            if (!existing.add(id)) return@forEach
            val message = visible.firstOrNull { it.id == id } ?: return@forEach
            val parts = JSONArray().put(JSONObject().put("type", "text").put("value", message.content)).toString()
            dao.appendWithPreview(
                MessageEntity(
                    id = id,
                    sessionId = persistenceSessionId,
                    role = message.role,
                    partsJson = parts,
                    createdAt = entity.createdAt,
                    sortOrder = 0,
                    errorInfo = message.error,
                ),
                message.content.takeIf { it.isNotBlank() },
            )
        }
    }
}
