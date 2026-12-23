package com.openminis.app.multiagent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import com.openminis.app.data.repository.BotRepository
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.multiagent.db.AgentTeamEntity
import com.openminis.app.multiagent.model.AgentTeamConfig
import com.openminis.app.multiagent.model.OrchestrationMode
import com.openminis.app.multiagent.orchestration.TeamPreset
import com.openminis.app.multiagent.orchestration.TeamOrchestrator
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.multiagent.repository.AgentTeamRepository
import kotlinx.coroutines.launch
import org.json.JSONArray

@Composable
fun AgentTeamListScreen(
    repository: AgentTeamRepository,
    onBack: () -> Unit,
    onOpenSession: (String) -> Unit,
    botRepository: BotRepository? = null,
    providerRepository: ProviderRepository? = null,
) {
    val teams by repository.observeTeams().collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var editorTarget by remember { mutableStateOf<AgentTeamEntity?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<AgentTeamEntity?>(null) }
    var roomTarget by remember { mutableStateOf<AgentTeamEntity?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var creatingPreset by remember { mutableStateOf(false) }
    val bots by if (botRepository != null) {
        botRepository.observeBots().collectAsState(initial = emptyList())
    } else {
        remember { mutableStateOf(emptyList()) }
    }
    val botNames = bots.associate { it.id to it.name }

    roomTarget?.let { team ->
        TeamRoom(repository, team, botRepository, providerRepository, botNames, onClose = { roomTarget = null }, onOpenSession = onOpenSession)
        return
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().padding(16.dp).imePadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onBack) { Text("رجوع") }
            Text("فرق الوكلاء", color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
                Button(onClick = { creating = true }) { Text("إنشاء فريق") }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = botRepository != null && providerRepository != null && !creatingPreset,
                    onClick = {
                        creatingPreset = true
                        val activeId = providerRepository?.let { repo ->
                            TeamPreset.chooseActiveModelEntryId(
                                repo.lastUsedEntryId,
                                repo.allVisibleEntries().map { it.id },
                            )
                        }
                        val entry = providerRepository?.allVisibleEntries()?.firstOrNull { it.id == activeId }
                        if (botRepository != null && entry != null) scope.launch {
                            try {
                                val preset = TeamPreset.createGrokTeam(botRepository, entry.id, entry.providerInstanceId)
                                if (preset == null) {
                                    notice = "اختر نموذجاً وموصلاً صالحين أولاً"
                                } else {
                                    repository.save(preset.config)
                                    notice = "تم إنشاء فريق Grok من أربعة بوتات باستخدام ${entry.model.displayName}"
                                }
                            } finally {
                                creatingPreset = false
                            }
                        }
                        else {
                            notice = "اختر النموذج النشط في المحادثة أولاً"
                            creatingPreset = false
                        }
                    },
                ) { Text("إنشاء فريق Grok الجاهز") }
                Text("${teams.size} فريق", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp))
            }
            notice?.let { Text(it, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 8.dp)) }
            if (teams.isEmpty()) Text("أنشئ فريقاً من 2 إلى 6 بوتات محفوظة.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
                items(teams, key = { it.id }) { team ->
                    TeamCard(team, repository, botNames[team.captainBotId] ?: team.captainBotId, onRun = { roomTarget = team }, onEdit = { editorTarget = team }, onDelete = { deleteTarget = team })
                }
            }
        }
    }

    if (creating || editorTarget != null) {
        AgentTeamEditorSheet(repository, editorTarget, botRepository, onDismiss = { creating = false; editorTarget = null })
    }
    deleteTarget?.let { team ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("حذف الفريق؟") },
            text = { Text("سيُحذف تعريف الفريق وجلساته وسجلّه، ولن تُمسح البوتات المشاركة.") },
            confirmButton = { TextButton(onClick = { scope.launch { repository.deleteTeam(team.id); deleteTarget = null } }) { Text("حذف") } },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("إلغاء") } },
        )
    }
}

@Composable
private fun TeamCard(team: AgentTeamEntity, repository: AgentTeamRepository, captainName: String, onRun: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(team.name, color = MaterialTheme.colorScheme.onSurface)
            Text("${team.orchestrationMode} · ${team.maxRounds} جولات · قائد: $captainName", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("البوتات: ${runCatching { JSONArray(team.memberBotIdsJson).length() }.getOrDefault(0)} · موافقة الأدوات: ${if (team.requireApprovalForDestructiveTools) "مفعّلة" else "متوقفة"}", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onRun) { Text("تشغيل") }
                TextButton(onClick = onEdit) { Text("تعديل") }
                TextButton(onClick = onDelete) { Text("حذف") }
            }
        }
    }
}

@Composable
private fun TeamRoom(repository: AgentTeamRepository, team: AgentTeamEntity, botRepository: BotRepository?, providerRepository: ProviderRepository?, botNames: Map<String, String>, onClose: () -> Unit, onOpenSession: (String) -> Unit) {
    val context = LocalContext.current
    var sessionId by remember(team.id) { mutableStateOf<String?>(null) }
    var showBlackboard by remember { mutableStateOf(false) }
    LaunchedEffect(team.id) { sessionId = repository.createSession(team, "جلسة ${team.name}").id }
    val controller = sessionId?.let { id -> remember(id) { TeamRoomController(context, AppDatabase.getInstance(context), TeamOrchestrator(AppDatabase.getInstance(context)), id) } }
    controller?.let { activeController ->
        DisposableEffect(activeController) {
            onDispose { activeController.close() }
        }
    }
    if (controller == null) Text("جارٍ فتح غرفة الفريق…", color = MaterialTheme.colorScheme.onBackground)
    else {
        val teamConfig = repository.config(team)
        if (teamConfig == null) {
            Text("تعذر فتح الفريق: بيانات الأعضاء تالفة.", color = MaterialTheme.colorScheme.error)
        } else AgentTeamRoomScreen(
            controller = controller,
            teamName = team.name,
            mode = team.orchestrationMode,
            teamConfig = teamConfig,
            botRepository = botRepository,
            providerRepository = providerRepository,
            handles = parseIds(team.memberBotIdsJson),
            botNames = botNames,
            onBack = onClose,
            onOpenBlackboard = { showBlackboard = true },
        )
        if (showBlackboard) TeamBlackboardSheet(controller, onDismiss = { showBlackboard = false })
    }
}

private fun parseIds(json: String): List<String> = runCatching {
    val array = JSONArray(json)
    List(array.length()) { array.getString(it) }
}.getOrDefault(emptyList())
