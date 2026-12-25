package com.openminis.app.multiagent.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.room.withTransaction
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.repository.BotRepository
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.multiagent.db.AgentTeamEntity
import com.openminis.app.multiagent.model.AgentTeamConfig
import com.openminis.app.multiagent.model.OrchestrationMode
import com.openminis.app.multiagent.repository.AgentTeamRepository
import com.openminis.app.ui.components.PickerModalityFilter
import com.openminis.app.ui.components.UnifiedModelPickerSheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.json.JSONArray

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentTeamEditorSheet(
    repository: AgentTeamRepository,
    target: AgentTeamEntity?,
    botRepository: BotRepository?,
    providerRepository: ProviderRepository? = null,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val botsFlow = botRepository?.observeBots() ?: remember { flowOf(emptyList()) }
    val bots by botsFlow.collectAsState(initial = emptyList())
    val modelLabels = teamModelLabels(providerRepository)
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
    var modelChoices by remember(target?.id) { mutableStateOf(emptyMap<String, String>()) }
    var bulkPickerOpen by remember { mutableStateOf(false) }
    var pickerMemberId by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(bots.size, target?.id) {
        if (target == null && selected.isEmpty() && bots.isNotEmpty()) {
            selected = bots.take(2).map { it.id }
            captain = selected.firstOrNull().orEmpty()
        }
    }
    val canSave = !saving && name.isNotBlank() && selected.size in 2..6 && captain in selected && selected.all { id -> bots.any { it.id == id } }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        ModalBottomSheet(
            onDismissRequest = { if (!saving) onDismiss() },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { !saving || it != SheetValue.Hidden }),
            sheetMaxWidth = 840.dp,
        ) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(0.95f).imePadding().navigationBarsPadding().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (target == null) "إنشاء فريق" else "محرر الفريق", style = MaterialTheme.typography.titleLarge)
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(name, { name = it }, enabled = !saving, label = { Text("اسم الفريق") }, singleLine = true, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp))
                    Text("اختر 2 إلى 6 بوتات، ثم عيّن القائد", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(
                        enabled = !saving && selected.isNotEmpty() && providerRepository != null,
                        onClick = { bulkPickerOpen = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("اختيار مزوّد ونموذج لكل الأعضاء") }
                    Text("احتفظ بنموذج كل عضو، أو اختر نموذجاً للجميع ثم خصّص أي عضو. تُطبّق التغييرات عند الحفظ فقط، وتؤثر في البوتات نفسها داخل الفرق الأخرى.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    bots.forEach { bot ->
                        Column(Modifier.fillMaxWidth()) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = bot.id in selected,
                                    enabled = !saving && (bot.id in selected || selected.size < 6),
                                    onCheckedChange = { checked ->
                                        selected = if (checked) (selected + bot.id).distinct() else selected - bot.id
                                        if (captain !in selected) captain = selected.firstOrNull().orEmpty()
                                    },
                                )
                                if (bot.name.trim().startsWith("@")) LtrHandleText(bot.name.trim(), modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface, maxLines = 1, softWrap = false)
                                else Text(isolateTeamHandles(bot.name), modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
                                TextButton(enabled = !saving && bot.id in selected, onClick = { captain = bot.id }) {
                                    Text(if (captain == bot.id) "القائد" else "اجعل قائداً", maxLines = 1, softWrap = false)
                                }
                            }
                            if (bot.id in selected) {
                                Text(teamModelDisplayName(modelChoices[bot.id] ?: bot.modelEntryId, modelLabels), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                TextButton(enabled = !saving && providerRepository != null, onClick = { pickerMemberId = bot.id }) { Text("تغيير مزوّد ونموذج هذا العضو") }
                            }
                        }
                    }
                    if (selected.any { id -> bots.none { it.id == id } }) {
                        Text("أحد أعضاء الفريق لم يعد موجوداً. أزله ثم اختر عضواً آخر.", color = MaterialTheme.colorScheme.error)
                        TextButton(enabled = !saving, onClick = {
                            selected = selected.filter { id -> bots.any { it.id == id } }
                            if (captain !in selected) captain = selected.firstOrNull().orEmpty()
                        }) { Text("إزالة الأعضاء غير المتاحين") }
                    }
                    Text("طريقة العمل: ${teamModeLabel(mode)}", style = MaterialTheme.typography.titleMedium)
                    OrchestrationMode.values().forEach { value ->
                        TextButton(enabled = !saving, onClick = { mode = value.name }, modifier = Modifier.fillMaxWidth()) {
                            Text("${if (mode == value.name) "● " else "○ "}${teamModeLabel(value.name)}")
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(autoSend, { autoSend = it }, enabled = !saving); Text("إرسال تلقائي لرسائل الفريق", color = MaterialTheme.colorScheme.onSurface) }
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(approval, { approval = it }, enabled = !saving); Text("طلب موافقة للأدوات الخطرة", color = MaterialTheme.colorScheme.onSurface) }
                    TextButton(enabled = !saving, onClick = { advanced = !advanced }) { Text(if (advanced) "إخفاء الإعدادات المتقدمة" else "الإعدادات المتقدمة") }
                    if (advanced) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(rounds, { rounds = it.filter(Char::isDigit) }, enabled = !saving, label = { Text("الجولات") }, modifier = Modifier.weight(1f).heightIn(min = 64.dp))
                            OutlinedTextField(hops, { hops = it.filter(Char::isDigit) }, enabled = !saving, label = { Text("الخطوات") }, modifier = Modifier.weight(1f).heightIn(min = 64.dp))
                        }
                        OutlinedTextField(tokens, { tokens = it.filter(Char::isDigit) }, enabled = !saving, label = { Text("حد التوكنات") }, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp))
                        OutlinedTextField(timeout, { timeout = it.filter(Char::isDigit) }, enabled = !saving, label = { Text("المهلة بالثواني") }, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(showDeliberation, { showDeliberation = it }, enabled = !saving); Text("إظهار المداولة افتراضياً", color = MaterialTheme.colorScheme.onSurface) }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = canSave, onClick = {
                        saving = true
                        error = null
                        scope.launch {
                            try {
                                val database = AppDatabase.getInstance(context)
                                database.withTransaction {
                                    // Copy fresh rows to preserve prompts, tools, memory policy and archive state.
                                    // A bulk choice changes only the model/provider pair; no credentials are copied.
                                    modelChoices.filterKeys { it in selected }.forEach { (botId, entryId) ->
                                        val entry = providerRepository?.allVisibleEntries()?.firstOrNull { it.id == entryId }
                                            ?: error("النموذج المحدد لم يعد متاحاً")
                                        val fresh = botRepository?.getBot(botId) ?: error("أحد الأعضاء لم يعد موجوداً")
                                        if (fresh.modelEntryId != entry.id || fresh.providerInstanceId != entry.providerInstanceId) {
                                            database.botDao().insertBot(fresh.copy(modelEntryId = entry.id, providerInstanceId = entry.providerInstanceId, configVersion = fresh.configVersion + 1, updatedAt = System.currentTimeMillis()))
                                        }
                                    }
                                    repository.save(AgentTeamConfig(
                                        id = target?.id ?: java.util.UUID.randomUUID().toString(), name = name.trim(),
                                        description = target?.description.orEmpty(),
                                        captainBotId = captain, memberBotIds = selected,
                                        orchestrationMode = runCatching { OrchestrationMode.valueOf(mode) }.getOrDefault(OrchestrationMode.DEBATE_4PHASE),
                                        autoSendEnabled = autoSend, requireApprovalForDestructiveTools = approval,
                                        maxRounds = rounds.toIntOrNull()?.coerceIn(1, 10) ?: 3,
                                        maxHopsPerTurn = hops.toIntOrNull()?.coerceIn(1, 20) ?: 6,
                                        maxTokensPerRun = tokens.toIntOrNull()?.coerceAtLeast(1) ?: 40_000,
                                        maxCostUsdPerRun = target?.maxCostUsdPerRun,
                                        perAgentTimeoutSec = timeout.toIntOrNull()?.coerceAtLeast(1) ?: 60,
                                        showInternalDeliberationByDefault = showDeliberation,
                                        createdAt = target?.createdAt ?: System.currentTimeMillis(),
                                    ))
                                }
                                onDismiss()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                error = "تعذر الحفظ. تحقق من الأعضاء والنماذج المتاحة ثم حاول مجدداً."
                            } finally {
                                saving = false
                            }
                        }
                    }) { Text(if (saving) "جارٍ الحفظ…" else "حفظ", maxLines = 1, softWrap = false) }
                    TextButton(enabled = !saving, onClick = onDismiss) { Text("إلغاء", maxLines = 1, softWrap = false) }
                }
            }
        }
        if ((bulkPickerOpen || pickerMemberId != null) && providerRepository != null) {
            val memberId = pickerMemberId
            UnifiedModelPickerSheet(
                providerRepository = providerRepository,
                title = if (bulkPickerOpen) "مزوّد ونموذج لكل أعضاء الفريق" else "مزوّد ونموذج العضو",
                modalityFilter = PickerModalityFilter.ALL,
                boundGroup = null,
                boundGroupName = null,
                selectedId = if (memberId != null) modelChoices[memberId] ?: bots.firstOrNull { it.id == memberId }?.modelEntryId else selected.mapNotNull { id -> modelChoices[id] ?: bots.firstOrNull { it.id == id }?.modelEntryId }.distinct().singleOrNull(),
                onSelect = { entryId ->
                    if (entryId != null) {
                        modelChoices = applyTeamModelChoice(if (bulkPickerOpen) selected else listOfNotNull(memberId), modelChoices, entryId)
                    }
                    bulkPickerOpen = false
                    pickerMemberId = null
                },
                onDismiss = { bulkPickerOpen = false; pickerMemberId = null },
            )
        }
    }
}

private fun parseEditorIds(json: String): List<String> = runCatching {
    val array = JSONArray(json)
    List(array.length()) { array.getString(it) }.distinct()
}.getOrDefault(emptyList())
