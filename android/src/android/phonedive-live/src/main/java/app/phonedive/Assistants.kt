package app.phonedive

import java.util.Locale

/** The AI providers and their models, as the home screen and the model sheet show them. */
object Assistants {
    data class Provider(val id: String, val title: String, val railTitle: String, val icon: Int, val live: Boolean = false)
    data class Model(val id: String, val name: String, val note: String = "")

    val all = listOf(
        Provider("skydive", "Live Stream", "Live Stream", R.drawable.ic_ai_skydive, live = true),
        Provider("gemini_live", "Gemini Live", "Gemini Live", R.drawable.ic_ai_gemini, live = true),
        Provider("openai_realtime", "OpenAI Realtime", "Realtime", R.drawable.ic_ai_openai, live = true),
        Provider("chatgpt", "ChatGPT", "ChatGPT", R.drawable.ic_ai_openai),
        Provider("gemini_flash", "Gemini Flash", "Gemini", R.drawable.ic_ai_gemini),
        Provider("deepseek", "DeepSeek", "DeepSeek", R.drawable.ic_ai_deepseek),
        Provider("openrouter", "OpenRouter", "OpenRouter", R.drawable.ic_ai_openrouter),
        Provider("claude", "Claude", "Claude", R.drawable.ic_ai_claude),
    )

    fun provider(id: String) = all.firstOrNull { it.id == id } ?: all.first()

    /** The model id that the provider uses now. Skydive has no model choice, so its id is empty. */
    fun currentModel(prefs: Prefs, provider: String = prefs.provider): String = when (provider) {
        "gemini_live" -> prefs.geminiLiveModel
        "openai_realtime" -> prefs.openaiRealtimeModel
        "openrouter" -> prefs.openrouterModel
        "chatgpt" -> prefs.chatGptModel
        "deepseek" -> prefs.deepseekModel
        "gemini_flash" -> prefs.geminiFlashModel
        "claude" -> prefs.claudeModel
        else -> ""
    }

    /** The name for the home chip, for example "Gemini 4 Live". */
    fun currentName(prefs: Prefs): String {
        val id = currentModel(prefs)
        return when (prefs.provider) {
            "openrouter" -> prefs.openrouterModels.firstOrNull { it.id == id }?.name?.substringAfter(": ")
            "chatgpt" -> prefs.chatGptModels.firstOrNull { it.id == id }?.name
            else -> null
        }?.takeIf { it.isNotBlank() } ?: displayName(prefs.provider, id)
    }

    fun displayName(provider: String, id: String): String {
        if (id.isBlank()) return provider(provider).title
        val words = id.substringAfterLast('/').split('-', '_').filter { it.isNotEmpty() }.joinToString(" ") {
            when (it.lowercase(Locale.US)) {
                "gpt" -> "GPT"
                "deepseek" -> "DeepSeek"
                else -> it.replaceFirstChar { c -> c.uppercase(Locale.US) }
            }
        }
        return if (provider == "claude" && !words.startsWith("Claude")) "Claude $words" else words
    }

    /** The models to offer for a provider. The model in use is always in the list. */
    fun models(prefs: Prefs, provider: String): List<Model> {
        val current = currentModel(prefs, provider)
        val known = when (provider) {
            "gemini_live" -> listOf("gemini-4-live", "gemini-live-1")
            "openai_realtime" -> listOf("gpt-realtime-2.1", "gpt-realtime-2.1-mini", "gpt-realtime-2")
            "deepseek" -> listOf("deepseek-flash", "deepseek-chat")
            "claude" -> listOf("sonnet", "opus", "haiku")
            "chatgpt" -> return prefs.chatGptModels.map { Model(it.id, it.name, it.description) }.let { list ->
                if (list.any { it.id == current }) list else listOf(Model(current, displayName(provider, current))) + list
            }
            "skydive" -> return listOf(Model("", "Live Stream"))
            else -> emptyList()
        }
        return (known + current).distinct().map { Model(it, displayName(provider, it)) }
    }

    /** Makes a provider and one of its models active. */
    fun select(prefs: Prefs, provider: String, model: String) {
        when (provider) {
            "gemini_live" -> prefs.geminiLiveModel = model
            "openai_realtime" -> prefs.openaiRealtimeModel = model
            "openrouter" -> prefs.openrouterModel = model
            "chatgpt" -> prefs.chatGptModel = model
            "deepseek" -> prefs.deepseekModel = model
            "gemini_flash" -> prefs.geminiFlashModel = model
            "claude" -> prefs.claudeModel = model
        }
        activate(prefs, provider)
    }

    /** Live voice models have no push-to-talk mode, so Smart becomes Hands-Free. */
    fun activate(prefs: Prefs, provider: String) {
        prefs.provider = provider
        if (provider(provider).live && prefs.micMode == "smart") prefs.micMode = "live"
    }
}
