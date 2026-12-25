package com.openminis.app.multiagent.ui

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.LayoutDirection

/** Pure presentation rules: persisted session status, not job lifetime, controls the room. */
internal data class TeamRoomActions(
    val canSend: Boolean = false,
    val canPause: Boolean = false,
    val canResume: Boolean = false,
    val canCancel: Boolean = false,
    val canRetry: Boolean = false,
    val canClear: Boolean = false,
    val canApprove: Boolean = false,
)

internal fun teamRoomActions(status: String?): TeamRoomActions = when (status) {
    "IDLE", "COMPLETED" -> TeamRoomActions(canSend = true, canClear = true)
    "RUNNING" -> TeamRoomActions(canPause = true, canCancel = true)
    "CANCELLING" -> TeamRoomActions()
    "PAUSED" -> TeamRoomActions(canResume = true, canCancel = true)
    "AWAITING_APPROVAL" -> TeamRoomActions(canCancel = true, canApprove = true)
    "FAILED", "CANCELLED", "INTERRUPTED" -> TeamRoomActions(canSend = true, canRetry = true, canClear = true)
    else -> TeamRoomActions()
}

/** Whether the list was near its end before a newly appended item increased its count. */
internal fun wasNearBottomBeforeAppend(
    firstVisibleItemIndex: Int,
    previousItemCount: Int,
    threshold: Int = 2,
): Boolean {
    if (previousItemCount <= 0) return false
    val safeThreshold = threshold.coerceAtLeast(0)
    return firstVisibleItemIndex >= (previousItemCount - safeThreshold).coerceAtLeast(0)
}

internal fun teamModeLabel(mode: String): String = when (mode) {
    "DEBATE_4PHASE" -> "نقاش 4 مراحل"
    "GROUP_CHAT_MENTION" -> "محادثة جماعية بالإشارات"
    "ORCHESTRATOR_WORKER" -> "قائد ومهام"
    "PIPELINE_SEQUENTIAL" -> "تسلسل خطوات"
    else -> "وضع الفريق"
}

internal fun teamSessionStatusLabel(status: String?): String = when (status) {
    "IDLE" -> "جاهز"
    "RUNNING" -> "قيد التشغيل"
    "CANCELLING" -> "جارٍ إيقاف التشغيل"
    "AWAITING_APPROVAL" -> "بانتظار موافقتك"
    "PAUSED" -> "متوقف مؤقتاً"
    "COMPLETED" -> "مكتمل"
    "FAILED" -> "تعذر التشغيل"
    "CANCELLED" -> "تم الإيقاف"
    "INTERRUPTED" -> "انقطع التشغيل — يمكن إعادة المحاولة"
    null -> "جارٍ تحميل الجلسة"
    else -> "حالة غير معروفة"
}

internal fun teamMessageKindLabel(kind: String): String = when (kind) {
    "USER_PROMPT" -> "رسالتك"
    "PLAN" -> "خطة"
    "DRAFT" -> "مسودة"
    "RESEARCH" -> "بحث"
    "CLAIM" -> "طرح"
    "CRITIQUE" -> "مراجعة نقدية"
    "HANDOFF" -> "رسالة وكيل"
    "TOOL_REQUEST" -> "طلب أداة"
    "TOOL_RESULT" -> "نتيجة أداة"
    "SYNTHESIS" -> "خلاصة"
    "FINAL" -> "النتيجة النهائية"
    "ERROR" -> "خطأ"
    "STATUS" -> "تحديث الحالة"
    "DONE" -> "اكتمل"
    else -> "رسالة"
}

internal fun teamMessageStatusLabel(status: String): String = when (status) {
    "PENDING" -> "قيد الانتظار"
    "STREAMING" -> "جارٍ الكتابة"
    "SENT" -> "مرسلة"
    "APPROVED" -> "تمت الموافقة"
    "REJECTED" -> "مرفوضة"
    "FAILED" -> "تعذر الإرسال"
    else -> "حالة غير معروفة"
}

/** Translate the old preset description for display without rewriting saved bot definitions. */
internal fun teamRoleDescriptionForDisplay(description: String): String =
    if (description == "Grok team role") "دور ضمن فريق Grok" else description

