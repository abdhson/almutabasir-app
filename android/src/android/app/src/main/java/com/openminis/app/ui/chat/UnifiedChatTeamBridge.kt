package com.openminis.app.ui.chat

import android.content.Context
import com.openminis.app.data.db.AppDatabase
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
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
)

internal fun buildUnifiedAttachmentContext(attachments: List<InputAttachment>): String =
    attachments.joinToString("\n") { attachment ->
        "- ${attachment.fileName} (${attachment.mimeType}) — ${attachment.uri}"
    }

/**
 * Keeps the unified chat surface independent from the legacy team-room route.
 * The room controller remains the lifecycle owner; this bridge only adapts the
 * chat target and attachment metadata into a team run.
 */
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

    fun start(
        target: String,
        prompt: String,
        attachments: List<InputAttachment>,
        teams: List<AgentTeamEntity>,
        botRepository: BotRepository,
        providerRepository: ProviderRepository,
    ) {
        val generation = startGeneration.incrementAndGet()
        val previousRun = runJob
        controller?.cancel()
        runJob = scope.launch {
            previousRun?.join()
            if (startGeneration.get() != generation) return@launch
            val previousController = controller
            if (previousController != null) {
                previousController.cancelAndJoin()
                previousController.close()
                if (startGeneration.get() != generation) return@launch
                if (controller === previousController) controller = null
            }
            monitor?.cancel()
            monitor = null
            val bots = botRepository.observeBots().first()
            if (startGeneration.get() != generation) return@launch
            val botNames = bots.map { it.id to it.name }.toMap()
            val team = chooseTeam(target, teams, botNames)
            val baseConfig = team?.let(teamRepository::config)
            val requestedBot = team?.let { resolveBotTarget(target, it, botNames) }
            val config = when {
                baseConfig == null -> null
                requestedBot == null -> baseConfig
                else -> baseConfig.copy(captainBotId = requestedBot, memberBotIds = listOf(requestedBot))
            }
            if (team == null || config == null) {
                _state.value = UnifiedTeamRunState(RunLifecycleState.FAILED, error = "لا يوجد فريق صالح لهذا الهدف")
                return@launch
            }
            val session = teamRepository.getOrCreateChatSession(team, "دردشة موحدة · $chatSessionId")
            if (startGeneration.get() != generation) return@launch
            val teamController = TeamRoomController(context, database, com.openminis.app.multiagent.orchestration.TeamOrchestrator(database), session.id)
            controller = teamController
            monitor = launch {
                launch { teamController.lifecycle.collect { lifecycle -> _state.value = _state.value.copy(lifecycle = lifecycle) } }
                launch { teamController.activeHandles.collect { handles -> _state.value = _state.value.copy(activeHandles = handles) } }
                launch { teamController.runError.collect { error -> _state.value = _state.value.copy(error = error) } }
                launch {
                    teamController.messages.collect { entities ->
                        _messages.value = entities.asSequence()
                            .filterNot { it.isInternalDeliberation }
                            .map(::toChatMessage)
                            .toList()
                    }
                }
            }
            val attachmentContext = buildUnifiedAttachmentContext(attachments)
            val enrichedPrompt = buildString {
                append(prompt.trim())
                if (attachmentContext.isNotBlank()) {
                    append("\n\n<user-attached-files>\n")
                    append(attachmentContext)
                    append("\n</user-attached-files>")
                }
            }
            teamController.startUsingRepositories(config, enrichedPrompt, botRepository, providerRepository)
        }
    }

    fun cancel() {
        startGeneration.incrementAndGet()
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
        }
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
                            val botId = ids.getString(index)
                            botNames[botId].orEmpty().trim().removePrefix("@").equals(normalized, ignoreCase = true)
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
            id = "unified-team-${message.id}",
            role = if (message.senderType == SenderType.USER.name) "user" else "assistant",
            content = message.content,
            isStreaming = message.status == "STREAMING" && !isError,
            error = if (isError) message.content else null,
        )
    }
}
