package app.phonedive

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.Locale
import kotlin.coroutines.coroutineContext

/** Metadata for one OpenRouter model used by the searchable model picker UI. */
data class OpenRouterModelInfo(
    val id: String,
    val name: String,
    val supportsVision: Boolean = true,
    val pricingLabel: String = "",
    val contextLength: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("vision", supportsVision)
        .put("price", pricingLabel)
        .put("ctx", contextLength)

    companion object {
        fun fromJson(o: JSONObject): OpenRouterModelInfo? {
            val id = o.optString("id").trim()
            if (id.isEmpty()) return null
            return OpenRouterModelInfo(
                id = id,
                name = o.optString("name").ifBlank { id.substringAfter('/') },
                supportsVision = o.optBoolean("vision", true),
                pricingLabel = o.optString("price", ""),
                contextLength = o.optInt("ctx", 0),
            )
        }

        fun listFromJson(raw: String): List<OpenRouterModelInfo> {
            if (raw.isBlank()) return emptyList()
            val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let(::fromJson)?.let(::add)
                }
            }
        }

        fun listToJson(list: List<OpenRouterModelInfo>): String =
            JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()
    }
}

/** Three simple speed-vs-accuracy presets for OpenRouter (matching iOS & Mobile Dive). */
enum class OpenRouterPreset(val modelId: String, val backupModelId: String) {
    FASTEST("deepseek/deepseek-v4.1-flash-1214", "google/gemini-2.5-flash"),
    BALANCED("google/gemini-2.5-flash", "openai/gpt-4o-mini"),
    CAREFUL("anthropic/claude-sonnet-4", "google/gemini-2.5-flash");

    companion object {
        fun matching(modelId: String): OpenRouterPreset? = entries.firstOrNull { it.modelId == modelId }
    }
}

/** Tracks OpenRouter session requests, step latency, spend (`usage.cost`), and remaining credit. */
object OpenRouterStats {
    @Volatile var requests: Int = 0
        private set
    @Volatile var totalMs: Long = 0L
        private set
    @Volatile var totalUsd: Double = 0.0
        private set
    @Volatile var remainingCreditUsd: Double? = null
        private set

    @Synchronized fun recordStep(durationMs: Long) {
        if (durationMs < 0) return
        requests += 1
        totalMs += durationMs
    }

    @Synchronized fun addCost(usd: Double) {
        if (!usd.isFinite() || usd <= 0.0) return
        totalUsd += usd
    }

    fun setCredit(usd: Double?) { remainingCreditUsd = usd }

    val avgStepSeconds: Double? get() = if (requests > 0) (totalMs / 1000.0) / requests else null

    @Synchronized fun reset() {
        requests = 0; totalMs = 0L; totalUsd = 0.0
    }
}

/** Curated fast vision presets + live catalog fetcher from `GET https://openrouter.ai/api/v1/models`. */
object OpenRouterCatalog {
    const val DEFAULT_MODEL = "deepseek/deepseek-v4.1-flash-1214"
    const val DEFAULT_BACKUP_MODEL = "google/gemini-2.5-flash"

    val curated: List<OpenRouterModelInfo> = listOf(
        OpenRouterModelInfo("deepseek/deepseek-v4.1-flash-1214", "DeepSeek V4.1 Flash", true, "", 0),
        OpenRouterModelInfo("google/gemini-2.5-flash", "Gemini 2.5 Flash", true, "", 0),
        OpenRouterModelInfo("openai/gpt-4o-mini", "GPT-4o Mini", true, "", 0),
        OpenRouterModelInfo("anthropic/claude-sonnet-4", "Claude Sonnet 4", true, "", 0),
        OpenRouterModelInfo("qwen/qwen2.5-vl-72b-instruct", "Qwen 2.5 VL 72B", true, "", 0),
        OpenRouterModelInfo("meta-llama/llama-4-maverick", "Llama 4 Maverick", true, "", 0),
    )

    private val curatedOrder = curated.withIndex().associate { it.value.id to it.index }

    /** Fetches live OpenRouter models sorted with curated presets first, then vision models by name. */
    suspend fun fetchModels(apiKey: String? = null): List<OpenRouterModelInfo> = withContext(Dispatchers.IO) {
        val reqBuilder = Request.Builder()
            .url("https://openrouter.ai/api/v1/models")
            .header("Accept", "application/json")
            .header("HTTP-Referer", "https://github.com/tamtom/phonedive")
            .header("X-Title", "PhoneDive")
        if (!apiKey.isNullOrBlank()) reqBuilder.header("Authorization", "Bearer $apiKey")
        Http.cloud.newCall(reqBuilder.build()).execute().use { res ->
            if (!res.isSuccessful) throw PlannerError("OpenRouter models HTTP ${res.code}")
            val raw = res.body?.string().orEmpty()
            parseModelsResponse(raw)
        }
    }

