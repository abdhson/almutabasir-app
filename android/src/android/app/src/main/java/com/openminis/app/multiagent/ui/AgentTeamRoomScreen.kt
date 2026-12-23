package com.openminis.app.multiagent.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.openminis.app.multiagent.db.TeamMessageEntity
import com.openminis.app.data.repository.BotRepository
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.multiagent.model.AgentTeamConfig
import com.openminis.app.multiagent.model.TeamSessionStatus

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
    val isRunning by controller.isRunning.collectAsState()
    var input by remember { mutableStateOf("") }
    var deliberation by remember { mutableStateOf(false) }
    val notes = remember { mutableStateMapOf<String, String>() }
    var menuOpen by remember { mutableStateOf(false) }
    var renameOpen by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(teamName) }
    val context = LocalContext.current
    val mentionStart = input.lastIndexOf('@')
    val mentionQuery = if (mentionStart >= 0) input.substring(mentionStart + 1) else ""
    val validMention = mentionStart == 0 || (mentionStart > 0 && input[mentionStart - 1].isWhitespace())
    val suggestions = if (validMention && !mentionQuery.contains(" ")) {
        (listOf("@all") + handles.filter { it.startsWith(mentionQuery, ignoreCase = true) }.map { "@$it" }).distinct()
    } else emptyList()

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding().navigationBarsPadding().padding(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = onBack) { Text("رجوع") }
            Column(Modifier.weight(1f)) {
                Text(teamName, color = MaterialTheme.colorScheme.onBackground)
                Text("${modeLabel(mode)} · ${statusLabel(session?.status)} · الجولة ${session?.currentRound ?: 0}", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = onOpenBlackboard) { Text("Blackboard") }
            TextButton(onClick = { menuOpen = true }) { Text("⋮") }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text("إعادة تسمية الجلسة") }, onClick = { menuOpen = false; renameOpen = true })
                DropdownMenuItem(text = { Text("مسح الرسائل") }, onClick = { menuOpen = false; controller.clearMessages() })
                DropdownMenuItem(text = { Text("تصدير Markdown") }, onClick = { menuOpen = false; share(context, controller.exportMarkdown(), "team-session.md") })
                DropdownMenuItem(text = { Text("تصدير JSON") }, onClick = { menuOpen = false; share(context, controller.exportJson(), "team-session.json") })
                DropdownMenuItem(text = { Text(if (deliberation) "إخفاء المداولة" else "إظهار المداولة") }, onClick = { menuOpen = false; deliberation = !deliberation })
                DropdownMenuItem(text = { Text("عرض Blackboard") }, onClick = { menuOpen = false; onOpenBlackboard() })
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Button(enabled = isRunning && session?.status == TeamSessionStatus.PAUSED.name, onClick = { controller.resume() }) { Text("استئناف") }
            OutlinedButton(enabled = isRunning && session?.status == TeamSessionStatus.RUNNING.name, onClick = { controller.pause() }) { Text("إيقاف مؤقت") }
            OutlinedButton(enabled = isRunning, onClick = { controller.cancel() }) { Text("إلغاء") }
            TextButton(enabled = !isRunning, onClick = { controller.retryLastRun() }) { Text("إعادة المحاولة") }
        }
        val activeBot = messages.lastOrNull { it.senderBotId != null && it.messageKind != "ERROR" }?.senderBotId
        Text("الوكلاء: ${if (session?.status == TeamSessionStatus.RUNNING.name) "● يعملون" else "○ ينتظرون"} · التوكنات ${session?.totalInputTokens ?: 0}/${session?.totalOutputTokens ?: 0}", color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (session?.status == TeamSessionStatus.RUNNING.name) Text("يكتب الآن: ${activeBot?.let { botNames[it] ?: it } ?: "…"}", color = MaterialTheme.colorScheme.primary)
        controller.runError.collectAsState().value?.let { error -> Text(error, color = MaterialTheme.colorScheme.error) }
        val canShowDeliberation = mode == "DEBATE_4PHASE" || mode == "ORCHESTRATOR_WORKER"
        if (canShowDeliberation) TextButton(onClick = { deliberation = !deliberation }) { Text(if (deliberation) "إخفاء مسار المداولة والنقاش الداخلي" else "عرض مسار المداولة (${traces.size})") }
        if (deliberation && canShowDeliberation) {
            messages.filter { it.isInternalDeliberation }.takeLast(20).forEach { message -> TeamMessageCard(message) }
            traces.takeLast(20).forEach { trace -> Text("${trace.event} · ${trace.actorBotId} · ${trace.durationMs}ms", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            messages.lastOrNull { it.messageKind == "FINAL" }?.let { message ->
                Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(10.dp)) { Text("النتيجة النهائية", color = MaterialTheme.colorScheme.primary); Text(message.content, color = MaterialTheme.colorScheme.onSurface) } }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(messages, key = { it.id }) { message -> TeamMessageCard(message, botNames) }
            if (pending.isNotEmpty()) item(key = "approval-header") { Text("بانتظار موافقتك", color = MaterialTheme.colorScheme.tertiary) }
            pending.forEach { action ->
                item(key = "approval-${action.id}") {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp)) {
                            Text("${action.botId} يطلب تنفيذ ${action.call.toolId}")
                            Text(action.call.argumentsJson, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            val actionNote = notes[action.id].orEmpty()
                            OutlinedTextField(actionNote, { notes[action.id] = it }, label = { Text("ملاحظة اختيارية") }, modifier = Modifier.fillMaxWidth())
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { controller.approvePendingAction(action.id, actionNote.ifBlank { null }); notes.remove(action.id) }) { Text("موافقة وتنفيذ") }
                                TextButton(onClick = { controller.rejectPendingAction(action.id, actionNote.ifBlank { null }); notes.remove(action.id) }) { Text("رفض") }
                            }
                        }
                    }
                }
            }
        }
        if (mode == "GROUP_CHAT_MENTION" && messages.any { it.targetBotIdsJson != "[]" }) Text("@mention handoff ظاهر في المحادثة", color = MaterialTheme.colorScheme.primary)
        if (suggestions.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                suggestions.forEach { suggestion -> TextButton(onClick = { input = input.substringBeforeLast("@") + suggestion + " " }) { Text("\u2066$suggestion\u2069") } }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(input, { input = it }, label = { Text("رسالة إلى الفريق — @all أو @handle") }, modifier = Modifier.weight(1f))
            Button(enabled = !isRunning && input.isNotBlank() && botRepository != null && providerRepository != null, onClick = {
                if (botRepository != null && providerRepository != null) controller.startUsingRepositories(teamConfig, input, botRepository, providerRepository)
                input = ""
            }) { Text("إرسال") }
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

private fun share(context: android.content.Context, text: String, filename: String) {
    val safeText = if (text.length > MAX_SHARE_CHARS) {
        text.take(MAX_SHARE_CHARS) + "\n\n[تم اختصار السجل لتفادي تجاوز حد المشاركة]"
    } else {
        text
    }
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, filename)
        putExtra(Intent.EXTRA_TEXT, safeText)
    }
    runCatching {
        if (intent.resolveActivity(context.packageManager) != null) {
            context.startActivity(Intent.createChooser(intent, "مشاركة سجل الفريق"))
        }
    }
}

