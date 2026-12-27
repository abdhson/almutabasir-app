package com.openminis.app.ui.chat

/** Result of validating a shell command's optional outer value wrapper. */
internal sealed interface ShellCommandPreparation {
    data class Ready(
        val command: String,
        val wasUnwrapped: Boolean,
    ) : ShellCommandPreparation

    data class Rejected(val reasonCode: String) : ShellCommandPreparation
}

/** Result of passing a prepared command through RiskGate. */
internal sealed interface ShellCommandGateCheck<out T> {
    data class Allowed<T>(
        val command: String,
        val gateResult: T,
        val wasUnwrapped: Boolean,
    ) : ShellCommandGateCheck<T>

    data class Rejected(val reasonCode: String) : ShellCommandGateCheck<Nothing>
}

internal const val INVALID_SHELL_VALUE_WRAPPER_MESSAGE =
    "Error: shell_execute was refused because the <value#...> wrapper is invalid or unbalanced"

/**
 * Accepts only one hash-matched outer pair or one opening prefix at the start.
 * Any other value marker is rejected before RiskGate; ordinary commands pass
 * through unchanged.
 */
internal fun normalizeShellCommandValueWrapper(rawCommand: String): ShellCommandPreparation {
    val balancedWrapper = BALANCED_VALUE_WRAPPER.matchEntire(rawCommand)
    if (balancedWrapper != null) {
        val command = balancedWrapper.groupValues[2]
        val reason = findTaggedContentRejection(command, expectedOuterHash = balancedWrapper.groupValues[1])
        if (reason != null) return ShellCommandPreparation.Rejected(reason)
        if (command.isBlank()) return ShellCommandPreparation.Rejected("empty_value")
        return ShellCommandPreparation.Ready(command, wasUnwrapped = true)
    }

    val openingPrefix = OPENING_VALUE_PREFIX.find(rawCommand)
    if (openingPrefix != null) {
        val command = rawCommand.substring(openingPrefix.range.last + 1)
        val reason = findTaggedContentRejection(command, expectedOuterHash = openingPrefix.groupValues[1])
        if (reason != null) return ShellCommandPreparation.Rejected(reason)
        if (command.isBlank()) return ShellCommandPreparation.Rejected("empty_value")
        return ShellCommandPreparation.Ready(command, wasUnwrapped = true)
    }

    val reason = findTaggedContentRejection(rawCommand, expectedOuterHash = null)
    if (reason != null) return ShellCommandPreparation.Rejected(reason)
    return ShellCommandPreparation.Ready(rawCommand, wasUnwrapped = false)
}

/** Run the supplied RiskGate callback only for a valid command. */
internal suspend fun <T> checkShellCommandBeforeRiskGate(
    rawCommand: String,
    riskGate: suspend (String) -> T,
): ShellCommandGateCheck<T> = when (val preparation = normalizeShellCommandValueWrapper(rawCommand)) {
    is ShellCommandPreparation.Rejected -> ShellCommandGateCheck.Rejected(preparation.reasonCode)
    is ShellCommandPreparation.Ready -> checkPreparedShellCommandBeforeRiskGate(preparation, riskGate)
}

/** Pass a command already validated at the start of executeShellCommand to RiskGate. */
internal suspend fun <T> checkPreparedShellCommandBeforeRiskGate(
    preparation: ShellCommandPreparation.Ready,
    riskGate: suspend (String) -> T,
): ShellCommandGateCheck.Allowed<T> = ShellCommandGateCheck.Allowed(
    command = preparation.command,
    gateResult = riskGate(preparation.command),
    wasUnwrapped = preparation.wasUnwrapped,
)

/** Classify the first marker, without ever including command text in a rejection. */
private fun findTaggedContentRejection(command: String, expectedOuterHash: String?): String? {
    val marker = VALUE_MARKER_PREFIX.find(command) ?: return null
    val tag = VALUE_TAG.matchAt(command, marker.range.first) ?: return "malformed_tag"
    val isClosingTag = tag.groupValues[1] == "</"
    if (!isClosingTag) {
        return if (expectedOuterHash == null) "inner_tag" else "nested_tag"
    }
    if (expectedOuterHash == null) return "stray_closing_tag"
    if (tag.groupValues[2] != expectedOuterHash) return "hash_mismatch"
    return "inner_tag"
}

private val BALANCED_VALUE_WRAPPER = Regex(
    """^\s*<value#([0-9a-fA-F]+)>\r?\n?([\s\S]*?)\r?\n?</value#\1>\s*$""",
)
private val OPENING_VALUE_PREFIX = Regex(
    """^\s*<value#([0-9a-fA-F]+)>\r?\n?""",
)
private val VALUE_MARKER_PREFIX = Regex("""</?value#""")
private val VALUE_TAG = Regex("""(</?)value#([0-9a-fA-F]+)>""")