internal fun teamStageLabel(stage: String): String = when (stage.lowercase()) {
    "agent_response" -> "استجابة الوكيل"
    "agent_error" -> "خطأ الوكيل"
    "run_complete", "completed" -> "اكتمل التشغيل"
    "draft", "proposal", "propose" -> "إعداد المسودة"
    "critique", "review" -> "المراجعة النقدية"
    "revision", "revise" -> "تنقيح المسودة"
    "synthesis", "final" -> "صياغة النتيجة النهائية"
    "running", "agent_started", "agent_start" -> "الوكيل يعمل"
    "paused" -> "إيقاف مؤقت"
    "awaiting_approval" -> "بانتظار الموافقة"
    "failed", "error", "run_error" -> "تعذر التشغيل"
    "cancelled", "run_cancelled" -> "إلغاء التشغيل"
    "cancelling" -> "جارٍ إيقاف التشغيل"
    "tool_request" -> "طلب أداة"
    "tool_result" -> "نتيجة أداة"
    else -> "تحديث التشغيل"
}

private val uuidPattern = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
private val handlePattern = Regex("(?<![\\w@])@[A-Za-z0-9_\\-]{1,40}")
private val codeTokenPattern = Regex("(?<![\\p{L}\\p{N}_])(:[A-Z][A-Z0-9_]{2,})(?![\\p{L}\\p{N}_])")

/** Keep a persisted title readable; internal/session identifiers never own the header. */
internal fun teamSessionHeaderTitle(title: String?, fallback: String): String {
    val candidate = title?.trim().orEmpty().ifBlank { fallback.trim() }
    if (candidate.isBlank()) return "جلسة فريق"
    return if (candidate.startsWith("new_", ignoreCase = true) || uuidPattern.matches(candidate)) {
        candidate.take(8)
    } else {
        candidate
    }
}

/** Isolate complete handles in Arabic paragraphs so @critic never renders as critic@. */
internal fun isolateTeamHandles(text: String): String = handlePattern.replace(
    text.replace("\u2066", "").replace("\u2067", "").replace("\u2068", "").replace("\u2069", ""),
) { "\u2066${it.value}\u2069" }

/** Isolate machine-like tokens after Arabic labels without changing their visible characters. */
internal fun isolateTeamMessageText(text: String): String = codeTokenPattern.replace(isolateTeamHandles(text)) {
    "\u2066${it.value}\u2069"
}

@Composable
internal fun LtrHandleText(
    handle: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    style: TextStyle = LocalTextStyle.current,
    maxLines: Int = Int.MAX_VALUE,
    softWrap: Boolean = true,
) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Text(handle, modifier = modifier, color = color, style = style, maxLines = maxLines, softWrap = softWrap)
    }
}

internal data class TeamHandleInputDisplay(
    val text: String,
    val originalOffsets: List<Int>,
    val transformedOffsets: List<Int>,
)

/** Visual-only isolation; cursor offsets stay valid and the controller receives the raw input. */
internal fun teamHandleInputDisplay(raw: String): TeamHandleInputDisplay {
    val handles = handlePattern.findAll(raw).toList()
    val starts = handles.map { it.range.first }.toSet()
    val ends = handles.map { it.range.last + 1 }.toSet()
    val originalOffsets = MutableList(raw.length + 1) { 0 }
    val transformedOffsets = mutableListOf(0)
    val display = buildString {
        raw.forEachIndexed { index, char ->
            if (index in starts) { append('\u2066'); transformedOffsets += index }
            originalOffsets[index] = length
            append(char)
            transformedOffsets += index + 1
            if (index + 1 in ends) { append('\u2069'); transformedOffsets += index + 1 }
        }
        originalOffsets[raw.length] = length
    }
    return TeamHandleInputDisplay(display, originalOffsets, transformedOffsets)
}

internal fun teamBotDisplayName(botId: String?, names: Map<String, String>, fallback: String = "وكيل الفريق"): String =
    botId?.let(names::get)?.trim()?.takeIf { it.isNotEmpty() && !uuidPattern.containsMatchIn(it) }
        ?.let(::isolateTeamHandles) ?: fallback

/** Keys may be model-entry UUIDs or API model ids; values are user-facing provider/model labels. */
internal fun teamModelDisplayName(modelUsed: String?, labels: Map<String, String>): String {
    val raw = modelUsed?.trim().orEmpty()
    labels[raw]?.takeIf { it.isNotBlank() && !uuidPattern.containsMatchIn(it) }?.let { return it }
    if (raw.isBlank()) return "نموذج غير محدد"
    // Historical metadata must never leak provider/entry UUIDs or raw JSON into a header.
    if (raw.startsWith("{") || raw.startsWith("[")) return "نموذج غير معروف"
    return raw.replace(uuidPattern, "").trim(' ', '·', '|', ':', '/', '-', ';')
        .takeIf { it.isNotBlank() } ?: "نموذج غير معروف"
}

