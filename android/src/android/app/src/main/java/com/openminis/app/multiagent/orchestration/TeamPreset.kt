package com.openminis.app.multiagent.orchestration

import com.openminis.app.data.repository.BotRepository
import com.openminis.app.multiagent.model.AgentTeamConfig
import com.openminis.app.multiagent.model.OrchestrationMode
import kotlinx.coroutines.flow.first

object TeamPreset {
    data class PresetResult(val config: AgentTeamConfig, val createdBotIds: List<String>)

    internal fun chooseActiveModelEntryId(lastUsedEntryId: String?, visibleEntryIds: List<String>): String? =
        lastUsedEntryId?.takeIf { it in visibleEntryIds }

    internal val roleDescriptions = listOf(
        "القائد والمنسق: أخطط للعمل وأوزع المهام وأحسم التعارضات وأصدر القرار النهائي الموجز.",
        "الباحث والمدقق: أبحث وأجمع المعلومات وأتحقق من الأدلة وأقدم خلاصة قابلة للتحقق.",
        "المهندس المنفذ: أصمم الحلول البرمجية وأراجع الكود والحالات الحدية وأقترح تنفيذاً قابلاً للاختبار.",
        "الناقد وضابط الجودة: أكتشف الثغرات وأقيّم المخاطر وأراجع الاتساق وأوضح التصحيح المطلوب.",
    )

    suspend fun createGrokTeam(botRepository: BotRepository, modelEntryId: String, providerInstanceId: String): PresetResult? {
        if (modelEntryId.isBlank() || providerInstanceId.isBlank()) return null
        val existing = botRepository.observeBots()
        // The caller supplies a snapshot list to avoid changing any existing bot. This helper
        // is intentionally pure with respect to existing ids and creates only missing handles.
        val current = existing.first()
        val byHandle = current.associateBy { it.name.substringAfter("@", "").lowercase() }
        val roles = listOf("captain", "researcher", "coder", "critic").zip(roleDescriptions)
        val ids = mutableListOf<String>()
        val created = mutableListOf<String>()
        for ((handle, prompt) in roles) {
            val bot = botRepository.save(byHandle[handle]?.id, "@$handle", "smart_toy", prompt, prompt, modelEntryId, providerInstanceId)
            ids += bot.id
            if (bot !in current) created += bot.id
        }
        if (ids.size < 2) return null
        return PresetResult(AgentTeamConfig(name = "فريق Grok الرباعي", description = "فريق متعدد الوكلاء جاهز", orchestrationMode = OrchestrationMode.DEBATE_4PHASE, captainBotId = ids.first(), memberBotIds = ids), created)
    }
}
