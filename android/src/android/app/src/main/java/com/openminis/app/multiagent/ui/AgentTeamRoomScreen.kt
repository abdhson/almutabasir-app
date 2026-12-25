package com.openminis.app.multiagent.ui

import android.content.Intent
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.openminis.app.data.repository.BotRepository
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.multiagent.db.TeamMessageEntity
import com.openminis.app.multiagent.model.AgentTeamConfig
import com.openminis.app.multiagent.orchestration.TeamOutputParser
import com.openminis.app.multiagent.orchestration.RunLifecycleState

@Composable
fun AgentTeamRoomScreen(
    controller: TeamRoomController,
    teamName: String,
    mode: String,
    teamConfig: AgentTeamConfig,
    botRepository: BotRepository?,
    providerRepository: ProviderRepository?,
    handles: List<String> = emptyList(),
    botNames: Map<String, String> = emptyMap(),
    onBack: () -> Unit,
    onOpenBlackboard: () -> Unit = {},
) {
    val session by controller.session.collectAsState()
    val messages by controller.messages.collectAsState()
    val pending by controller.pendingActions.collectAsState()
    val traces by controller.traces.collectAsState()
    val runError by controller.runError.collectAsState()
    val activeHandles by controller.activeHandles.collectAsState()
    val lifecycle by controller.lifecycle.collectAsState()
    val modelLabels = teamModelLabels(providerRepository)
    val lifecycleStatus = when (lifecycle) {
        RunLifecycleState.CANCELLING -> "CANCELLING"
        RunLifecycleState.CANCELLED -> "CANCELLED"
        else -> session?.status
    }
    val actions = teamRoomActions(lifecycleStatus)
    var input by remember(controller) { mutableStateOf("") }
    var deliberation by remember(controller) { mutableStateOf(false) }
    val notes = remember(controller) { mutableStateMapOf<String, String>() }
    var menuOpen by remember { mutableStateOf(false) }
    var renameOpen by remember { mutableStateOf(false) }
    var rename by remember(teamName) { mutableStateOf(teamName) }
    val context = LocalContext.current
    val suggestions = teamMentionSuggestions(input, handles)
    val canShowDeliberation = mode == "DEBATE_4PHASE" || mode == "ORCHESTRATOR_WORKER"
    val totalSteps = teamTotalSteps(mode, teamConfig.memberBotIds.size, teamConfig.maxRounds, teamConfig.maxHopsPerTurn)
    val terminal = session?.status in setOf("COMPLETED", "FAILED", "CANCELLED", "INTERRUPTED")
    val visibleMessages = if (!deliberation) teamVisibleMessages(messages, terminal) else messages
    val listState = rememberLazyListState()
    var previousVisibleMessageCount by remember(controller) { mutableStateOf(visibleMessages.size) }
    LaunchedEffect(visibleMessages.size, deliberation) {
        val previousCount = previousVisibleMessageCount
        val nearBottom = visibleMessages.size > previousCount &&
            wasNearBottomBeforeAppend(listState.firstVisibleItemIndex, previousCount)
        if (nearBottom) listState.animateScrollToItem(visibleMessages.lastIndex)
        previousVisibleMessageCount = visibleMessages.size
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding().imePadding().navigationBarsPadding().padding(12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onBack) { Text("رجوع", maxLines = 1, softWrap = false) }
                    Column(Modifier.weight(1f)) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            isolateTeamHandles(teamSessionHeaderTitle(session?.title, teamName)),
                            color = MaterialTheme.colorScheme.onBackground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            softWrap = false,
                        )
                        Text("${teamModeLabel(mode)} · ${teamSessionStatusLabel(lifecycleStatus)}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { menuOpen = true }) { Text("⋮") }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(text = { Text("إعادة تسمية الجلسة") }, onClick = { menuOpen = false; rename = session?.title ?: teamName; renameOpen = true })
                        DropdownMenuItem(text = { Text("مسح الرسائل") }, enabled = actions.canClear, onClick = { menuOpen = false; controller.clearMessages() })
                        DropdownMenuItem(text = { Text("تصدير Markdown") }, onClick = { menuOpen = false; share(context, controller.exportMarkdown(), "team-session.md") })
                        DropdownMenuItem(text = { Text("تصدير JSON") }, onClick = { menuOpen = false; share(context, controller.exportJson(), "team-session.json") })
                        if (canShowDeliberation) DropdownMenuItem(text = { Text(if (deliberation) "إخفاء المداولة" else "إظهار المداولة") }, onClick = { menuOpen = false; deliberation = !deliberation })
                        DropdownMenuItem(text = { Text("عرض لوحة الفريق") }, onClick = { menuOpen = false; onOpenBlackboard() })
                    }
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (actions.canResume) Button(onClick = { controller.resume() }) { Text("استئناف", maxLines = 1, softWrap = false) }
                    if (actions.canPause) OutlinedButton(onClick = { controller.pause() }) { Text("إيقاف مؤقت", maxLines = 1, softWrap = false) }
                    if (actions.canCancel) OutlinedButton(onClick = { controller.cancel() }) { Text("إلغاء التشغيل", maxLines = 1, softWrap = false) }
                    if (actions.canRetry) TextButton(onClick = {
                        if (session?.status == "INTERRUPTED" && botRepository != null && providerRepository != null) {
                            controller.restartInterrupted(teamConfig, botRepository, providerRepository)
                        } else controller.retryLastRun()
                    }) { Text("إعادة المحاولة", maxLines = 1, softWrap = false) }
                }
                Text(
                    "الجولة ${session?.currentRound ?: 0}/${teamConfig.maxRounds} · الخطوة ${(session?.currentHop ?: 0).coerceAtMost(totalSteps)}/$totalSteps",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(teamTokenSummary(session?.totalInputTokens, session?.totalOutputTokens, teamConfig.maxTokensPerRun), color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (actions.canCancel) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("الآن يكتب: ", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                    activeHandles.ifEmpty { listOf("@captain") }.forEachIndexed { index, handle ->
                        if (index > 0) Text("، ", color = MaterialTheme.colorScheme.primary)
                        LtrHandleText(handle, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                    }
                    Text(" · مهلة ${teamConfig.perAgentTimeoutSec}ث", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                }
                runError?.let { ApiErrorText(TeamOutputParser.displayMessage(it)) }
                if (canShowDeliberation) TextButton(onClick = { deliberation = !deliberation }) {
                    Text(if (deliberation) "إخفاء سجل التنفيذ" else "عرض سجل التنفيذ (${traces.size})")
                }
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(0.dp),
                ) {
                    items(visibleMessages, key = { it.id }) { message ->
                        TeamMessageCard(message, botNames, modelLabels)
                    }
                    if (deliberation && canShowDeliberation) {
                        items(traces.takeLast(20), key = { "trace-${it.id}" }) { trace ->
                            Text(
                                "${teamStageLabel(trace.event)}${trace.error?.let { " · $it" }.orEmpty()} · ${teamBotDisplayName(trace.actorBotId, botNames, "منسق الفريق")}",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (pending.isNotEmpty()) item(key = "approval-header") { Text("بانتظار موافقتك", color = MaterialTheme.colorScheme.tertiary) }
                    pending.forEach { action ->
                        item(key = "approval-${action.id}") {
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("${teamBotDisplayName(action.botId, botNames)} يطلب تنفيذ ${action.call.toolId}")
                                    Text(action.call.argumentsJson, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr), textAlign = TextAlign.Left)
                                    val actionNote = notes[action.id].orEmpty()
                                    OutlinedTextField(actionNote, { notes[action.id] = it }, label = { Text("ملاحظة") }, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp))
                                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(enabled = actions.canApprove, onClick = { controller.approvePendingAction(action.id, actionNote.ifBlank { null }); notes.remove(action.id) }) { Text("موافقة وتنفيذ", maxLines = 1, softWrap = false) }
                                        TextButton(enabled = actions.canApprove, onClick = { controller.rejectPendingAction(action.id, actionNote.ifBlank { null }); notes.remove(action.id) }) { Text("رفض", maxLines = 1, softWrap = false) }
                                    }
                                }
                            }
                        }
                    }
                }
                if (suggestions.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        suggestions.forEach { suggestion ->
                            TextButton(onClick = { input = input.substringBeforeLast("@") + suggestion + " " }) { Text(isolateTeamHandles(suggestion), maxLines = 1, softWrap = false) }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        label = { Text("رسالتك", maxLines = 1) },
                        placeholder = {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("اكتب للفريق أو استخدم")
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { Text("@all") }
                            }
                        },
                        minLines = 2,
                        maxLines = 5,
                        visualTransformation = TeamHandleVisualTransformation,
                        modifier = Modifier.weight(1f).heightIn(min = 92.dp),
                    )
                    Button(
                        enabled = actions.canSend && input.isNotBlank() && botRepository != null && providerRepository != null,
                        onClick = {
                            if (botRepository != null && providerRepository != null) {
                                val prompt = input
                                input = ""
                                controller.startUsingRepositories(teamConfig, prompt, botRepository, providerRepository)
                            }
                        },
                        modifier = Modifier.widthIn(min = 52.dp).heightIn(min = 48.dp),
                    ) { Text("إرسال", maxLines = 1, softWrap = false) }
                }
            }
        }
        if (renameOpen) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { renameOpen = false },
                title = { Text("إعادة تسمية الجلسة") },
                text = { OutlinedTextField(rename, { rename = it }, label = { Text("الاسم") }) },
                confirmButton = { TextButton(onClick = { controller.renameSession(rename); renameOpen = false }) { Text("حفظ") } },
                dismissButton = { TextButton(onClick = { renameOpen = false }) { Text("إلغاء") } },
            )
        }
    }
}

