package com.openminis.app.live

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A Gemini API model and the endpoint family it can safely use in this feature. */
data class GeminiLiveModel(
    val id: String,
    val displayName: String,
    val description: String,
    val inputTokenLimit: Int?,
    val outputTokenLimit: Int?,
    val supportedMethods: List<String>,
    val compatibility: Compatibility,
) {
    enum class Compatibility { BIDI_LIVE, TRANSCRIPTION_ONLY, TRANSLATION_ONLY, ROBOTICS_TEXT_ONLY, INTERACTIONS_ONLY, REST_ONLY }

    val selectableForLive: Boolean
        get() = compatibility == Compatibility.BIDI_LIVE || compatibility == Compatibility.ROBOTICS_TEXT_ONLY
}

data class GeminiModelCatalog(
    val models: List<GeminiLiveModel>,
    val truncatedAtPageLimit: Boolean = false,
) {
    val liveModels get() = models.filter { it.compatibility == GeminiLiveModel.Compatibility.BIDI_LIVE }
    val transcriptionModels get() = models.filter { it.compatibility == GeminiLiveModel.Compatibility.TRANSCRIPTION_ONLY }
    val translationModels get() = models.filter { it.compatibility == GeminiLiveModel.Compatibility.TRANSLATION_ONLY }
    val roboticsModels get() = models.filter { it.compatibility == GeminiLiveModel.Compatibility.ROBOTICS_TEXT_ONLY }
    val interactionsModels get() = models.filter { it.compatibility == GeminiLiveModel.Compatibility.INTERACTIONS_ONLY }
    val restModels get() = models.filter { it.compatibility == GeminiLiveModel.Compatibility.REST_ONLY }
    val selectableLiveModels get() = models.filter(GeminiLiveModel::selectableForLive)

    fun defaultLiveModel(): String? = liveModels.firstOrNull { it.id == LiveProtocol.MODEL }?.id
        ?: liveModels.firstOrNull()?.id

    fun isSelectableModel(id: String): Boolean = selectableLiveModels.any { it.id == id.removePrefix("models/") }

    fun toJson(): String = JSONObject().apply {
        put("truncatedAtPageLimit", truncatedAtPageLimit)
        put("models", JSONArray().apply {
            models.forEach { model -> put(JSONObject().apply {
                put("id", model.id)
                put("displayName", model.displayName)
                put("description", model.description)
                model.inputTokenLimit?.let { put("inputTokenLimit", it) }
                model.outputTokenLimit?.let { put("outputTokenLimit", it) }
                put("supportedMethods", JSONArray(model.supportedMethods))
                put("compatibility", model.compatibility.name)
            }) }
        })
    }.toString()

    companion object {
        fun fromJson(value: String): GeminiModelCatalog? = runCatching {
            val root = JSONObject(value)
            val rows = root.optJSONArray("models") ?: JSONArray()
            GeminiModelCatalog(
                models = (0 until rows.length()).mapNotNull { i ->
                    rows.optJSONObject(i)?.let { row ->
                        val methods = row.optJSONArray("supportedMethods") ?: JSONArray()
                        val compatibility = runCatching {
                            GeminiLiveModel.Compatibility.valueOf(row.getString("compatibility"))
                        }.getOrNull() ?: return@let null
                        GeminiLiveModel(
                            id = row.optString("id"),
                            displayName = row.optString("displayName"),
                            description = row.optString("description"),
                            inputTokenLimit = row.optInt("inputTokenLimit").takeIf { row.has("inputTokenLimit") },
                            outputTokenLimit = row.optInt("outputTokenLimit").takeIf { row.has("outputTokenLimit") },
                            supportedMethods = (0 until methods.length()).map { methods.optString(it) },
                            compatibility = compatibility,
                        )
                    }
                },
                truncatedAtPageLimit = root.optBoolean("truncatedAtPageLimit"),
            )
        }.getOrNull()
    }
}

data class ModelPage(val models: List<GeminiLiveModel>, val nextPageToken: String?)

object GeminiModelParser {
    private val recommendedLiveOrder = listOf(
        "gemini-live-1",
        "gemini-4-live",
        "gemini-3.8-live",
        "gemini-3.1-flash-live-preview",
        "gemini-2.5-flash-native-audio",
    )

