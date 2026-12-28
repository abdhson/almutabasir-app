package com.openminis.app.sandbox

import java.security.MessageDigest

/**
 * What a command may say about itself in a log line.
 *
 * `ShellExecutor` used to log the command text verbatim on three paths — before
 * running it, on timeout, and in the failure stack. That text is the one place
 * in this app where a secret is routinely present and routinely invisible:
 * users paste `curl -H "Authorization: Bearer …"`, `export OPENAI_API_KEY=…`,
 * `git clone https://user:token@…`, and `mysql -p…` into the shell. Logcat is
 * readable by the debugger, by bug-report captures and by anything the user
 * shares, and the shell is the highest-volume source of exactly the strings
 * that must never leave the device.
 *
 * So the log keeps only what is useful for diagnosing a failure and cannot be
 * turned back into the command: its length, a digest to correlate repeats of
 * the same command, the program name when it is a bare name, and whether the
 * line LOOKS like it carries a credential. Nothing else.
 */
internal object CommandRedaction {

    /** A bare program name (`ls`, `python3`, `yt-dlp`) — no path, no assignment. */
    private val BARE_PROGRAM = Regex("^[A-Za-z0-9._-]{1,32}$")

    /**
     * Words that mark a line as credential-bearing. Deliberately broad: a false
     * positive only adds `sensitive=yes` to a log line, while a false negative
     * leaves the flag lying about a command that did carry a secret.
     */
    private val SENSITIVE_WORDS = Regex(
        "(?i)(pass(word|wd|phrase)?|secret|token|api[_-]?key|apikey|authorization|bearer|" +
            "private[_-]?key|credential|cookie|session[_-]?id)"
    )

    /**
     * A redacted one-line summary of [command].
     *
     * `length=… sha256=… program=… sensitive=…` — stable for the same command,
     * and safe to paste into a bug report.
     */
    fun summary(command: String): String =
        "length=${command.length} sha256=${digest(command)} " +
            "program=${programName(command)} sensitive=${if (looksSensitive(command)) "yes" else "no"}"

    /** The first word, only when it is a bare name that cannot be a value. */
    private fun programName(command: String): String {
        val first = command.trim().split(WHITESPACE).firstOrNull().orEmpty()
        if (first.isEmpty() || first.contains('=') || first.contains('/') || first.contains(':')) {
            return "?"
        }
        return first.takeIf { BARE_PROGRAM.matches(it) } ?: "?"
    }

    /** Whether the line names something that is normally a credential. */
    fun looksSensitive(command: String): Boolean = SENSITIVE_WORDS.containsMatchIn(command)

    /** First 16 hex chars of SHA-256 — enough to correlate, useless to reverse. */
    private fun digest(command: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(command.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(16)

    private val WHITESPACE = Regex("\\s+")
}
