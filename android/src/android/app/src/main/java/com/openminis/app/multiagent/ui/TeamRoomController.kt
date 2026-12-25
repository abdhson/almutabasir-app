package com.openminis.app.multiagent.ui

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.repository.BotRepository
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.multiagent.db.BlackboardEntryEntity
import com.openminis.app.multiagent.db.RunTraceEntity
import com.openminis.app.multiagent.db.TeamMessageEntity
import com.openminis.app.multiagent.db.TeamSessionEntity
import com.openminis.app.multiagent.db.TeamSubTaskEntity
import com.openminis.app.multiagent.model.AgentTeamConfig
import com.openminis.app.multiagent.model.TeamSubTaskSpec
import com.openminis.app.multiagent.model.BlackboardCategory
import com.openminis.app.multiagent.model.TeamSessionStatus
import com.openminis.app.multiagent.orchestration.AgentInvoker
import com.openminis.app.multiagent.orchestration.PendingToolAction
import com.openminis.app.multiagent.orchestration.TeamOrchestrator
import com.openminis.app.multiagent.orchestration.LlmAgentInvoker
import com.openminis.app.multiagent.orchestration.TeamToolAllowList
import com.openminis.app.multiagent.orchestration.TeamAgentIdentity
import com.openminis.app.multiagent.orchestration.RunLifecycleState
import com.openminis.app.provider.ProviderFactory
import com.openminis.app.multiagent.service.AgentTeamForegroundService
import com.openminis.app.multiagent.service.TeamExecutionScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.stateIn
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.ConcurrentHashMap
import com.openminis.app.tools.AgentTools
import org.json.JSONArray

