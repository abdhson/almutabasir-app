package com.openminis.app.multiagent.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.openminis.app.multiagent.model.BlackboardCategory

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TeamBlackboardSheet(controller: TeamRoomController, onDismiss: () -> Unit) {
    val entries by controller.blackboard.collectAsStateCompat()
    val tasks by controller.subtasks.collectAsStateCompat()
    val pending by controller.pendingActions.collectAsStateCompat()
    var category by remember { mutableStateOf(BlackboardCategory.GOAL) }
    var key by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = onDismiss, modifier = Modifier.statusBarsPadding().imePadding().navigationBarsPadding()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("لوحة الفريق", style = MaterialTheme.typography.titleLarge)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(BlackboardCategory.GOAL, BlackboardCategory.CONSTRAINT, BlackboardCategory.FACT, BlackboardCategory.DECISION).forEach { tab ->
                    TextButton(onClick = { category = tab }) { Text(if (tab == category) "• ${tab.name}" else tab.name) }
                }
            }
            Column(Modifier.fillMaxWidth().heightIn(max = 260.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                entries.filter { it.category == category.name }.forEach { Text("${it.key}: ${it.valueJson}") }
            }
            Text("المهام (${tasks.size})", style = MaterialTheme.typography.titleMedium)
            Column(Modifier.fillMaxWidth().heightIn(max = 150.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                tasks.forEach { task -> Text("${task.title} · ${task.status} · يعتمد على ${task.dependsOnTaskIdsJson}", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Text("الموافقات المنتظرة: ${pending.size}", color = MaterialTheme.colorScheme.onSurfaceVariant)
            pending.forEach { action -> Text("موافقة: ${action.botId} · ${action.call.toolId}", color = MaterialTheme.colorScheme.tertiary) }
            OutlinedTextField(key, { key = it }, label = { Text("المفتاح") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value, { value = it }, label = { Text("القيمة / القيد") }, modifier = Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = key.isNotBlank() && value.isNotBlank(), onClick = { controller.upsertBlackboard(category, key, value); onDismiss() }) { Text("حفظ") }
                TextButton(onClick = onDismiss) { Text("إغلاق") }
            }
        }
    }
}

private @Composable fun <T> kotlinx.coroutines.flow.StateFlow<T>.collectAsStateCompat() = collectAsState(initial = value)
