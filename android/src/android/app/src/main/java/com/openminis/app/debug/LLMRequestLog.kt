package com.openminis.app.debug

import com.openminis.app.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.UUID

/**
 * Ring buffer that captures recent LLM API requests and responses for debugging.
 * Accessible via debug.llmRequests JSON-RPC method.
 */
object LLMRequestLog {

    private const val MAX_ENTRIES = 20

    /**
     * T302: cap each retained `requestBody` at this many characters. Real
     * agent-loop request bodies can run 30+ MB (full message history with
     * heavy tool outputs); pinning 20 of those in a ring buffer was the
     * direct cause of an OOM crash on a HONOR PTP-AN00 — the JVM heap
     * blew past target footprint trying to hold ~600 MB of transient
     * debug strings. The truncated body is still useful for diagnosing
     * cache-prefix stability and small request shape.
     */
    private const val MAX_BODY_CHARS = 64 * 1024

    data class Entry(
        val requestId: String = UUID.randomUUID().toString(),
        val provider: String,
        val timestamp: Long = System.currentTimeMillis(),
        val requestURL: String,
        val requestMethod: String = "POST",
        val requestHeaders: Map<String, String>,
        val requestBody: String,      // JSON string — capped at MAX_BODY_CHARS by add()
        val durationMs: Long = 0,
        val responseStatusCode: Int = 0,
        val responseBody: String = "", // first 2000 chars
        val usage: JSONObject? = null,
        val attempt: Int = 1,
        val ttfbMs: Long? = null,
        val stream: Boolean = true,
        val cancelled: Boolean = false,
        val retryReason: String? = null,
    )

    private val entries = mutableListOf<Entry>()

    // nanoMuse: header names whose values are credentials; matched case-insensitively, and any
    // name containing "token" or "secret" counts too. The copy keeps the caller's order (#347).
    private val CREDENTIAL_HEADERS = setOf(
        "authorization", "proxy-authorization", "x-api-key", "api-key", "apikey",
        "x-goog-api-key", "cookie", "set-cookie",
    )

    internal fun redactSensitiveHeaders(headers: Map<String, String>): Map<String, String> {
        val copy = LinkedHashMap<String, String>(headers.size)
        for ((name, value) in headers) {
            val lower = name.lowercase()
            val secret = lower in CREDENTIAL_HEADERS || lower.contains("key") || lower.contains("token") ||
                lower.contains("secret") || lower.contains("auth")
            copy[name] = if (secret) "[REDACTED]" else value
        }
        return copy
    }

    private fun isSensitiveName(name: String): Boolean {
        val lower = name.lowercase()
        return lower.contains("key") || lower.contains("token") || lower.contains("secret") ||
            lower.contains("auth") || lower.contains("password") || lower == "credential"
    }

    internal fun redactSensitiveUrl(url: String): String = runCatching {
        val parsed = URI(url)
        // Query parameters are never useful in the in-app diagnostic and may carry
        // provider keys (notably Gemini), so drop the entire query rather than trying
        // to maintain an allow-list of safe parameter names.
        URI(parsed.scheme, parsed.rawAuthority, parsed.path, null, null).toString()
    }.getOrElse { url.substringBefore('?').substringBefore('#') }

    internal fun redactSensitiveBody(body: String): String = body
        .replace(Regex("(?i)([\\\"']?[^\\\"'\\s,{}]*(?:key|token|secret|auth|password)[^\\\"'\\s,{}]*[\\\"']?\\s*[:=]\\s*[\\\"']?)[^\\\"'\\s,}]+"), "$1[REDACTED]")

    @Synchronized
    fun add(entry: Entry) {
        // T302: belt-and-suspenders. Release builds short-circuit the whole
        // log because the only consumer is the debug.llmRequests JSON-RPC
        // surface, which release users never reach — keeping a 20-deep ring
        // buffer of multi-MB request bodies hot for nobody is exactly the
        // OOM the HONOR PTP-AN00 user hit. Debug builds still record, with
        // each entry truncated to MAX_BODY_CHARS so even a single retained
        // entry can't push a memory-tight device over the line.
        if (!BuildConfig.DEBUG) return
        // nanoMuse: keep an independent, masked copy of the headers so no credential sits
        // in this buffer and a later change to the caller's map cannot rewrite the entry (#347).
        val masked = entry.copy(
            requestURL = redactSensitiveUrl(entry.requestURL),
            requestHeaders = redactSensitiveHeaders(entry.requestHeaders),
            requestBody = redactSensitiveBody(entry.requestBody),
        )
        val safeEntry = if (masked.requestBody.length > MAX_BODY_CHARS) {
            masked.copy(
                requestBody = masked.requestBody.take(MAX_BODY_CHARS) +
                    "\n…[truncated ${masked.requestBody.length - MAX_BODY_CHARS} chars]",
            )
        } else masked
        entries.add(safeEntry)
        if (entries.size > MAX_ENTRIES) {
            entries.removeAt(0)
        }
    }

    @Synchronized
    fun getAll(): List<Entry> = entries.toList()

    @Synchronized
    fun getLast(n: Int): List<Entry> = entries.takeLast(n)

    /** A compact, credential-free summary suitable for the normal chat error UI. */
    @Synchronized
    fun lastSafeDiagnostic(): String? = entries.lastOrNull()?.let { entry ->
        buildString {
            append("requestId=").append(entry.requestId)
            append(" provider=").append(entry.provider)
            append(" status=").append(entry.responseStatusCode)
            append(" attempt=").append(entry.attempt)
            append(" ttfbMs=").append(entry.ttfbMs ?: "-")
            append(" durationMs=").append(entry.durationMs)
            append(" stream=").append(entry.stream)
            append(" cancelled=").append(entry.cancelled)
            entry.retryReason?.takeIf { it.isNotBlank() }?.let { append(" retryReason=").append(it.take(80)) }
        }
    }

    @Synchronized
    fun clear() = entries.clear()

    fun toJSON(last: Int? = null): JSONObject {
        val list = if (last != null) getLast(last) else getAll()
        val array = JSONArray()
        for (entry in list) {
            array.put(JSONObject().apply {
                put("requestId", entry.requestId)
                put("provider", entry.provider)
                put("timestamp", entry.timestamp)
                put("requestURL", entry.requestURL)
                put("requestMethod", entry.requestMethod)
                put("requestHeaders", JSONObject(entry.requestHeaders))
                put("requestBody", try { JSONObject(entry.requestBody) } catch (_: Exception) { entry.requestBody })
                put("durationMs", entry.durationMs)
                put("responseStatusCode", entry.responseStatusCode)
                put("attempt", entry.attempt)
                put("ttfbMs", entry.ttfbMs)
                put("stream", entry.stream)
                put("cancelled", entry.cancelled)
                if (entry.retryReason != null) put("retryReason", entry.retryReason)
                if (entry.responseBody.isNotEmpty()) {
                    put("responseBody", entry.responseBody)
                }
                if (entry.usage != null) {
                    put("usage", entry.usage)
                }
            })
        }
        return JSONObject().apply {
            put("count", list.size)
            put("requests", array)
        }
    }
}
