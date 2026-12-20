package io.github.nanomuse.hands

import java.util.Locale

/** Click the closest clickable node, where index 0 is the labeled child and later entries are parents. */
internal fun firstClickableAncestorIndex(clickableFromNodeUp: List<Boolean>): Int? =
    clickableFromNodeUp.indexOfFirst { it }.takeIf { it >= 0 }

/** Match visible accessibility labels in Arabic or English, including YouTube's search icon. */
internal fun accessibilityLabelMatchesTarget(target: String, label: String): Boolean {
    fun normalize(value: String): String = value.trim().lowercase(Locale.ROOT)
        .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
        .replace(Regex("[\\p{P}\\s]+"), " ").trim()

    val query = normalize(target)
    val text = normalize(label)
    if (query.isBlank() || text.isBlank()) return false
    val aliases = if (query in setOf("بحث", "search", "find")) setOf("بحث", "search", "find") else setOf(query)
    return aliases.any { alias ->
        text == alias || text.contains(alias) || alias.contains(text) && text.length > 1
    }
}