private const val MAX_SHARE_CHARS = 200_000

@Composable
private fun TeamMessageCard(message: TeamMessageEntity, botNames: Map<String, String> = emptyMap()) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(10.dp)) {
            val sender = message.senderBotId?.let { botNames[it] ?: it } ?: "المستخدم"
            Text("$sender · ${messageKindLabel(message.messageKind)} · ${message.modelUsed ?: "—"}", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(message.content, color = MaterialTheme.colorScheme.onSurface)
            if (message.targetBotIdsJson != "[]") Text("handoff: ${message.targetBotIdsJson}", color = MaterialTheme.colorScheme.primary)
        }
    }
}

private fun statusLabel(status: String?): String = when (status) {
    TeamSessionStatus.RUNNING.name -> "يعمل"
    TeamSessionStatus.AWAITING_APPROVAL.name -> "بانتظار الموافقة"
    TeamSessionStatus.PAUSED.name -> "متوقف مؤقتاً"
    TeamSessionStatus.COMPLETED.name -> "مكتمل"
    TeamSessionStatus.FAILED.name -> "فشل"
    TeamSessionStatus.CANCELLED.name -> "أُلغي"
    else -> "ينتظر"
}

private fun modeLabel(mode: String): String = when (mode) {
    "DEBATE_4PHASE" -> "مناظرة من أربع مراحل"
    "GROUP_CHAT_MENTION" -> "محادثة بالإشارات"
    "ORCHESTRATOR_WORKER" -> "منسق وعمال"
    "PIPELINE_SEQUENTIAL" -> "خط أنابيب متسلسل"
    else -> mode
}

private fun messageKindLabel(kind: String): String = when (kind) {
    "USER_PROMPT" -> "رسالة المستخدم"
    "FINAL" -> "النتيجة النهائية"
    "ERROR" -> "خطأ"
    "TOOL_RESULT" -> "نتيجة أداة"
    else -> kind
}
