package com.openminis.app.ui.chat

/** Result of validating a shell command's optional outer value wrapper. */
internal sealed interface ShellCommandPreparation {
    data class Ready(
        val command: String,
        val wasUnwrapped: Boolean,
    ) : ShellCommandPreparation

    data object Rejected : ShellCommandPreparation
}

/** Result of passing a prepared command through RiskGate. */
internal sealed interface ShellCommandGateCheck<out T> {
    data class Allowed<T>(
        val command: String,
        val gateResult: T,
        val wasUnwrapped: Boolean,
    ) : ShellCommandGateCheck<T>

    data object Rejected : ShellCommandGateCheck<Nothing>
}

internal const val INVALID_SHELL_VALUE_WRAPPER_MESSAGE =
    "Error: shell_execute was refused because the <value#...> wrapper is invalid or unbalanced. No shell command was executed."

/**
 * Removes only one complete, hash-matched outer value wrapper. Any marker that
 * is malformed, mismatched, embedded, or nested is rejected. Ordinary commands
 * are returned unchanged.
 */
internal fun normalizeShellCommandValueWrapper(rawCommand: String): ShellCommandPreparation {
    val wrapper = BALANCED_VALUE_WRAPPER.matchEntire(rawCommand)
    val command: String
    val wasUnwrapped: Boolean

    if (wrapper != null) {
        command = wrapper.groupValues[2]
        if (command.isBlank() || VALUE_MARKER_PREFIX.containsMatchIn(command)) {
            return ShellCommandPreparation.Rejected
        }
        wasUnwrapped = true
    } else {
        if (VALUE_MARKER_PREFIX.containsMatchIn(rawCommand)) {
            return ShellCommandPreparation.Rejected
        }
        command = rawCommand
        wasUnwrapped = false
    }

    return ShellCommandPreparation.Ready(command, wasUnwrapped)
}

/** Run the supplied RiskGate callback only for a valid command. */
internal suspend fun <T> checkShellCommandBeforeRiskGate(
    rawCommand: String,
    riskGate: suspend (String) -> T,
): ShellCommandGateCheck<T> = when (val preparation = normalizeShellCommandValueWrapper(rawCommand)) {
    ShellCommandPreparation.Rejected -> ShellCommandGateCheck.Rejected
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

private val BALANCED_VALUE_WRAPPER = Regex(
    """^\s*<value#([0-9a-fA-F]+)>\r?\n?([\s\S]*?)\r?\n?</value#\1>\s*$""",
)
private val VALUE_MARKER_PREFIX = Regex("""</?value#""")
