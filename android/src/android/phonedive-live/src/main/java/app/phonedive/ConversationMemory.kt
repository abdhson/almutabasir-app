package app.phonedive

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One request of the user and what the agent did for it. */
data class ConversationTurn(
    val userText: String,
    val app: String,
    val summary: String,
    val agentMessage: String? = null,
    val atMs: Long = System.currentTimeMillis(),
)

/**
 * The short-term memory that all providers share, so "yes, install it" keeps its meaning after a provider change.
 *
 * - Default mode (OFF): in-memory only, 30-minute TTL ([MAX_AGE_MS]), up to [MAX_TURNS] turns.
 * - Experimental 24-hour mode (opt-in via Settings): persists turns locally on-device in [storeFile]
 *   across sessions for up to 24 hours ([DAY_AGE_MS]), automatically pruning expired entries.
 *
 * The text goes to the model with every step of a task, so its size is a direct cost.
 * The newest turns keep their detail. Older turns are short. [MAX_CHARS] / [MAX_CHARS_24H] limit the total.
 */
class ConversationMemory(
    private val storeFile: File? = null,
    private val is24hEnabled: () -> Boolean = { false },
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val turns = ArrayDeque<ConversationTurn>()
    private var loadedFromDisk = false

    val size: Int
        @Synchronized get() {
            if (is24hEnabled()) ensureLoadedLocked(clock())
            return turns.size
        }

    /** Adds a turn. A turn with the same start time replaces the last one: a Live turn grows while it runs. */
    @Synchronized
    fun record(turn: ConversationTurn) {
        val extended = is24hEnabled()
        val refNow = if (extended) maxOf(turn.atMs, clock()) else turn.atMs
        if (extended) ensureLoadedLocked(refNow)
        if (turns.lastOrNull()?.atMs == turn.atMs) turns.removeLast()
        turns.addLast(turn)
        val maxTurns = if (extended) MAX_TURNS_24H else MAX_TURNS
        while (turns.size > maxTurns) turns.removeFirst()
        if (extended) {
            pruneOlderThanLocked(refNow, DAY_AGE_MS)
            saveLocked()
        }
    }

    /** Clears all in-memory turns and removes any persisted 24-hour store file. */
    @Synchronized
    fun clear() {
        turns.clear()
        loadedFromDisk = false
        storeFile?.let { f ->
            runCatching { f.delete() }
            runCatching { File(f.parentFile, "${f.name}.tmp").delete() }
        }
    }

    /** The memory as prompt text, oldest first. Empty when there is nothing recent. */
    @Synchronized
    fun promptBlock(nowMs: Long = clock()): String {
        val extended = is24hEnabled()
        if (extended) ensureLoadedLocked(nowMs)
        val maxAge = if (extended) DAY_AGE_MS else MAX_AGE_MS
        val maxChars = if (extended) MAX_CHARS_24H else MAX_CHARS
        val detailedLimit = if (extended) DETAILED_TURNS_24H else DETAILED_TURNS
        val lines = ArrayList<String>()
        var used = 0
        for ((age, turn) in turns.filter { nowMs - it.atMs <= maxAge }.asReversed().withIndex()) {
            val ageMs = if (extended) (nowMs - turn.atMs).coerceAtLeast(0L) else 0L
            val line = line(turn, detailed = age < detailedLimit, ageMs = ageMs)
            if (used + line.length > maxChars) break
            used += line.length
            lines += line
        }
        if (lines.isEmpty()) return ""
        val header = if (extended) {
            "Recent conversation (up to 24h, oldest first; use it for context and follow-ups; do not repeat past actions):\n"
        } else {
            "Recent conversation (oldest first; use it only to resolve \"it\", \"that\", \"yes\" or a follow-up; do not repeat these actions):\n"
        }
        return header + lines.asReversed().joinToString("")
    }

    private fun pruneOlderThanLocked(nowMs: Long, maxAgeMs: Long): Boolean {
        var removed = false
        while (turns.isNotEmpty() && nowMs - turns.first().atMs > maxAgeMs) {
            turns.removeFirst()
            removed = true
        }
        return removed
    }

    private fun ensureLoadedLocked(nowMs: Long) {
        if (loadedFromDisk) return
        loadedFromDisk = true
        val file = storeFile ?: return
        if (!file.exists()) return
        val diskTurns = readTurns(file)
        val freshDisk = diskTurns.filter { nowMs - it.atMs <= DAY_AGE_MS }
        val merged = LinkedHashMap<Long, ConversationTurn>()
        for (t in freshDisk) merged[t.atMs] = t
        for (t in turns) merged[t.atMs] = t
        val ordered = merged.values.sortedBy { it.atMs }.takeLast(MAX_TURNS_24H)
        turns.clear()
        for (t in ordered) turns.addLast(t)
        if (freshDisk.size != diskTurns.size) {
            saveLocked()
        }
    }

    private fun saveLocked() {
        val file = storeFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val arr = JSONArray()
            for (t in turns) {
                val o = JSONObject()
                    .put("u", t.userText)
                    .put("a", t.app)
                    .put("s", t.summary)
                    .put("t", t.atMs)
                if (!t.agentMessage.isNullOrBlank()) o.put("m", t.agentMessage)
                arr.put(o)
            }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(arr.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun line(t: ConversationTurn, detailed: Boolean, ageMs: Long = 0L) = buildString {
        fun clip(s: String, n: Int) = s.replace('\n', ' ').trim().take(n)
        append("- ")
        if (ageMs >= 60 * 60_000L) {
            append('[').append(ageMs / 3_600_000L).append("h ago] ")
        }
        append("User: \"").append(clip(t.userText, if (detailed) 160 else 80)).append('"')
        if (t.app.isNotBlank()) append(" | App: ").append(clip(t.app, 40))
        if (t.summary.isNotBlank()) append(" | Actions: ").append(clip(t.summary, if (detailed) 160 else 60))
        if (!t.agentMessage.isNullOrBlank()) append(" | Agent: \"").append(clip(t.agentMessage, if (detailed) 160 else 60)).append('"')
        append('\n')
    }

    companion object {
        const val MAX_TURNS = 12
        const val DETAILED_TURNS = 4
        const val MAX_AGE_MS = 30 * 60_000L
        const val MAX_CHARS = 2400

        const val DAY_AGE_MS = 24 * 60 * 60_000L
        const val MAX_TURNS_24H = 40
        const val DETAILED_TURNS_24H = 6
        const val MAX_CHARS_24H = 3200
        const val STORE_FILENAME = "conversation_memory_24h.json"

        fun storeFile(filesDir: File): File = File(filesDir, STORE_FILENAME)

        fun clearStore(filesDir: File) {
            val f = storeFile(filesDir)
            runCatching { f.delete() }
            runCatching { File(f.parentFile, "${f.name}.tmp").delete() }
        }

        fun countStored(filesDir: File, nowMs: Long = System.currentTimeMillis()): Int {
            val f = storeFile(filesDir)
            if (!f.exists()) return 0
            return readTurns(f).count { nowMs - it.atMs <= DAY_AGE_MS }
        }

        private fun readTurns(file: File): List<ConversationTurn> = runCatching {
            val raw = file.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) return emptyList()
            val arr = JSONArray(raw)
            val out = ArrayList<ConversationTurn>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val u = o.optString("u", "")
                if (u.isEmpty()) continue
                out += ConversationTurn(
                    userText = u,
                    app = o.optString("a", ""),
                    summary = o.optString("s", ""),
                    agentMessage = o.optString("m", "").takeIf { it.isNotEmpty() },
                    atMs = o.optLong("t", 0L),
                )
            }
            out
        }.getOrDefault(emptyList())
    }
}

