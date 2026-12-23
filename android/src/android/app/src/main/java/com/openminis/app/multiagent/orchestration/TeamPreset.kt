package com.openminis.app.multiagent.orchestration

import com.openminis.app.data.repository.BotRepository
import com.openminis.app.multiagent.model.AgentTeamConfig
import com.openminis.app.multiagent.model.OrchestrationMode
import kotlinx.coroutines.flow.first

object TeamPreset {
    data class PresetResult(val config: AgentTeamConfig, val createdBotIds: List<String>)

    internal fun chooseActiveModelEntryId(lastUsedEntryId: String?, visibleEntryIds: List<String>): String? =
        lastUsedEntryId?.takeIf { it in visibleEntryIds }

    suspend fun createGrokTeam(botRepository: BotRepository, modelEntryId: String, providerInstanceId: String): PresetResult? {
        if (modelEntryId.isBlank() || providerInstanceId.isBlank()) return null
        val existing = botRepository.observeBots()
        // The caller supplies a snapshot list to avoid changing any existing bot. This helper
        // is intentionally pure with respect to existing ids and creates only missing handles.
        val current = existing.first()
        val byHandle = current.associateBy { it.name.substringAfter("@", "").lowercase() }
        val roles = listOf(
            "captain" to "القائد والمنسق: فكك المهمة، احسم التعارضات، واكتب النتيجة النهائية.",
            "researcher" to "الباحث: افحص الأدلة والسياق ولا تخمّن، وسجل الحقائق.",
            "coder" to "المهندس: تحقق من المنطق والكود والحالات الحدية واختبر الحل.",
            "critic" to "الناقد: ابحث عن الثغرات والتحيزات ومخالفة الطلب واعترض بوضوح.",
        )
        val ids = mutableListOf<String>()
        val created = mutableListOf<String>()
        for ((handle, prompt) in roles) {
            val bot = byHandle[handle] ?: botRepository.save(null, "@$handle", "smart_toy", "دور ضمن فريق Grok", prompt, modelEntryId, providerInstanceId)
            ids += bot.id
            if (bot !in current) created += bot.id
        }
        if (ids.size < 2) return null
        return PresetResult(AgentTeamConfig(name = "فريق Grok الرباعي", description = "فريق متعدد الوكلاء جاهز", orchestrationMode = OrchestrationMode.DEBATE_4PHASE, captainBotId = ids.first(), memberBotIds = ids), created)
    }
}
