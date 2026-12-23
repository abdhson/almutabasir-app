package com.openminis.app.multiagent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.openminis.app.data.repository.BotRepository
import com.openminis.app.multiagent.db.AgentTeamEntity
import com.openminis.app.multiagent.model.AgentTeamConfig
import com.openminis.app.multiagent.model.OrchestrationMode
import com.openminis.app.multiagent.repository.AgentTeamRepository
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.json.JSONArray

@Composable
fun AgentTeamEditorSheet(repository: AgentTeamRepository, target: AgentTeamEntity?, botRepository: BotRepository?, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val botsFlow = botRepository?.observeBots() ?: remember { flowOf(emptyList()) }
    val bots by botsFlow.collectAsState(initial = emptyList())
    var name by remember(target?.id) { mutableStateOf(target?.name ?: "فريق جديد") }
    var selected by remember(target?.id) { mutableStateOf(target?.let { parseEditorIds(it.memberBotIdsJson) } ?: bots.take(2).map { it.id }) }
    var captain by remember(target?.id) { mutableStateOf(target?.captainBotId ?: selected.firstOrNull().orEmpty()) }
    var mode by remember(target?.id) { mutableStateOf(target?.orchestrationMode ?: OrchestrationMode.DEBATE_4PHASE.name) }
    var autoSend by remember(target?.id) { mutableStateOf(target?.autoSendEnabled ?: true) }
    var approval by remember(target?.id) { mutableStateOf(target?.requireApprovalForDestructiveTools ?: true) }
    var rounds by remember(target?.id) { mutableStateOf(target?.maxRounds?.toString() ?: "3") }
    var hops by remember(target?.id) { mutableStateOf(target?.maxHopsPerTurn?.toString() ?: "6") }
    var tokens by remember(target?.id) { mutableStateOf(target?.maxTokensPerRun?.toString() ?: "40000") }
    var timeout by remember(target?.id) { mutableStateOf(target?.perAgentTimeoutSec?.toString() ?: "60") }
    var showDeliberation by remember(target?.id) { mutableStateOf(target?.showInternalDeliberationByDefault ?: false) }
    var advanced by remember { mutableStateOf(false) }
    LaunchedEffect(bots.size, target?.id) {
        if (target == null && selected.isEmpty() && bots.isNotEmpty()) {
            selected = bots.take(2).map { it.id }
            captain = selected.firstOrNull().orEmpty()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (target == null) "إنشاء فريق" else "محرر الفريق") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                OutlinedTextField(name, { name = it }, label = { Text("اسم الفريق") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("اختر 2 إلى 6 بوتات، ثم عيّن القائد", color = MaterialTheme.colorScheme.onSurfaceVariant)
                bots.forEach { bot ->
                    Row(Modifier.fillMaxWidth()) {
                        Checkbox(checked = bot.id in selected, onCheckedChange = { checked ->
                            selected = if (checked && selected.size < 6) (selected + bot.id).distinct() else selected - bot.id
                            if (captain !in selected && selected.isNotEmpty()) captain = selected.first()
                        })
                        Text("${bot.name} · ${if (captain == bot.id) "القائد" else "عضو"}", color = MaterialTheme.colorScheme.onSurface)
                        TextButton(onClick = { if (bot.id in selected) captain = bot.id }) { Text("اجعل قائداً") }
                    }
                }
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    OrchestrationMode.values().forEach { value ->
                        TextButton(onClick = { mode = value.name }, modifier = Modifier.fillMaxWidth()) { Text(orchestrationModeLabel(value)) }
                    }
                }
                Row { Checkbox(autoSend, { autoSend = it }); Text("إرسال تلقائي لرسائل الفريق", color = MaterialTheme.colorScheme.onSurface) }
                Row { Checkbox(approval, { approval = it }); Text("طلب موافقة للأدوات الخطرة", color = MaterialTheme.colorScheme.onSurface) }
                TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "إخفاء الإعدادات المتقدمة" else "الإعدادات المتقدمة") }
                if (advanced) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedTextField(rounds, { rounds = it.filter(Char::isDigit) }, label = { Text("الجولات") }, modifier = Modifier.weight(1f))
                        OutlinedTextField(hops, { hops = it.filter(Char::isDigit) }, label = { Text("القفزات") }, modifier = Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedTextField(tokens, { tokens = it.filter(Char::isDigit) }, label = { Text("التوكنات") }, modifier = Modifier.weight(1f))
                        OutlinedTextField(timeout, { timeout = it.filter(Char::isDigit) }, label = { Text("المهلة") }, modifier = Modifier.weight(1f))
                    }
                    Row { Checkbox(showDeliberation, { showDeliberation = it }); Text("إظهار المداولة افتراضياً", color = MaterialTheme.colorScheme.onSurface) }
                }
            }
        },
        confirmButton = { TextButton(enabled = name.isNotBlank() && selected.size in 2..6, onClick = {
            scope.launch {
                repository.save(AgentTeamConfig(
                    id = target?.id ?: java.util.UUID.randomUUID().toString(), name = name,
                    captainBotId = captain.ifBlank { selected.firstOrNull().orEmpty() }, memberBotIds = selected,
                    orchestrationMode = runCatching { OrchestrationMode.valueOf(mode) }.getOrDefault(OrchestrationMode.DEBATE_4PHASE),
                    autoSendEnabled = autoSend, requireApprovalForDestructiveTools = approval,
                    maxRounds = rounds.toIntOrNull()?.coerceIn(1, 10) ?: 3,
                    maxHopsPerTurn = hops.toIntOrNull()?.coerceIn(1, 20) ?: 6,
                    maxTokensPerRun = tokens.toIntOrNull()?.coerceAtLeast(1) ?: 40_000,
                    perAgentTimeoutSec = timeout.toIntOrNull()?.coerceAtLeast(1) ?: 60,
                    showInternalDeliberationByDefault = showDeliberation,
                ))
                onDismiss()
            }
        }) { Text("حفظ") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إلغاء") } },
    )
}

private fun orchestrationModeLabel(mode: OrchestrationMode): String = when (mode) {
    OrchestrationMode.DEBATE_4PHASE -> "نقاش 4 مراحل"
    OrchestrationMode.GROUP_CHAT_MENTION -> "محادثة جماعية (@)"
    OrchestrationMode.ORCHESTRATOR_WORKER -> "قائد ومهام"
    OrchestrationMode.PIPELINE_SEQUENTIAL -> "تسلسل خطوات"
}

private fun parseEditorIds(json: String): List<String> = runCatching {
    val array = JSONArray(json)
    List(array.length()) { array.getString(it) }
}.getOrDefault(emptyList())