/** Collects one Live turn from the separate transcript, tool and reply events. */
class LiveTurnRecorder {
    private var startedAt = System.currentTimeMillis()
    private var user = ""
    private val actions = ArrayList<String>()
    private var said = ""
    private var confirmAnswer = false

    /** The user starts to speak or type. The answer to a confirm card belongs to the turn that asked. */
    @Synchronized
    fun begin(isConfirmAnswer: Boolean = false, nowMs: Long = System.currentTimeMillis()) {
        confirmAnswer = isConfirmAnswer
        if (isConfirmAnswer) return
        startedAt = nowMs
        user = ""
        actions.clear()
        said = ""
    }

    @Synchronized
    fun heard(text: String) { if (!confirmAnswer) user = text }

    @Synchronized
    fun did(commands: String) {
        val one = commands.lines().filter { it.isNotBlank() }.joinToString("; ")
        if (one.isNotEmpty()) actions += one
    }

    @Synchronized
    fun answered(text: String) { said = text }

    /** The turn so far, or null when there is nothing useful to remember. */
    @Synchronized
    fun turn(app: String): ConversationTurn? {
        if (user.isEmpty() || (actions.isEmpty() && said.isEmpty())) return null
        return ConversationTurn(user, app, actions.takeLast(4).joinToString("; "), said.ifEmpty { null }, startedAt)
    }
}

/**
 * The size limit of a Live session. The server counts the full session again on each turn,
 * so without a limit the cost of a turn grows up to about 105,000 tokens.
 * At [TRIGGER_TOKENS] the server drops the oldest content down to [TARGET_TOKENS].
 * The system instruction always stays, and it holds the [ConversationMemory] text.
 */
object LiveContextLimit {
    const val TRIGGER_TOKENS = 32_000
    const val TARGET_TOKENS = 16_000
}