    internal fun parseModelsResponse(raw: String): List<OpenRouterModelInfo> {
        val data = runCatching { JSONObject(raw).optJSONArray("data") }.getOrNull() ?: return curated
        val out = ArrayList<OpenRouterModelInfo>(data.length())
        for (i in 0 until data.length()) {
            val o = data.optJSONObject(i) ?: continue
            val id = o.optString("id").trim()
            if (id.isEmpty()) continue
            val name = o.optString("name").ifBlank { id }
            val arch = o.optJSONObject("architecture")
            val modalities = arch?.optJSONArray("input_modalities")
            var vision = false
            if (modalities != null) {
                for (j in 0 until modalities.length()) {
                    if (modalities.optString(j).equals("image", ignoreCase = true)) {
                        vision = true
                        break
                    }
                }
            } else {
                val mod = arch?.optString("modality").orEmpty().lowercase(Locale.US)
                vision = "image" in mod
            }
            val promptCost = o.optJSONObject("pricing")?.optString("prompt")?.toDoubleOrNull()
            val priceLabel = formatPricePerMillion(promptCost)
            val ctx = o.optInt("context_length", 0)
            out += OpenRouterModelInfo(id, name, vision, priceLabel, ctx)
        }
        if (out.isEmpty()) return curated
        // Merge curated presets that might not appear yet, keeping curated order at the top.
        val existingIds = out.mapTo(HashSet()) { it.id }
        for (preset in curated) {
            if (preset.id !in existingIds) out += preset
        }
        return out.sortedWith(
            compareBy<OpenRouterModelInfo> { curatedOrder[it.id] ?: Int.MAX_VALUE }
                .thenByDescending { it.supportsVision }
                .thenBy { it.name.lowercase(Locale.US) }
        )
    }

    internal fun formatPricePerMillion(perToken: Double?): String {
        if (perToken == null || perToken < 0.0) return ""
        val perM = perToken * 1_000_000.0
        return when {
            perM <= 0.0001 -> "Free"
            perM < 0.10 -> String.format(Locale.US, "$%.3f/M", perM)
            perM < 10.0 -> String.format(Locale.US, "$%.2f/M", perM)
            else -> String.format(Locale.US, "$%.1f/M", perM)
        }
    }
}

/**
 * 5. OpenRouter Multi-Model Vision Planner (`https://openrouter.ai/api/v1/chat/completions`).
 * Uses `provider.sort = "latency"`, SSE streaming, vision-rejection fallback, and transient retry before first token.
 */
class OpenRouterPlanner(private val key: String, private val model: String) : Planner {
    override val name = "openrouter:$model"

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    override suspend fun stream(turn: Turn, onText: (String) -> Unit) {
        val wantImage = turn.image != null && model !in textOnlyModels
        var emitted = false
        val tracking: (String) -> Unit = { chunk ->
            emitted = true
            onText(chunk)
        }
        var lastError: Exception? = null
        for (attempt in 1..2) {
            try {
                streamOnce(turn, includeImage = wantImage && model !in textOnlyModels, onText = tracking)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: PlannerError) {
                val msg = e.message.orEmpty().lowercase(Locale.US)
                if (!emitted && wantImage && model !in textOnlyModels && (
                        msg.contains("image_url") || msg.contains("vision") ||
                            msg.contains("multimodal") || msg.contains("does not support image") ||
                            msg.contains("http 400")
                    )
                ) {
                    textOnlyModels.add(model)
                    streamOnce(turn, includeImage = false, onText = tracking)
                    return
                }
                val retryable = !emitted && (
                    msg.contains("http 429") || msg.contains("http 502") ||
                        msg.contains("http 503") || msg.contains("http 504")
                )
                lastError = e
                if (!retryable || attempt == 2) throw e
                delay(350L * attempt)
            }
        }
        throw lastError ?: PlannerError("OpenRouter failed")
    }

