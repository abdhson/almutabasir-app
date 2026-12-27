package com.openminis.app.tools

/** Result of validating an optional outer `<value#HEX>` tool-argument wrapper. */
internal sealed interface ToolValueTagResult {
    data class Ready(val value: String, val wasUnwrapped: Boolean) : ToolValueTagResult
    data class Rejected(val reasonCode: String) : ToolValueTagResult
}

/**
 * Accept one matching outer pair or one opening prefix at the beginning. Any
 * other value tag is rejected; untagged input passes through unchanged.
 */
internal fun unwrapToolValueTag(raw: String): ToolValueTagResult {
    val balanced = BALANCED_VALUE_WRAPPER.matchEntire(raw)
    if (balanced != null) {
        val value = balanced.groupValues[2]
        val reason = findNestedTag(value, balanced.groupValues[1])
        if (reason != null) return ToolValueTagResult.Rejected(reason)
        if (value.isBlank()) return ToolValueTagResult.Rejected("empty_value")
        return ToolValueTagResult.Ready(value, wasUnwrapped = true)
    }

    val openingPrefix = OPENING_VALUE_PREFIX.find(raw)
    if (openingPrefix != null) {
        val value = raw.substring(openingPrefix.range.last + 1)
        val reason = findNestedTag(value, openingPrefix.groupValues[1])
        if (reason != null) return ToolValueTagResult.Rejected(reason)
        if (value.isBlank()) return ToolValueTagResult.Rejected("empty_value")
        return ToolValueTagResult.Ready(value, wasUnwrapped = true)
    }

    val marker = VALUE_MARKER_PREFIX.find(raw) ?: return ToolValueTagResult.Ready(raw, wasUnwrapped = false)
    val tag = VALUE_TAG.matchAt(raw, marker.range.first)
        ?: return ToolValueTagResult.Rejected("malformed_tag")
    return if (tag.groupValues[1] == "</") {
        ToolValueTagResult.Rejected("stray_closing_tag")
    } else {
        ToolValueTagResult.Rejected("inner_tag")
    }
}

/**
 * Unwrap a clearly outer transport envelope from free-text tool fields.
 * Unlike path fields, literal or malformed value# markers inside ordinary text
 * are data and must not be rejected or rewritten.
 */
internal fun unwrapToolTextValueTag(raw: String): String {
    val balanced = BALANCED_VALUE_WRAPPER.matchEntire(raw)
    if (balanced != null) return balanced.groupValues[2]
    val openingPrefix = OPENING_TEXT_VALUE_PREFIX.find(raw) ?: return raw
    return raw.substring(openingPrefix.range.last + 1)
}

private fun findNestedTag(value: String, outerHash: String): String? {
    val marker = VALUE_MARKER_PREFIX.find(value) ?: return null
    val tag = VALUE_TAG.matchAt(value, marker.range.first) ?: return "malformed_tag"
    val isClosing = tag.groupValues[1] == "</"
    if (!isClosing) return "nested_tag"
    if (tag.groupValues[2] != outerHash) return "hash_mismatch"
    return "inner_tag"
}

private val BALANCED_VALUE_WRAPPER = Regex(
    """^\s*<value#([0-9a-fA-F]+)>\r?\n?([\s\S]*?)\r?\n?</value#\1>\s*$""",
)
private val OPENING_VALUE_PREFIX = Regex("""^\s*<value#([0-9a-fA-F]+)>\r?\n?""")
private val OPENING_TEXT_VALUE_PREFIX = Regex("""^\s*<value#([0-9a-fA-F]+)>\r?\n""")
private val VALUE_MARKER_PREFIX = Regex("""</?value#""")
private val VALUE_TAG = Regex("""(</?)value#([0-9a-fA-F]+)>""")
