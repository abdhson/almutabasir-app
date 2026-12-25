package com.openminis.app.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material3.ExperimentalMaterial3Api
import com.openminis.app.data.repository.BotRepository
import com.openminis.app.multiagent.db.AgentTeamEntity
import com.openminis.app.multiagent.ui.LtrHandleText

/** One in-chat entry point for direct bots and team mentions. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UnifiedChatModeSheet(
    botRepository: BotRepository,
    teams: List<AgentTeamEntity>,
    onDismiss: () -> Unit,
    onSelectTarget: (String) -> Unit,
    onManageBots: () -> Unit,
    onManageTeams: () -> Unit,
) {
    val bots by botRepository.observeBots().collectAsState(initial = emptyList())
    ModalBottomSheet(onDismissRequest = onDismiss) {
        // A single bounded lazy list keeps both sections reachable on short screens.
        // Two sibling LazyColumns inside an unbounded Column let the first section
        // consume the viewport and push the bot section (including @writer) away.
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(0.88f).padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                item(key = "header") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("المحادثة الموحدة", style = MaterialTheme.typography.titleLarge)
                        Text("اختار البوت أو الفريق الذي سيستقبل الرسالة الحالية.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        androidx.compose.foundation.layout.Row(
                            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(onClick = { onSelectTarget("@all ") }, modifier = Modifier.weight(1f)) { Text("@all") }
                            Button(onClick = onManageTeams, modifier = Modifier.weight(1f)) { Text("إدارة الفرق") }
                        }
                        HorizontalDivider()
                        Text("الفرق", style = MaterialTheme.typography.titleMedium)
                    }
                }
                items(teams, key = { "team-${it.id}" }) { team ->
                    OutlinedButton(
                        onClick = { onSelectTarget("@${team.name.removePrefix("@")} ") },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(team.name.ifBlank { "فريق بدون اسم" }, maxLines = 1) }
                }
                item(key = "bots-divider") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        HorizontalDivider()
                        Text("البوتات", style = MaterialTheme.typography.titleMedium)
                    }
                }
                items(bots, key = { "bot-${it.id}" }) { bot ->
                    OutlinedButton(
                        onClick = { onSelectTarget("@${bot.name.removePrefix("@")} ") },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        val label = bot.name.trim().ifBlank { "بوت بدون اسم" }
                        if (label.startsWith("@")) LtrHandleText(label, maxLines = 1, softWrap = false)
                        else Text(label, maxLines = 1)
                    }
                }
                item(key = "manage-bots") {
                    Button(onClick = onManageBots, modifier = Modifier.fillMaxWidth()) { Text("إنشاء أو تعديل بوت") }
                }
            }
        }
    }
}
