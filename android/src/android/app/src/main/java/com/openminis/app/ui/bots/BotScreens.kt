package com.openminis.app.ui.bots

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.openminis.app.data.db.BotEntity
import com.openminis.app.data.repository.BotRepository
import com.openminis.app.multiagent.repository.AgentTeamRepository
import com.openminis.app.multiagent.ui.isolateTeamHandles
import com.openminis.app.multiagent.ui.LtrHandleText
import com.openminis.app.multiagent.ui.teamRoleDescriptionForDisplay
import com.openminis.app.multiagent.orchestration.RunEvent
import com.openminis.app.multiagent.orchestration.RunPolicy
import com.openminis.app.data.repository.MCPRepository
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.ui.chat.ChatViewModel
import com.openminis.app.ui.components.PickerModalityFilter
import com.openminis.app.ui.components.UnifiedModelPickerSheet
import com.openminis.app.ui.theme.ChatColors
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.delay
import org.json.JSONArray

private val LabGold = Color(0xFFD4AF37)

object BotLabDraftHolder {
    var draft: BotDraft? = null
}

@Composable
fun BotListScreen(
    botRepository: BotRepository,
    providerRepository: ProviderRepository,
    mcpRepository: MCPRepository?,
    onBack: () -> Unit,
    onEdit: (String?) -> Unit,
    onOpenChat: (String) -> Unit,
    onOpenTeams: () -> Unit = {},
) {
    val bots by botRepository.observeBots().collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val teamRepository = remember(context) { AgentTeamRepository(com.openminis.app.data.db.AppDatabase.getInstance(context)) }
    var deleteTarget by remember { mutableStateOf<BotEntity?>(null) }
    var teamDeleteWarning by remember { mutableStateOf<Pair<BotEntity, List<String>>?>(null) }
    Column(Modifier.fillMaxSize().background(ChatColors.background).statusBarsPadding().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = onBack) { Text("رجوع") }
            Text("المختبر والبوتات", color = MaterialTheme.colorScheme.onBackground, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = onOpenTeams) { Text("الفرق") }
            Button(onClick = { onEdit(null) }) { Text("إنشاء") }
        }
        Spacer(Modifier.height(12.dp))
        if (bots.isEmpty()) {
            Text("أنشئ بوتًا بتعليماته ونموذجه، ثم اختبره قبل الحفظ.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(bots, key = { it.id }) { bot ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.SmartToy, contentDescription = null, tint = LabGold, modifier = Modifier.size(34.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            if (bot.name.trim().startsWith("@")) LtrHandleText(bot.name.trim(), color = MaterialTheme.colorScheme.onSurface, maxLines = 1, softWrap = false, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold))
                            else Text(isolateTeamHandles(bot.name), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                            if (bot.description.isNotBlank()) Text(teamRoleDescriptionForDisplay(bot.description), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                            Text("إصدار التعليمات ${bot.configVersion}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = {
                            scope.launch {
                                val session = botRepository.existingSessionForBot(bot.id)
                                    ?: botRepository.createBotSession(bot)
                                val enabledMcpIds = mcpIds(bot).toSet()
                                withContext(Dispatchers.IO) {
                                    mcpRepository?.servers?.value?.forEach { server ->
                                        mcpRepository.setSessionOverride(session.id, server.id, server.id in enabledMcpIds)
                                    }
                                }
                                onOpenChat(session.id)
                            }
                        }) { Icon(Icons.Outlined.PlayArrow, contentDescription = "فتح المحادثة", tint = LabGold) }
                        IconButton(onClick = { onEdit(bot.id) }) { Icon(Icons.Outlined.Edit, contentDescription = "تعديل", tint = MaterialTheme.colorScheme.onSurface) }
                        IconButton(onClick = { scope.launch { botRepository.copy(bot) } }) { Icon(Icons.Outlined.ContentCopy, contentDescription = "نسخ", tint = MaterialTheme.colorScheme.onSurface) }
                        IconButton(onClick = { deleteTarget = bot }) { Icon(Icons.Outlined.Delete, contentDescription = "حذف", tint = MaterialTheme.colorScheme.onSurface) }
                    }
                }
            }
        }
    }
    deleteTarget?.let { bot ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("حذف البوت؟") },
            text = { Text("سيُحذف البوت وكل جلساته المرتبطة به فقط. لن تُحذف أي جلسة عامة.") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        val teams = teamRepository.teamsUsingBot(bot.id)
                        if (teams.isNotEmpty()) teamDeleteWarning = bot to teams.map { it.name }
                        else { botRepository.deleteBotAndSessions(bot.id); deleteTarget = null }
                    }
                }) { Text("حذف") }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("إلغاء") } },
        )
    }
    teamDeleteWarning?.let { (bot, teams) ->
        AlertDialog(
            onDismissRequest = { teamDeleteWarning = null },
            title = { Text("البوت مشارك في فريق") },
            text = { Text("لا يمكن حذف ${bot.name} بصمت. الفرق المتأثرة: ${teams.joinToString("، ")}. أزل البوت من هذه الفرق أولاً.") },
            confirmButton = { TextButton(onClick = { teamDeleteWarning = null }) { Text("حسناً") } },
        )
    }
}