internal fun teamTokenSummary(inputTokens: Int?, outputTokens: Int?, maxTokens: Int): String {
    val input = (inputTokens ?: 0).coerceAtLeast(0).toLong()
    val output = (outputTokens ?: 0).coerceAtLeast(0).toLong()
    return "التوكنات: إدخال $input · إخراج $output · الإجمالي ${input + output} · الحد الأقصى ${maxTokens.coerceAtLeast(0)}"
}

internal fun teamTotalSteps(mode: String, memberCount: Int, rounds: Int, maxHops: Int): Int = when (mode) {
    "DEBATE_4PHASE" -> ((memberCount - 1).coerceAtLeast(1) * rounds.coerceAtLeast(1) + 1).coerceAtLeast(1)
    "PIPELINE_SEQUENTIAL" -> memberCount.coerceAtLeast(1)
    "ORCHESTRATOR_WORKER" -> ((memberCount - 1).coerceAtLeast(1) + 1).coerceAtLeast(1)
    else -> maxHops.coerceAtLeast(1)
}

/** Bulk selection is explicit; later per-member choices remain independent. */
internal fun applyTeamModelChoice(memberIds: List<String>, choices: Map<String, String>, entryId: String): Map<String, String> =
    if (entryId.isBlank()) choices else choices + memberIds.distinct().associateWith { entryId }

/** Suggestions are real handles from bot names, never internal member UUIDs. */
internal fun teamMentionHandles(memberIds: List<String>, names: Map<String, String>): List<String> =
    memberIds.mapNotNull { names[it]?.trim()?.removePrefix("@") }
        .filter { it.matches(Regex("[A-Za-z0-9_\\-]{1,40}")) && !uuidPattern.containsMatchIn(it) }
        .distinct()

/** Suggest only a handle boundary, and keep the filter independently testable. */
internal fun teamMentionSuggestions(input: String, handles: List<String>): List<String> {
    val start = input.lastIndexOf('@')
    if (start < 0 || (start > 0 && !input[start - 1].isWhitespace())) return emptyList()
    val query = input.substring(start + 1)
    if (query.any(Char::isWhitespace)) return emptyList()
    return (listOf("all") + handles.map { it.removePrefix("@") })
        .filter { it.startsWith(query, ignoreCase = true) && it.matches(Regex("[A-Za-z0-9_\\-]{1,40}")) }
        .map { "@$it" }
        .distinct()
}

/** Keeps the room useful when a provider ends on DRAFT or a failed run has no FINAL. */
internal fun teamVisibleMessages(messages: List<com.openminis.app.multiagent.db.TeamMessageEntity>, terminal: Boolean): List<com.openminis.app.multiagent.db.TeamMessageEntity> {
    val users = messages.filter { it.senderType == "USER" }
    val finals = messages.filter { it.messageKind == "FINAL" && it.content.isNotBlank() }
    if (finals.isNotEmpty()) return dedupeVisibleTeamMessages((users + finals).distinctBy { it.id }).sortedBy { it.createdAt }
    if (!terminal) return dedupeVisibleTeamMessages(messages.filter { !it.isInternalDeliberation })
    val fallback = messages.asReversed().firstOrNull { it.senderType == "AGENT" && it.content.isNotBlank() }
    return dedupeVisibleTeamMessages((users + listOfNotNull(fallback)).distinctBy { it.id }).sortedBy { it.createdAt }
}

private fun dedupeVisibleTeamMessages(messages: List<com.openminis.app.multiagent.db.TeamMessageEntity>): List<com.openminis.app.multiagent.db.TeamMessageEntity> {
    val seen = mutableListOf<String>()
    return messages.filter { message ->
        if (message.senderType == "USER" || message.content.isBlank()) return@filter true
        val normalized = com.openminis.app.multiagent.orchestration.normalizeTeamMessage(message.content)
        val duplicate = seen.any { it == normalized || visibleMessageSimilarity(it, normalized) >= 0.85 }
        if (!duplicate) seen += normalized
        !duplicate
    }
}

private fun visibleMessageSimilarity(left: String, right: String): Double {
    if (left.isEmpty() || right.isEmpty()) return 0.0
    val a = left.windowed(2, 1, partialWindows = true).toSet()
    val b = right.windowed(2, 1, partialWindows = true).toSet()
    return if (a.isEmpty() && b.isEmpty()) 1.0 else a.intersect(b).size.toDouble() / a.union(b).size.coerceAtLeast(1)
}
