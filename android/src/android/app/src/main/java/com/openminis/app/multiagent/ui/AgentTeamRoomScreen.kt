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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
    onBack: () -> Unit,
    onOpenBlackboard: () -> Unit = {},
) {
    val session by controller.session.collectAsState()
    val messages by controller.messages.collectAsState()
    val pending by controller.pendingActions.collectAsState()
    val traces by controller.traces.collectAsState()
    var input by remember { mutableStateOf("") }
    var deliberation by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var menuOpen by remember { mutableStateOf(false) }
    var renameOpen by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(teamName) }
    val context = LocalContext.current
    val suggestions = if (input.contains("@") && !input.substringAfterLast("@").contains(" ")) {
        (listOf("@all") + handles.map { "@$it" }).distinct()
    } else emptyList()

    Column(Modifier.fillMaxSize().imePadding().navigationBarsPadding().padding(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = onBack) { Text("رجوع") }
            Column(Modifier.weight(1f)) {
                Text(teamName)
                Text("$mode · ${session?.status ?: TeamSessionStatus.IDLE.name} · الجولة ${session?.currentRound ?: 0}", color = Color.Gray)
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
            Button(onClick = { controller.resume() }) { Text("استئناف") }
            OutlinedButton(onClick = { controller.pause() }) { Text("إيقاف مؤقت") }
            OutlinedButton(onClick = { controller.cancel() }) { Text("إلغاء") }
            TextButton(onClick = { controller.retryLastRun() }) { Text("إعادة المحاولة") }
        }
        Text("الوكلاء: ${if (session?.status == TeamSessionStatus.RUNNING.name) "● يعملون" else "○ ينتظرون"} · التوكنات ${session?.totalInputTokens ?: 0}/${session?.totalOutputTokens ?: 0}", color = Color.Gray)
        val canShowDeliberation = mode == "DEBATE_4PHASE" || mode == "ORCHESTRATOR_WORKER"
        if (canShowDeliberation) TextButton(onClick = { deliberation = !deliberation }) { Text(if (deliberation) "إخفاء مسار المداولة والنقاش الداخلي" else "عرض مسار المداولة (${traces.size})") }
        if (deliberation && canShowDeliberation) {
            messages.filter { it.isInternalDeliberation }.takeLast(20).forEach { message -> TeamMessageCard(message) }
            traces.takeLast(20).forEach { trace -> Text("${trace.event} · ${trace.actorBotId} · ${trace.durationMs}ms", color = Color.Gray) }
            messages.lastOrNull { it.messageKind == "FINAL" }?.let { message ->
                Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(10.dp)) { Text("النتيجة النهائية", color = Color(0xFF9FE6B8)); Text(message.content) } }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(messages, key = { it.id }) { message -> TeamMessageCard(message) }
            if (pending.isNotEmpty()) item(key = "approval-header") { Text("بانتظار موافقتك", color = Color(0xFFE7C66A)) }
            pending.forEach { action ->
                item(key = "approval-${action.id}") {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp)) {
                            Text("${action.botId} يطلب تنفيذ ${action.call.toolId}")
                            Text(action.call.argumentsJson, color = Color.Gray)
                            OutlinedTextField(note, { note = it }, label = { Text("ملاحظة اختيارية") }, modifier = Modifier.fillMaxWidth())
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { controller.approvePendingAction(action.id, note.ifBlank { null }); note = "" }) { Text("موافقة وتنفيذ") }
                                TextButton(onClick = { controller.rejectPendingAction(action.id, note.ifBlank { null }); note = "" }) { Text("رفض") }
                            }
                        }
                    }
                }
            }
        }
        if (mode == "GROUP_CHAT_MENTION" && messages.any { it.targetBotIdsJson != "[]" }) Text("@mention handoff ظاهر في المحادثة", color = Color(0xFF8EBBFF))
        if (suggestions.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                suggestions.forEach { suggestion -> TextButton(onClick = { input = input.substringBeforeLast("@") + suggestion + " " }) { Text(suggestion) } }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(input, { input = it }, label = { Text("رسالة إلى الفريق — @all أو @handle") }, modifier = Modifier.weight(1f))
            Button(enabled = input.isNotBlank() && botRepository != null && providerRepository != null, onClick = {
                if (botRepository != null && providerRepository != null) controller.startUsingRepositories(teamConfig, input, botRepository, providerRepository)
                input = ""
            }) { Text("إرسال") }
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
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, filename)
        putExtra(Intent.EXTRA_TEXT, text)
    }, "مشاركة سجل الفريق"))
}

@Composable
private fun TeamMessageCard(message: TeamMessageEntity) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(10.dp)) {
            Text("${message.senderBotId ?: "المستخدم"} · ${message.messageKind} · ${message.modelUsed ?: "—"}", color = Color.Gray)
            Text(message.content)
            if (message.targetBotIdsJson != "[]") Text("handoff: ${message.targetBotIdsJson}", color = Color(0xFF8EBBFF))
        }
    }
}
