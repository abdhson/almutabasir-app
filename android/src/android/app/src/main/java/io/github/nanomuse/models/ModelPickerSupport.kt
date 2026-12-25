package io.github.nanomuse.models

import android.content.Context

/** Quick filter chips in the model picker screen. */
enum class ModelPickerFilter {
    ALL,
    FAVORITES,
    VISION,
    AUDIO,
    FREE,
}

/** Persistent store for starred / pinned models shown at the top of the model picker. */
object ModelFavorites {
    private const val PREFS = "almutabasir_model_favorites"
    private const val KEY_IDS = "pinned_models"

    fun key(instanceId: String, modelId: String): String = "$instanceId::$modelId"

    fun load(context: Context): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_IDS, emptySet())
            .orEmpty()
            .toSet()

    fun toggle(context: Context, instanceId: String, modelId: String): Set<String> {
        val current = load(context).toMutableSet()
        val id = key(instanceId, modelId)
        if (!current.add(id)) current.remove(id)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_IDS, current)
            .apply()
        return current
    }
}

/** Pure filtering, search, capability detection, and grouping helpers for [io.github.nanomuse.ui.models.SlotPickerScreen]. */
object ModelPickerSupport {
    private val FREE_ID_REGEX = Regex("""(:free|\(free\)|[-_/]free\b|\bfree$)""", RegexOption.IGNORE_CASE)
    private val AUDIO_NAME_REGEX = Regex(
        """\b(audio|whisper|tts|stt|speech|voice|transcribe|realtime|omni|live)\b""",
        RegexOption.IGNORE_CASE,
    )

    fun isFree(modelId: String, displayName: String? = null): Boolean =
        FREE_ID_REGEX.containsMatchIn(modelId) ||
            (displayName != null && FREE_ID_REGEX.containsMatchIn(displayName))

    fun looksLikeAudio(modelId: String, displayName: String? = null): Boolean =
        AUDIO_NAME_REGEX.containsMatchIn(modelId) ||
            (displayName != null && AUDIO_NAME_REGEX.containsMatchIn(displayName))

    /** Instant case-insensitive multi-token search across both model id and display name. */
    fun matchesSearch(query: String, modelId: String, displayName: String?): Boolean {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return true
        val haystack = buildString {
            append(modelId)
            if (!displayName.isNullOrBlank()) {
                append(' ')
                append(displayName)
            }
        }
        return trimmed.split(Regex("\\s+")).all { token ->
            token.isEmpty() || haystack.contains(token, ignoreCase = true)
        }
    }

    fun matchesFilter(
        filter: ModelPickerFilter,
        isFavorite: Boolean,
        supportsVision: Boolean,
        supportsAudio: Boolean,
        isFree: Boolean,
    ): Boolean = when (filter) {
        ModelPickerFilter.ALL -> true
        ModelPickerFilter.FAVORITES -> isFavorite
        ModelPickerFilter.VISION -> supportsVision
        ModelPickerFilter.AUDIO -> supportsAudio
        ModelPickerFilter.FREE -> isFree
    }

    /** Provider groups start collapsed by default except the group holding the active model. */
    fun defaultExpandedProviders(activeProviderId: String?): Set<String> =
        if (activeProviderId.isNullOrBlank()) emptySet() else setOf(activeProviderId)
}