    override suspend fun warm(system: String) {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return
        withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder()
                    .url("https://openrouter.ai/api/v1/key")
                    .header("Authorization", "Bearer $trimmed")
                    .build()
                Http.cloud.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) return@use
                    val data = JSONObject(res.body?.string().orEmpty()).optJSONObject("data") ?: return@use
                    if (!data.isNull("limit_remaining")) {
                        val rem = data.optDouble("limit_remaining", Double.NaN)
                        if (rem.isFinite() && rem >= 0.0) OpenRouterStats.setCredit(rem)
                    }
                }
            }
        }
    }

    private suspend fun streamOnce(turn: Turn, includeImage: Boolean, onText: (String) -> Unit) {
        val userContent: Any = if (includeImage && turn.image != null) {
            JSONArray()
                .put(JSONObject().put("type", "text").put("text", turn.text))
                .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,${turn.image}")))
        } else {
            turn.text
        }
        val body = JSONObject()
            .put("model", model)
            .put("stream", true)
            .put("max_tokens", if (turn.thinking) 1800 else 650)
            .put("temperature", 0.1)
            .put("provider", JSONObject().put("sort", "latency").put("data_collection", "deny"))
            .put("usage", JSONObject().put("include", true))
            .apply {
                if (turn.thinking) {
                    put("reasoning", JSONObject().put("effort", "low").put("exclude", true))
                }
            }
            .put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", turn.system))
                    .put(JSONObject().put("role", "user").put("content", userContent))
            )
            .toString()

        val req = Request.Builder()
            .url("https://openrouter.ai/api/v1/chat/completions")
            .header("Authorization", "Bearer $key")
            .header("Accept", "text/event-stream")
            .header("HTTP-Referer", "https://github.com/tamtom/phonedive")
            .header("X-Title", "PhoneDive")
            .post(body.toRequestBody(jsonMedia))
            .build()

        val startedMs = android.os.SystemClock.uptimeMillis()
        withContext(Dispatchers.IO) {
            val call = Http.cloud.newCall(req)
            val reg = coroutineContext.job.invokeOnCompletion { runCatching { call.cancel() } }
            try {
                call.execute().use { res ->
                    if (!res.isSuccessful) {
                        val err = res.body?.string()?.take(300).orEmpty()
                        throw PlannerError("OpenRouter HTTP ${res.code} $err".trim())
                    }
                    val reader = res.body?.charStream()?.buffered() ?: return@use
                    try {
                        while (true) {
                            coroutineContext.ensureActive()
                            val line = reader.readLine() ?: break
                            if (!line.startsWith("data:")) continue
                            val data = line.substring(5).trim()
                            if (data == "[DONE]") break
                            val obj = runCatching { JSONObject(data) }.getOrNull() ?: continue
                            val cost = obj.optJSONObject("usage")?.optDouble("cost", Double.NaN)
                            if (cost != null && cost.isFinite() && cost > 0.0) OpenRouterStats.addCost(cost)
                            val errObj = obj.optJSONObject("error")
                            if (errObj != null) {
                                throw PlannerError("OpenRouter ${errObj.optStringOrNull("message") ?: "error"}")
                            }
                            val delta = obj.optJSONArray("choices")?.optJSONObject(0)
                                ?.optJSONObject("delta")?.optStringOrNull("content")
                            if (!delta.isNullOrEmpty()) onText(delta)
                        }
                    } finally {
                        OpenRouterStats.recordStep(android.os.SystemClock.uptimeMillis() - startedMs)
                    }
                }
            } finally {
                reg.dispose()
            }
        }
    }

    private companion object {
        val textOnlyModels: MutableSet<String> = Collections.synchronizedSet(HashSet())
    }
}

/**
 * Automatic Backup Model / Provider Failover wrapper.
 * If the primary planner fails BEFORE emitting any action text (network drop, 429, 5xx, auth issue),
 * seamlessly retries the exact same turn on each configured backup planner in order.
 */
class FailoverPlanner(
    private val primary: Planner,
    private val backups: List<Planner>,
    private val onFailover: (from: String, to: String, reason: String) -> Unit = { _, _, _ -> },
) : Planner {
    override val name: String =
        if (backups.isEmpty()) primary.name else "${primary.name} (backup: ${backups.first().name})"

    override suspend fun stream(turn: Turn, onText: (String) -> Unit) {
        val chain = buildList {
            add(primary)
            addAll(backups)
        }
        var lastErr: Exception? = null
        for ((idx, candidate) in chain.withIndex()) {
            var emitted = false
            try {
                candidate.stream(turn) { chunk ->
                    if (chunk.isNotEmpty()) emitted = true
                    onText(chunk)
                }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastErr = e
                // Never duplicate output if the failing model already streamed partial actions.
                if (emitted || idx == chain.lastIndex) throw e
                val next = chain[idx + 1]
                onFailover(candidate.name, next.name, e.message ?: e.javaClass.simpleName)
            }
        }
        throw lastErr ?: PlannerError("All planners failed")
    }

    override suspend fun warm(system: String) {
        primary.warm(system)
    }

    override suspend fun end(task: String) {
        primary.end(task)
        backups.forEach { it.end(task) }
    }
}