@Composable
fun BotEditorScreen(
    bot: BotEntity?,
    botRepository: BotRepository,
    providerRepository: ProviderRepository,
    mcpRepository: MCPRepository?,
    initialDraft: BotDraft? = null,
    onBack: () -> Unit,
    onSaved: (BotEntity) -> Unit,
    onLab: (BotDraft) -> Unit,
) {
    val config by providerRepository.config.collectAsState()
    val serversFlow = mcpRepository?.servers
        ?: remember { flowOf(emptyList<com.openminis.app.data.repository.MCPRepository.MCPServerConfig>()) }
    val servers by serversFlow.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var name by remember(bot?.id, initialDraft) { mutableStateOf(initialDraft?.name ?: bot?.name ?: "") }
    var icon by remember(bot?.id, initialDraft) { mutableStateOf(initialDraft?.iconKey ?: bot?.iconKey ?: "smart_toy") }
    var description by remember(bot?.id, initialDraft) { mutableStateOf(initialDraft?.description ?: bot?.description ?: "") }
    var prompt by remember(bot?.id, initialDraft) { mutableStateOf(initialDraft?.systemPrompt ?: bot?.systemPrompt ?: "") }
    var selectedId by remember(bot?.id, initialDraft) { mutableStateOf(initialDraft?.modelEntryId ?: bot?.modelEntryId) }
    var selectedMcps by remember(bot?.id, initialDraft) { mutableStateOf(initialDraft?.mcpIds ?: mcpIds(bot).toSet()) }
    var pickerOpen by remember { mutableStateOf(false) }
    val selectedEntry = config.modelEntries.firstOrNull { it.id == selectedId }
    val canTest = BotDraft(name, icon, description, prompt, selectedEntry?.id, selectedEntry?.providerInstanceId, selectedMcps).canStartLab()
    Column(Modifier.fillMaxSize().background(ChatColors.background).statusBarsPadding().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = onBack) { Text("رجوع") }
            Text(if (bot == null) "إنشاء بوت" else "تعديل البوت", color = MaterialTheme.colorScheme.onBackground, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Button(onClick = {
                val draft = BotDraft(name, icon, description, prompt, selectedEntry?.id, selectedEntry?.providerInstanceId, selectedMcps)
                if (!draft.canStartLab()) return@Button
                onLab(draft)
            }, enabled = canTest) { Text("اختبر") }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { OutlinedTextField(name, { name = it }, label = { Text("الاسم") }, modifier = Modifier.fillMaxWidth()) }
            item { OutlinedTextField(icon, { icon = it }, label = { Text("مفتاح الأيقونة") }, modifier = Modifier.fillMaxWidth()) }
            item { OutlinedTextField(description, { description = it }, label = { Text("الوصف") }, modifier = Modifier.fillMaxWidth()) }
            item { OutlinedTextField(prompt, { prompt = it }, label = { Text("تعليمات النظام") }, minLines = 7, modifier = Modifier.fillMaxWidth()) }
            item {
                OutlinedButton(onClick = { pickerOpen = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(selectedEntry?.model?.displayName ?: "اختيار النموذج")
                }
            }
            item { Text("الموصلات المتاحة", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface) }
            items(servers, key = { it.id }) { server ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    androidx.compose.material3.Checkbox(
                        checked = server.id in selectedMcps,
                        onCheckedChange = { checked -> selectedMcps = if (checked) selectedMcps + server.id else selectedMcps - server.id },
                    )
                    Column {
                        Text(server.id, color = MaterialTheme.colorScheme.onSurface)
                        if (!server.note.isNullOrBlank()) Text(server.note.orEmpty(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item {
                Button(onClick = {
                    if (selectedEntry == null) return@Button
                    scope.launch {
                        val saved = botRepository.save(
                            bot?.id, name, icon, description, prompt,
                            selectedEntry.id, selectedEntry.providerInstanceId,
                            JSONArray(selectedMcps.toList()).toString(),
                        )
                        onSaved(saved)
                    }
                }, enabled = name.isNotBlank() && prompt.isNotBlank() && selectedEntry != null, modifier = Modifier.fillMaxWidth()) { Text("حفظ البوت") }
            }
        }
    }
    if (pickerOpen) {
        UnifiedModelPickerSheet(
            providerRepository = providerRepository,
            title = "اختيار نموذج البوت",
            modalityFilter = PickerModalityFilter.ALL,
            boundGroup = null,
            boundGroupName = null,
            selectedId = selectedId,
            onSelect = { selectedId = it },
            onDismiss = { pickerOpen = false },
        )
    }
}

@Composable
fun BotLabScreen(
    draft: BotDraft,
    botRepository: BotRepository,
    chatRepository: com.openminis.app.data.repository.ChatRepository,
    providerRepository: ProviderRepository,
    memoryRepository: com.openminis.app.data.repository.MemoryRepository?,
    skillRepository: com.openminis.app.data.repository.SkillRepository?,
    mcpRepository: MCPRepository?,
    onBack: () -> Unit,
    onSave: (BotDraft) -> Unit,
) {
    val context = LocalContext.current
    var sessionId by remember { mutableStateOf<String?>(null) }
    var createdSessionId by remember { mutableStateOf<String?>(null) }
    var setupError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        if (!draft.canStartLab()) return@LaunchedEffect
        val entryId = draft.modelEntryId ?: return@LaunchedEffect
        try {
            val session = botRepository.createLabSession(draft.name, entryId, labIdentityPrompt(draft.name, draft.systemPrompt), 1)
            createdSessionId = session.id
            val enabledMcpIds = draft.mcpIds
            withContext(Dispatchers.IO) {
                mcpRepository?.servers?.value?.forEach { server ->
                    mcpRepository.setSessionOverride(session.id, server.id, server.id in enabledMcpIds)
                }
            }
            sessionId = session.id
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            setupError = error.message?.takeIf { it.isNotBlank() } ?: "تعذر تجهيز جلسة المختبر"
            createdSessionId?.let { botRepository.discardLabSession(it) }
            createdSessionId = null
        }
    }
    val vm = sessionId?.let { id ->
        remember(id) {
            ChatViewModel(id, chatRepository, providerRepository, context, memoryRepository, skillRepository, mcpRepository, botRepository)
        }
    }
    // Keep collectAsState calls unconditional. A conditional produceState slot can
    // be restored as SaveableHolder when the ViewModel appears after session creation.
    val messagesFlow = vm?.messages
        ?: remember { flowOf(emptyList<com.openminis.app.ui.chat.ChatMessage>()) }
    val streamingFlow = vm?.isStreaming
        ?: remember { flowOf(false) }
    val readyFlow = vm?.sessionReady
        ?: remember { flowOf(false) }
    val errorFlow = vm?.error
        ?: remember { flowOf<String?>(null) }
    val messages by messagesFlow.collectAsState(initial = emptyList())
    val isStreaming by streamingFlow.collectAsState(initial = false)
    val sessionReady by readyFlow.collectAsState(initial = false)
    val error by errorFlow.collectAsState(initial = null)
    val labPolicy = remember { RunPolicy(timeoutMs = 90_000L, maxAttempts = 1) }
    var labEvent by remember { mutableStateOf<RunEvent?>(null) }
    var labError by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    LaunchedEffect(messages.size, isStreaming) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(0)
    }
    LaunchedEffect(isStreaming) {
        if (isStreaming) {
            delay(labPolicy.timeoutMs)
            if (isStreaming) {
                vm?.cancelStream()
                labEvent = RunEvent.Failed(draft.name, "انتهت مهلة مختبر البوت", timedOut = true)
                labError = "انتهت مهلة الانتظار؛ أوقفنا الطلب ويمكنك تعديل المسودة ثم إعادة الإرسال."
            }
        } else if (labEvent is RunEvent.Started) {
            labEvent = RunEvent.Completed(draft.name, 0L)
        }
    }
    var input by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().background(ChatColors.background).statusBarsPadding().imePadding().navigationBarsPadding().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = onBack) { Text("إلغاء") }
            Text("مختبر ${draft.name}", color = MaterialTheme.colorScheme.onBackground, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Button(onClick = { onSave(draft) }, enabled = sessionId != null) { Text("حفظ البوت") }
        }
        if (isStreaming) {
            Text("البوت يعمل…", color = LabGold)
            OutlinedButton(onClick = {
                labEvent = RunEvent.Failed(draft.name, "أوقفه المستخدم")
                vm?.cancelStream()
            }) { Text("إيقاف البوت", maxLines = 1, softWrap = false) }
        }
        labEvent?.let { event ->
            val label = when (event) {
                is RunEvent.Started -> "بدأ التشغيل (محاولة ${event.attempt})"
                is RunEvent.Delta -> "استلام التقدم…"
                is RunEvent.Failed -> event.error
                is RunEvent.Completed -> "اكتمل التشغيل"
            }
            Text(label, color = if (event is RunEvent.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (vm != null && !sessionReady) Text("جارٍ تجهيز جلسة المختبر…", color = MaterialTheme.colorScheme.onSurfaceVariant)
        setupError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr)) }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr)) }
        labError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Text("هذه جلسة اختبار مؤقتة؛ لن تُحفظ كمحادثة دائمة عند الإلغاء.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, reverseLayout = true, contentPadding = PaddingValues(0.dp)) {
            items(messages.reversed(), key = { it.id }) { message ->
                Text(message.content, color = if (message.role == "user") LabGold else MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(vertical = 2.dp))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            // [MULTI-AGENT HOOK] Keep the temporary lab composer identity-specific.
            OutlinedTextField(input, { input = it }, label = { Text("رسالة") }, placeholder = { Text("اكتب إلى ${draft.name}") }, minLines = 2, modifier = Modifier.weight(1f).heightIn(min = 80.dp))
            IconButton(onClick = {
                if (sessionReady && !isStreaming && input.isNotBlank()) {
                    val text = input
                    labEvent = RunEvent.Started(draft.name, 1)
                    labError = null
                    vm?.sendMessage(text)
                }
            }, enabled = vm != null && sessionReady && !isStreaming && input.isNotBlank()) {
                Icon(Icons.Outlined.PlayArrow, contentDescription = "إرسال", tint = LabGold)
            }
        }
    }
    androidx.compose.runtime.DisposableEffect(sessionId) {
        // Capture the value now. Reading the delegated sessionId inside onDispose
        // deletes the NEW row when this effect changes from null to the lab ID,
        // leaving messages.session_id without its parent (SQLite error 787).
        val cleanup = BotLabSessionCleanup(
            sessionId = sessionId,
            cancelStream = { vm?.cancelStream() },
            discardSession = botRepository::discardLabSessionEventually,
        )
        onDispose { cleanup.dispose() }
    }
}

internal fun labIdentityPrompt(name: String, prompt: String): String =
    "أنت البوت المسمى $name. عرّف نفسك بهذا الاسم عند الحاجة.\n\n$prompt"

private fun mcpIds(bot: BotEntity?): List<String> = runCatching {
    val array = JSONArray(bot?.mcpIdsJson ?: "[]")
    List(array.length()) { array.getString(it) }
}.getOrDefault(emptyList())