internal fun sanitizeTeamExportText(value: String?): String = value.orEmpty()
    .replace(Regex("(?i)(api[_-]?key|access[_-]?token|refresh[_-]?token)\\s*[:=]\\s*[^,\\s}]+"), "$1=[محذوف]")
    .replace(Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"), "[معرّف محذوف]")

/** State holder for the team room. Room remains the source of truth for persisted data. */
class TeamRoomController(
    private val appContext: Context,
    private val database: AppDatabase,
    private val orchestrator: TeamOrchestrator,
    val sessionId: String,
) : ViewModel() {
    private val dao = database.agentTeamDao()
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, error ->
            if (error !is kotlinx.coroutines.CancellationException) {
                failRun("${error.javaClass.simpleName}: ${error.message ?: "فشل تشغيل الفريق"}")
            }
        },
    )
    private var runJob: Job? = null
    private val runLock = Any()
    private var lastRun: RunRequest? = null
    private var longRunActive = false
    private val runActive = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()
    private val _lifecycle = MutableStateFlow(RunLifecycleState.IDLE)
    val lifecycle: StateFlow<RunLifecycleState> = _lifecycle.asStateFlow()
    val activeHandles: StateFlow<List<String>> = orchestrator.activeHandles(sessionId).asStateFlow()

    val session: StateFlow<TeamSessionEntity?> = dao.observeSession(sessionId)
        .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)
    val messages: StateFlow<List<TeamMessageEntity>> = dao.observeMessages(sessionId)
        .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5_000), emptyList())
    val blackboard: StateFlow<List<BlackboardEntryEntity>> = dao.observeBlackboard(sessionId)
        .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5_000), emptyList())
    val subtasks: StateFlow<List<TeamSubTaskEntity>> = dao.observeSubtasks(sessionId)
        .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5_000), emptyList())
    val traces: StateFlow<List<RunTraceEntity>> = dao.observeRunTraces(sessionId)
        .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _pendingActions = MutableStateFlow<List<PendingToolAction>>(emptyList())
    val pendingActions: StateFlow<List<PendingToolAction>> = _pendingActions.asStateFlow()
    private val _runError = MutableStateFlow<String?>(null)
    val runError: StateFlow<String?> = _runError.asStateFlow()

    init {
        activeControllers[sessionId] = this
        scope.launch { detectInterruptedRun() }
    }

    fun start(
        config: AgentTeamConfig,
        prompt: String,
        botPrompts: Map<String, String>,
        invoker: AgentInvoker,
        allowedToolsByBot: Map<String, Set<String>> = emptyMap(),
        subTasks: List<TeamSubTaskSpec> = emptyList(),
        fallbackModelId: String? = null,
        modelIdsByBot: Map<String, String> = emptyMap(),
        identitiesByBot: Map<String, TeamAgentIdentity> = emptyMap(),
        resumeFromTurnId: String? = null,
    ) {
        synchronized(runLock) {
        if (closed.get()) return
        if (!runActive.compareAndSet(false, true)) return
        _isRunning.value = true
        _lifecycle.value = RunLifecycleState.RUNNING
        val longRun = config.memberBotIds.size > 1 || config.maxRounds > 1 || config.maxHopsPerTurn > 1
        longRunActive = longRun
        val request = RunRequest(config, prompt, botPrompts, invoker, allowedToolsByBot, subTasks, fallbackModelId, modelIdsByBot, identitiesByBot, resumeFromTurnId)
        lastRun = request
        val executionScope = if (longRun) TeamExecutionScope.scope else scope
        val job = executionScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                _runError.value = null
                if (longRun) startForeground("تشغيل ${config.name}")
                orchestrator.runTurn(
                    config = config,
                    sessionId = sessionId,
                    userPrompt = prompt,
                    botPrompts = botPrompts,
                    invoker = invoker,
                    allowedToolsByBot = allowedToolsByBot,
                    subTasks = subTasks,
                    fallbackModelId = fallbackModelId,
                    modelIdsByBot = modelIdsByBot,
                    identitiesByBot = identitiesByBot,
                    resumeFromTurnId = resumeFromTurnId,
                ).collect { refreshPending() }
                when (dao.getSession(sessionId)?.status) {
                    TeamSessionStatus.COMPLETED.name -> { _lifecycle.value = RunLifecycleState.COMPLETED; if (longRun) startForeground("اكتمل تشغيل ${config.name}") }
                    TeamSessionStatus.AWAITING_APPROVAL.name -> if (longRun) startForeground("بانتظار الموافقة")
                    TeamSessionStatus.CANCELLED.name -> { _lifecycle.value = RunLifecycleState.CANCELLED; if (longRun) startForeground("تم إلغاء الفريق") }
                    else -> {
                        _lifecycle.value = RunLifecycleState.FAILED
                        _runError.value = "لم يكتمل تشغيل الفريق"
                        if (longRun) startForeground("تعذر تشغيل الفريق")
                    }
                }
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                _runError.value = t.message ?: "فشل تشغيل الفريق"
                _lifecycle.value = RunLifecycleState.FAILED
                if (longRun) startForeground("تعذر تشغيل الفريق")
            } finally {
                refreshPending()
            }
        }
        runJob = job
        job.invokeOnCompletion {
            synchronized(runLock) {
                if (runJob === job) {
                    runJob = null
                    runActive.set(false)
                    _isRunning.value = false
                }
            }
        }
        job.start()
        }
    }

    fun retryLastRun() {
        if (closed.get() || runActive.get()) return
        lastRun?.let { start(it.config, it.prompt, it.botPrompts, it.invoker, it.allowedToolsByBot, it.subTasks, it.fallbackModelId, it.modelIdsByBot, it.identitiesByBot, it.resumeFromTurnId) }
    }

    /** Replays only the last persisted user prompt of an interrupted turn; prior effects remain intact. */
    fun restartInterrupted(config: AgentTeamConfig, botRepository: BotRepository, providerRepository: ProviderRepository) {
        scope.launch {
            detectInterruptedRun()
            val oldTurn = dao.getSession(sessionId)?.takeIf { it.status == TeamSessionStatus.INTERRUPTED.name }?.activeTurnId
            if (oldTurn == null) {
                _runError.value = "لا توجد جولة منقطعة قابلة لإعادة التشغيل"
                return@launch
            }
            val prompt = dao.messages(sessionId).lastOrNull {
                it.turnId == oldTurn && it.senderType == "USER" && it.messageKind == "USER_PROMPT"
            }?.content
            if (prompt.isNullOrBlank()) {
                _runError.value = "تعذر العثور على طلب الجولة المنقطعة"
                return@launch
            }
            startUsingRepositories(config, prompt, botRepository, providerRepository, oldTurn)
        }
    }

    private suspend fun detectInterruptedRun() {
        if (runActive.get()) return
        val current = dao.getSession(sessionId) ?: return
        val oldTurn = current.activeTurnId ?: return
        val now = System.currentTimeMillis()
        val staleBefore = now - STALE_TURN_MS
        if (current.status !in setOf(TeamSessionStatus.RUNNING.name, TeamSessionStatus.PAUSED.name, TeamSessionStatus.AWAITING_APPROVAL.name) || current.updatedAt > staleBefore) return
        if (dao.markSessionInterrupted(sessionId, oldTurn, staleBefore, now) != 1) return
        val startedAt = dao.runTraces(sessionId).firstOrNull { it.turnId == oldTurn && it.event == "run_started" }?.startedAt ?: current.updatedAt
        dao.insertRunTraceForTurn(sessionId, oldTurn, RunTraceEntity(
            id = java.util.UUID.randomUUID().toString(), sessionId = sessionId, turnId = oldTurn,
            actorBotId = "orchestrator", targetBotIdsJson = "[]", event = "run_interrupted",
            startedAt = startedAt, durationMs = (now - startedAt).coerceAtLeast(0), inputTokens = 0, outputTokens = 0,
            error = "انقطع التشغيل قبل حفظ حالة نهائية؛ لم تُستأنف الجولة تلقائياً",
            metadataJson = org.json.JSONObject().put("restart_of", oldTurn).put("reason", "stale heartbeat").toString(),
        ))
    }

    /** Builds the same provider path used by the app without copying credentials into team data. */
    fun startUsingRepositories(
        config: AgentTeamConfig,
        prompt: String,
        botRepository: BotRepository,
        providerRepository: ProviderRepository,
        resumeFromTurnId: String? = null,
    ) {
        scope.launch {
            detectInterruptedRun()
            val bots = config.memberBotIds.mapNotNull { botRepository.getBot(it) }
            if (bots.size != config.memberBotIds.distinct().size) {
                failRun("أحد بوتات الفريق غير موجود")
                return@launch
            }
            // Read exactly one config snapshot; validate and construct providers from these same objects.
            val providerConfig = providerRepository.config.value
            val bindings = linkedMapOf<String, ValidTeamProviderBinding>()
            for (bot in bots) {
                val binding = resolveTeamProviderBinding(bot, providerConfig).getOrElse { error ->
                    failRun(error.message ?: "إعداد النموذج أو المزوّد غير صالح")
                    return@launch
                }
                bindings[bot.id] = binding
            }
            val providers = linkedMapOf<String, com.openminis.app.provider.LLMProvider>()
            for (binding in bindings.values.distinctBy { it.modelEntry.id }) {
                val apiKey = providerRepository.usableApiKey(binding.providerInstance)
                if (apiKey == null) {
                    failRun("تعذر العثور على بيانات اعتماد صالحة للمزوّد ${binding.providerInstance.label}")
                    return@launch
                }
                providers[binding.modelEntry.id] = ProviderFactory.create(
                    instance = binding.providerInstance,
                    apiKey = apiKey,
                    model = binding.modelEntry.model,
                    context = appContext,
                )
            }
            val modelIds = bots.associate { it.id to it.modelEntryId }
            val prompts = bots.associate { it.id to it.systemPrompt }
            val identities = bots.associate { bot ->
                bot.id to TeamAgentIdentity(bot.name, bot.name.removePrefix("@").trim(), bot.description.ifBlank { "عضو الفريق" }, bots.filter { it.id != bot.id }.map { "${it.name} — ${it.description.ifBlank { "عضو الفريق" }}" })
            }
            val allowed = bots.associate { bot ->
                bot.id to runCatching {
                    val array = JSONArray(bot.mcpIdsJson)
                    val requestedIds = List(array.length()) { array.getString(it) }.toSet()
                    TeamToolAllowList.resolve(requestedIds, AgentTools.makeAgentTools().map { it.name }.toSet()).localToolIds
                }.getOrDefault(emptySet())
            }
            val defaultModel = config.memberBotIds.asSequence().mapNotNull { modelIds[it] }.firstOrNull()
            if (defaultModel == null || providers.isEmpty()) {
                failRun("لا يوجد نموذج أو موصل صالح للفريق")
                return@launch
            }
            val invoker = LlmAgentInvoker(providers, defaultModel)
            start(config, prompt, prompts, invoker, allowed, fallbackModelId = defaultModel, modelIdsByBot = modelIds, identitiesByBot = identities, resumeFromTurnId = resumeFromTurnId)
        }
    }
    private fun failRun(message: String) {
        _runError.value = sanitizeTeamExportText(message)
        _lifecycle.value = RunLifecycleState.FAILED
        _isRunning.value = false
    }
    fun pause() { if (!closed.get() && runActive.get()) { orchestrator.pause(sessionId); if (longRunActive) startForeground("الفريق متوقف مؤقتاً") } }
    fun resume() { if (!closed.get() && runActive.get()) { orchestrator.resume(sessionId); if (longRunActive) startForeground("استئناف الفريق") } }
    fun cancel() {
        if (closed.get()) return
        synchronized(runLock) {
            if (!runActive.get()) return
            _lifecycle.value = RunLifecycleState.CANCELLING
        }
        scope.launch {
            val job = synchronized(runLock) { runJob }
            orchestrator.cancel(sessionId)
            // Cancellation is not complete until the actor tree has unwound and its
            // finally block has persisted the terminal state.
            job?.join()
            synchronized(runLock) {
                runActive.set(false)
                _isRunning.value = false
                runJob = null
                _lifecycle.value = RunLifecycleState.CANCELLED
            }
            startForeground("تم إلغاء الفريق")
        }
    }

    /** Cancel the current run and wait until its job has fully unwound. */
    suspend fun cancelAndJoin() {
        if (closed.get()) return
        val job = synchronized(runLock) {
            if (!runActive.get()) return
            _lifecycle.value = RunLifecycleState.CANCELLING
            runJob
        }
        orchestrator.cancel(sessionId)
        job?.join()
        synchronized(runLock) {
            runActive.set(false)
            _isRunning.value = false
            if (runJob === job) runJob = null
            _lifecycle.value = RunLifecycleState.CANCELLED
        }
    }
    fun interruptWithUserMessage(message: String) { if (!closed.get() && message.isNotBlank()) orchestrator.interruptWithUserMessage(sessionId, message) }

    fun approvePendingAction(actionId: String, note: String? = null) = resolvePending { orchestrator.approvePendingAction(actionId, note) }
    fun rejectPendingAction(actionId: String, note: String? = null) = resolvePending { orchestrator.rejectPendingAction(actionId, note) }
    private fun resolvePending(action: suspend () -> Unit) {
        if (closed.get()) return
        scope.launch {
            try { action() }
            catch (error: kotlinx.coroutines.CancellationException) { throw error }
            catch (error: Exception) { _runError.value = error.message ?: "تعذر حفظ قرار الموافقة" }
            finally { refreshPending() }
        }
    }
    fun refreshPending() { _pendingActions.value = orchestrator.pendingActions(sessionId) }
    fun renameSession(title: String) { scope.launch { dao.renameSession(sessionId, title.trim().ifBlank { "جلسة فريق" }) } }
    fun clearMessages() { scope.launch { dao.deleteMessagesForSession(sessionId) } }

    fun exportMarkdown(): String = buildString {
        appendLine("# جلسة الفريق")
        messages.value.forEach { appendLine("- ${sanitizeTeamExportText(it.senderBotId ?: "المستخدم")} (${it.messageKind}): ${sanitizeTeamExportText(it.content)}") }
        appendLine("\n## Blackboard")
        blackboard.value.forEach { appendLine("- ${it.category}: ${sanitizeTeamExportText(it.key)} = ${sanitizeTeamExportText(it.valueJson)}") }
        appendLine("\n## Run Trace")
        traces.value.forEach { appendLine("- ${sanitizeTeamExportText(it.event)} · ${sanitizeTeamExportText(it.actorBotId)} · ${it.durationMs}ms") }
    }

    fun exportJson(): String = org.json.JSONObject().apply {
        put("session", "team-session")
        put("messages", org.json.JSONArray(messages.value.map { org.json.JSONObject().put("sender", sanitizeTeamExportText(it.senderBotId)).put("kind", it.messageKind).put("content", sanitizeTeamExportText(it.content)) }))
        put("blackboard", org.json.JSONArray(blackboard.value.map { org.json.JSONObject().put("category", it.category).put("key", sanitizeTeamExportText(it.key)).put("value", sanitizeTeamExportText(it.valueJson)) }))
        put("runTrace", org.json.JSONArray(traces.value.map { org.json.JSONObject().put("event", sanitizeTeamExportText(it.event)).put("actor", sanitizeTeamExportText(it.actorBotId)).put("durationMs", it.durationMs) }))
    }.toString(2)

    fun upsertBlackboard(category: BlackboardCategory, key: String, value: String) {
        scope.launch {
            dao.upsertBlackboard(com.openminis.app.multiagent.db.BlackboardEntryEntity(
                id = "$sessionId:$key", sessionId = sessionId, key = key,
                category = category.name, valueJson = org.json.JSONObject.quote(value),
                authorBotId = null, version = 1, updatedAt = System.currentTimeMillis(),
            ))
        }
    }

    private fun startForeground(status: String) {
        val intent = Intent(appContext, AgentTeamForegroundService::class.java)
            .putExtra(AgentTeamForegroundService.EXTRA_STATUS, status)
        runCatching { androidx.core.content.ContextCompat.startForegroundService(appContext, intent) }
            .onFailure { _runError.value = it.message ?: "تعذر بدء خدمة الفريق" }
    }

    fun close() {
        synchronized(runLock) {
        if (!closed.compareAndSet(false, true)) return
        activeControllers.remove(sessionId, this)
        if (!longRunActive || !runActive.get()) {
            orchestrator.cancel(sessionId)
            runJob?.cancel()
            orchestrator.close()
        }
        scope.cancel()
        }
    }

    override fun onCleared() { close(); super.onCleared() }

    private data class RunRequest(
        val config: AgentTeamConfig,
        val prompt: String,
        val botPrompts: Map<String, String>,
        val invoker: AgentInvoker,
        val allowedToolsByBot: Map<String, Set<String>>,
        val subTasks: List<TeamSubTaskSpec>,
        val fallbackModelId: String?,
        val modelIdsByBot: Map<String, String>,
        val identitiesByBot: Map<String, TeamAgentIdentity>,
        val resumeFromTurnId: String?,
    )

    companion object {
        private const val STALE_TURN_MS = 45_000L
        private val activeControllers = ConcurrentHashMap<String, TeamRoomController>()

        fun cancelSessions(sessionIds: Collection<String>) {
            sessionIds.forEach { activeControllers[it]?.cancel() }
        }

        suspend fun cancelSessionsAndJoin(sessionIds: Collection<String>) {
            sessionIds.forEach { activeControllers[it]?.cancelAndJoin() }
        }

        fun factory(context: Context, sessionId: String, orchestrator: TeamOrchestrator): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = TeamRoomController(
                    context.applicationContext,
                    AppDatabase.getInstance(context),
                    orchestrator,
                    sessionId,
                ) as T
            }
    }
}