    fun parsePage(json: String): ModelPage {
        val root = JSONObject(json)
        val models = root.optJSONArray("models") ?: JSONArray()
        val parsed = (0 until models.length()).mapNotNull { index ->
            val row = models.optJSONObject(index) ?: return@mapNotNull null
            val rawName = row.optString("name").trim()
            if (rawName.isBlank()) return@mapNotNull null
            val id = rawName.removePrefix("models/")
            val methodsJson = row.optJSONArray("supportedGenerationMethods") ?: JSONArray()
            val methods = (0 until methodsJson.length()).map { methodsJson.optString(it) }.filter(String::isNotBlank)
            val lowerId = id.lowercase()
            val searchLabel = (id + " " + row.optString("displayName")).lowercase()
            val isTranscription = "transcrib" in searchLabel
            val isTranslation = "translate" in searchLabel || "translation" in searchLabel
            val isRoboticsText = lowerId == "gemini-robotics-er-2-streaming-preview"
            val bidi = methods.any { it.equals("bidiGenerateContent", ignoreCase = true) } ||
                (id.equals(LiveProtocol.MODEL, ignoreCase = true) && methods.isEmpty())
            val compatibility = when {
                lowerId == "gemini-live-duplex-1" -> GeminiLiveModel.Compatibility.INTERACTIONS_ONLY
                isTranscription -> GeminiLiveModel.Compatibility.TRANSCRIPTION_ONLY
                isTranslation -> GeminiLiveModel.Compatibility.TRANSLATION_ONLY
                isRoboticsText -> GeminiLiveModel.Compatibility.ROBOTICS_TEXT_ONLY
                bidi -> GeminiLiveModel.Compatibility.BIDI_LIVE
                else -> GeminiLiveModel.Compatibility.REST_ONLY
            }
            GeminiLiveModel(
                id = id,
                displayName = row.optString("displayName").ifBlank { id },
                description = row.optString("description"),
                inputTokenLimit = row.optInt("inputTokenLimit").takeIf { row.has("inputTokenLimit") },
                outputTokenLimit = row.optInt("outputTokenLimit").takeIf { row.has("outputTokenLimit") },
                supportedMethods = methods,
                compatibility = compatibility,
            )
        }.distinctBy { it.id }.sortedWith(modelComparator)
        return ModelPage(parsed, root.optString("nextPageToken").takeIf(String::isNotBlank))
    }

    internal fun sortedModels(models: Collection<GeminiLiveModel>): List<GeminiLiveModel> = models.sortedWith(modelComparator)

    private val modelComparator = Comparator<GeminiLiveModel> { left, right ->
        val leftRank = recommendedLiveOrder.indexOf(left.id).let { if (it < 0) Int.MAX_VALUE else it }
        val rightRank = recommendedLiveOrder.indexOf(right.id).let { if (it < 0) Int.MAX_VALUE else it }
        if (leftRank != rightRank) leftRank.compareTo(rightRank) else {
            val byName = String.CASE_INSENSITIVE_ORDER.compare(left.displayName, right.displayName)
            if (byName != 0) byName else left.id.compareTo(right.id)
        }
    }
}

class ModelApiException(val httpStatus: Int?, val safeMessage: String) : IOException(safeMessage)

/** Lists every model visible to one key. API keys are sent only in the x-goog-api-key header. */
class GeminiModelRepository(
    client: OkHttpClient? = null,
    private val endpoint: HttpUrl = "https://generativelanguage.googleapis.com/v1beta/models".toHttpUrl(),
    private val maxPages: Int = 10,
) {
    private val client: OkHttpClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { client ?: createLiveHttpClient() }

    suspend fun fetch(apiKey: String): GeminiModelCatalog = withContext(Dispatchers.IO) {
        require(apiKey.isNotBlank()) { "مفتاح Gemini غير مضاف" }
        fetchBlocking(apiKey)
    }

    private fun fetchBlocking(apiKey: String): GeminiModelCatalog {
        val all = linkedMapOf<String, GeminiLiveModel>()
        var pageToken: String? = null
        var pageCount = 0
        while (pageCount < maxPages) {
            val url = endpoint.newBuilder().addQueryParameter("pageSize", "100").apply {
                pageToken?.let { addQueryParameter("pageToken", it) }
            }.build()
            val request = Request.Builder().url(url).header("x-goog-api-key", apiKey).get().build()
            val response = try {
                client.newCall(request).execute()
            } catch (_: IOException) {
                throw ModelApiException(null, "تعذر الاتصال بخدمة قائمة نماذج Gemini")
            }
            response.use { res ->
                if (!res.isSuccessful) throw ModelApiException(res.code, messageForHttpStatus(res.code))
                val body = res.body?.string() ?: throw ModelApiException(res.code, "استجابة قائمة النماذج فارغة")
                val page = try {
                    GeminiModelParser.parsePage(body)
                } catch (_: Exception) {
                    throw ModelApiException(res.code, "تعذر قراءة استجابة قائمة النماذج")
                }
                page.models.forEach { all[it.id] = it }
                pageCount++
                pageToken = page.nextPageToken
            }
            if (pageToken == null) break
        }
        return GeminiModelCatalog(
            models = GeminiModelParser.sortedModels(all.values),
            truncatedAtPageLimit = pageToken != null,
        )
    }

    companion object {
        fun createLiveHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()

        fun messageForHttpStatus(status: Int): String = when (status) {
            401, 403 -> "مفتاح Gemini غير صالح أو لا يملك صلاحية الوصول (HTTP $status)"
            429 -> "تم تجاوز حصة Gemini الحالية (HTTP 429)"
            else -> "تعذر جلب نماذج Gemini (HTTP $status)"
        }
    }
}
