package com.openminis.app.ui.bots

data class BotDraft(
    val name: String,
    val iconKey: String,
    val description: String,
    val systemPrompt: String,
    val modelEntryId: String?,
    val providerInstanceId: String?,
    val mcpIds: Set<String>,
)

fun BotDraft.canStartLab(): Boolean =
    name.isNotBlank() &&
        systemPrompt.isNotBlank() &&
        !modelEntryId.isNullOrBlank() &&
        !providerInstanceId.isNullOrBlank()
