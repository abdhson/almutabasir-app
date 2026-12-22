package com.openminis.app.multiagent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.openminis.app.multiagent.model.BlackboardCategory

@Composable
fun TeamBlackboardSheet(controller: TeamRoomController, onDismiss: () -> Unit) {
    val entries by controller.blackboard.collectAsStateCompat()
    val tasks by controller.subtasks.collectAsStateCompat()
    val pending by controller.pendingActions.collectAsStateCompat()
    var category by remember { mutableStateOf(BlackboardCategory.GOAL) }
    var key by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Blackboard") },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    listOf(BlackboardCategory.GOAL, BlackboardCategory.CONSTRAINT, BlackboardCategory.FACT, BlackboardCategory.DECISION).forEach { tab ->
                        TextButton(onClick = { category = tab }) { Text(tab.name.take(7)) }
                    }
                }
                entries.filter { it.category == category.name }.forEach { Text("${it.key}: ${it.valueJson}", color = MaterialTheme.colorScheme.onSurface) }
                Text("المهام: ${tasks.size} · الموافقات المنتظرة: ${pending.size}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                tasks.forEach { task ->
                    Text("${task.title} · ${task.status} · يعتمد على ${task.dependsOnTaskIdsJson}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                pending.forEach { action -> Text("موافقة: ${action.botId} · ${action.call.toolId}", color = MaterialTheme.colorScheme.tertiary) }
                OutlinedTextField(key, { key = it }, label = { Text("المفتاح") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value, { value = it }, label = { Text("القيمة / القيد") }, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(enabled = key.isNotBlank() && value.isNotBlank(), onClick = { controller.upsertBlackboard(category, key, value); onDismiss() }) { Text("حفظ") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("إغلاق") } },
    )
}

private @Composable fun <T> kotlinx.coroutines.flow.StateFlow<T>.collectAsStateCompat() = collectAsState(initial = value)
