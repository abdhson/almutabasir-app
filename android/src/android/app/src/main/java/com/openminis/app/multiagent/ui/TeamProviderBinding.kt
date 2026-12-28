package com.openminis.app.multiagent.ui

import com.openminis.app.data.db.BotEntity
import com.openminis.app.data.model.ModelEntry
import com.openminis.app.data.model.ProviderConfig
import com.openminis.app.data.model.ProviderInstance

internal enum class TeamProviderBindingFailure {
    MODEL_MISSING,
    PROVIDER_MISSING,
    PROVIDER_DISABLED,
    PROVIDER_MISMATCH,
}

internal data class ValidTeamProviderBinding(
    val modelEntry: ModelEntry,
    val providerInstance: ProviderInstance,
)

/** Validate against one immutable config snapshot, before constructing any provider. */
internal fun resolveTeamProviderBinding(
    bot: BotEntity,
    providerConfig: ProviderConfig,
): Result<ValidTeamProviderBinding> {
    val modelEntry = providerConfig.modelEntries.firstOrNull { it.id == bot.modelEntryId }
        ?: return Result.failure(TeamProviderBindingException(TeamProviderBindingFailure.MODEL_MISSING))
    val instance = providerConfig.instances.firstOrNull { it.id == modelEntry.providerInstanceId }
        ?: return Result.failure(TeamProviderBindingException(TeamProviderBindingFailure.PROVIDER_MISSING))
    if (!instance.isEnabled) return Result.failure(TeamProviderBindingException(TeamProviderBindingFailure.PROVIDER_DISABLED))
    if (bot.providerInstanceId.isBlank() || bot.providerInstanceId != modelEntry.providerInstanceId) {
        return Result.failure(TeamProviderBindingException(TeamProviderBindingFailure.PROVIDER_MISMATCH))
    }
    return Result.success(ValidTeamProviderBinding(modelEntry, instance))
}

internal class TeamProviderBindingException(val failure: TeamProviderBindingFailure) : IllegalStateException(
    when (failure) {
        TeamProviderBindingFailure.MODEL_MISSING -> "نموذج البوت غير موجود"
        TeamProviderBindingFailure.PROVIDER_MISSING -> "موصل المزوّد المحدد للنموذج غير موجود"
        TeamProviderBindingFailure.PROVIDER_DISABLED -> "موصل المزوّد المحدد للنموذج معطّل"
        TeamProviderBindingFailure.PROVIDER_MISMATCH -> "موصل المزوّد في إعداد البوت لا يطابق مزوّد النموذج"
    },
)