internal fun sharePayload(text: String, maxBytes: Int = MAX_SHARE_BYTES): String {
    if (text.isBlank()) return ""
    val marker = "\n\n[تم اختصار السجل لتفادي تجاوز حد المشاركة]"
    if (text.toByteArray(Charsets.UTF_8).size <= maxBytes) return text
    val budget = (maxBytes - marker.toByteArray(Charsets.UTF_8).size).coerceAtLeast(0)
    var end = text.length
    while (end > 0 && text.substring(0, end).toByteArray(Charsets.UTF_8).size > budget) end--
    return text.substring(0, end) + marker
}

private fun share(context: android.content.Context, text: String, filename: String) {
    val safeText = sharePayload(text)
    if (safeText.isBlank()) return
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, filename)
        putExtra(Intent.EXTRA_TEXT, safeText)
    }
    runCatching {
        if (intent.resolveActivity(context.packageManager) != null) context.startActivity(Intent.createChooser(intent, "مشاركة سجل الفريق"))
    }
}

internal const val MAX_SHARE_BYTES = 100_000

@Composable
private fun TeamMessageCard(message: TeamMessageEntity, botNames: Map<String, String>, modelLabels: Map<String, String>) {
    val isUser = message.senderType == "USER"
    val content = isolateTeamMessageText(if (isUser) message.content else TeamOutputParser.displayMessage(message.content))
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val sender = when (message.senderType) {
                "USER" -> "أنت"
                "SYSTEM" -> "النظام"
                "ORCHESTRATOR" -> "منسق الفريق"
                else -> teamBotDisplayName(message.senderBotId, botNames)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (sender.startsWith("@")) LtrHandleText(sender, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
                else Text(sender, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
                Text(" · ${teamMessageKindLabel(message.messageKind)} · ${teamMessageStatusLabel(message.status)}", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!isUser && message.modelUsed != null) {
                Text(teamModelDisplayName(message.modelUsed, modelLabels), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium.copy(textDirection = TextDirection.Content))
            }
            if (message.messageKind == "ERROR") ApiErrorText(content)
            else if (content.isNotBlank()) Text(content, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content))
        }
    }
}

@Composable
private fun ApiErrorText(content: String) {
    Text(content.ifBlank { "تعذر تنفيذ الطلب لدى المزوّد." }, modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Left, style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr))
}

private val TeamHandleVisualTransformation = VisualTransformation { original ->
    val display = teamHandleInputDisplay(original.text)
    TransformedText(AnnotatedString(display.text), object : OffsetMapping {
        override fun originalToTransformed(offset: Int): Int = display.originalOffsets[offset.coerceIn(display.originalOffsets.indices)]
        override fun transformedToOriginal(offset: Int): Int = display.transformedOffsets[offset.coerceIn(display.transformedOffsets.indices)]
    })
}
