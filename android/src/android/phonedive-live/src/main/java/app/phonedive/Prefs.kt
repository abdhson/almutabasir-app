package app.phonedive

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypted settings & preferences.
 * Preserves the original "phonedive.secrets" Keystore alias and "dsk" key so existing keys stay intact.
 */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("phonedive", Context.MODE_PRIVATE)

    private fun str(name: String, default: String) = sp.getString(name, default) ?: default
    private fun put(name: String, value: String) = sp.edit().putString(name, value).apply()
    private fun bool(name: String, default: Boolean) = sp.getBoolean(name, default)
    private fun put(name: String, value: Boolean) = sp.edit().putBoolean(name, value).apply()
    private fun int(name: String, default: Int) = sp.getInt(name, default)
    private fun put(name: String, value: Int) = sp.edit().putInt(name, value).apply()
    private fun long(name: String, default: Long) = sp.getLong(name, default)
    private fun put(name: String, value: Long) = sp.edit().putLong(name, value).apply()

    // ---- Active AI Provider ----
    // "skydive" | "gemini_live" | "openai_realtime" | "openrouter" | "chatgpt" | "deepseek" | "gemini_flash" | "claude"
    var provider: String
        get() = sp.getString("provider", null) ?: if (!geminiKey.isNullOrBlank()) "gemini_live" else "deepseek"
        set(v) = put("provider", v)

    /** Automatic backup failover for turn-based providers: "auto" | "off" | provider id. */
    var backupProvider: String
        get() = str("backup_provider", "off")
        set(v) = put("backup_provider", v)

    // ---- Models per provider ----
    var geminiLiveReasoning: String get() = str("gemini_live_reasoning", "MINIMAL"); set(v) = put("gemini_live_reasoning", v)
    var geminiLiveModel: String get() = str("gemini_live_model", "gemini-live-1"); set(v) = put("gemini_live_model", v)
    var openaiRealtimeModel: String
        get() = when (val m = str("openai_realtime_model", "gpt-realtime-2.1")) {
            "", "gpt-realtime" -> "gpt-realtime-2.1"
            "gpt-realtime-mini" -> "gpt-realtime-2.1-mini"
            else -> m
        }
        set(v) = put("openai_realtime_model", v)
    var openaiVoice: String get() = str("openai_voice", "alloy"); set(v) = put("openai_voice", v)
    var geminiFlashModel: String get() = str("gemini_flash_model", "gemini-3.8-flash"); set(v) = put("gemini_flash_model", v)
    var geminiTtsModel: String get() = str("gemini_tts_model", "gemini-3.8-flash-tts"); set(v) = put("gemini_tts_model", v)
    var geminiVoice: String get() = str("gemini_voice", "Kore"); set(v) = put("gemini_voice", v)
    /** Gemini Live: true = no speech after a phone action (speak only for a question). */
    var quietAfterActions: Boolean get() = bool("quiet_after_actions", true); set(v) = put("quiet_after_actions", v)
    /** Microphone for Live mode: "mic" (default — clean full-gain wideband mic, muted while model speaks) | "comm" (VoIP AEC). */
    var liveMicSource: String get() = str("live_mic_source", "mic"); set(v) = put("live_mic_source", v)
    var chatGptModel: String get() = str("chatgpt_model", ChatGptAuth.DEFAULT_MODEL); set(v) = put("chatgpt_model", v)
    /** The model list from the last sign-in or refresh, as JSON (see ChatGptModelInfo). */
    var chatGptModelsJson: String get() = str("chatgpt_models_json", ""); set(v) = put("chatgpt_models_json", v)
    /** The reasoning level that the user chose for one model, or null for the model default. */
    fun chatGptEffort(model: String): String? = sp.getString("chatgpt_effort_$model", null)
    fun setChatGptEffort(model: String, effort: String) = put("chatgpt_effort_$model", effort)
    val chatGptModels: List<ChatGptModelInfo> get() = ChatGptModelInfo.listFromJson(chatGptModelsJson)
    /** The reasoning level to send: the user's choice if supported, else fastest (`none`/`minimal`/`low`) for Skydive-like speed. */
    fun chatGptEffectiveEffort(model: String): String {
        val info = chatGptModels.firstOrNull { it.id == model }
        val allowed = info?.efforts?.ifEmpty { null } ?: ChatGptModelInfo.STANDARD_EFFORTS
        val chosen = chatGptEffort(model)
        if (chosen != null && chosen in allowed) return chosen
        for (fast in listOf("none", "minimal", "low")) {
            if (fast in allowed) return fast
        }
        return when {
            info?.defaultEffort != null && info.defaultEffort in allowed -> info.defaultEffort
            else -> allowed.first()
        }
    }
    var chatGptModelsCache: String get() = str("chatgpt_models_cache", ""); set(v) = put("chatgpt_models_cache", v)
    var deepseekModel: String get() = str("deepseek_model", "deepseek-flash"); set(v) = put("deepseek_model", v)
    var openrouterModel: String get() = str("openrouter_model", OpenRouterCatalog.DEFAULT_MODEL); set(v) = put("openrouter_model", v)
    var openrouterBackupModel: String get() = str("openrouter_backup_model", ""); set(v) = put("openrouter_backup_model", v)
    var openrouterModelsJson: String get() = str("openrouter_models_json", ""); set(v) = put("openrouter_models_json", v)
    val openrouterModels: List<OpenRouterModelInfo>
        get() = OpenRouterModelInfo.listFromJson(openrouterModelsJson).ifEmpty { OpenRouterCatalog.curated }
    /** Adaptive reasoning mode for turn-based planners (OpenRouter, DeepSeek, Gemini Flash, ChatGPT): "auto" | "off" | "low". */
    /** What a new request does while a task runs: "steer" (change the task) or "queue" (wait for its end). */
    var whileBusy: String get() = str("while_busy", "steer"); set(v) = put("while_busy", v)
    var thinkingMode: String get() = str("thinking_mode", "auto"); set(v) = put("thinking_mode", v)
    var claudeModel: String get() = str("claude_model", "sonnet"); set(v) = put("claude_model", v)
    var claudeEffort: String get() = str("claude_effort", "low"); set(v) = put("claude_effort", v)
    var bridgeUrl: String get() = str("bridge_url", "http://127.0.0.1:8765"); set(v) = put("bridge_url", v)

    // ---- App UI Language ----
    // "en" (English, default) | "ar" (Arabic)
    var appLanguage: String
        get() = Strings.normalize(sp.getString("app_language", null) ?: Strings.deviceDefault())
        set(v) = put("app_language", Strings.normalize(v))

    // ---- Speaking & Voice UX ----
    // "live" (default — Skydive Hands-Free across all providers) | "smart" (Tap/Hold PTT + follow-up) | "wake" | "type"
    var micMode: String
        get() = sp.getString("mic_mode", null) ?: "live"
        set(v) = put("mic_mode", v)
    var followUpSeconds: Int get() = int("follow_up_sec", 20); set(v) = put("follow_up_sec", v.coerceIn(0, 60))
    var volumePtt: Boolean get() = bool("volume_ptt", true); set(v) = put("volume_ptt", v)
    var languages: String get() = str("languages", "en-US,ar-JO"); set(v) = put("languages", v)
    /** Strict spoken/audio-input & reply language mode: "en" (default, "auto" on an Arabic phone), or any preset/custom BCP-47 code. */
    var languageMode: String
        get() = VoiceLanguages.normalize(sp.getString("language_mode", null) ?: if (Strings.deviceDefault() == Strings.LANG_AR) "auto" else null)
        set(v) = put("language_mode", VoiceLanguages.normalize(v))
    val language get() = languageList.first()
    val languageList get() = languages.split(',').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("en-US", "ar-JO") }
    var onDeviceSpeech: Boolean get() = bool("on_device_speech", true); set(v) = put("on_device_speech", v)
    /** Android 13+ hardware AEC pipe for SpeechRecognizer so voice works while videos/TTS play out loud. */
    var nativeAecEnabled: Boolean get() = bool("native_aec_enabled", true); set(v) = put("native_aec_enabled", v)
    /** Speech-to-text: "gemini" (Arabic + English; falls back to Android with no key or no network) | "android". */
    var sttEngine: String get() = str("stt_engine", "gemini"); set(v) = put("stt_engine", v)
    var sttModel: String get() = str("stt_model", "gemini-transcribe-live-1"); set(v) = put("stt_model", v)
    /** Silence that ends an utterance, in milliseconds. Used by the Gemini speech-to-text. */
    var pauseMs: Int get() = int("pause_ms", 800); set(v) = put("pause_ms", v.coerceIn(400, 5000))

    /** Optional custom wake phrase; empty or "Hey Jarvis" uses the bundled offline ONNX model. */
    var customWakeWord: String
        get() = str("custom_wake_word", "").trim()
        set(v) = put("custom_wake_word", v.trim().take(60))
    val effectiveWakeWord: String get() = WakeWordMatcher.effectivePhrase(customWakeWord)
    val usesCustomWakeWord: Boolean get() = WakeWordMatcher.isCustom(customWakeWord)

    // ---- Natural Voice Output (TTS) & Output Display ----
    // "off" (quiet, text card only) | "gemini_tts" (free Gemini neural Arabic+English) | "system" (Android / Sherpa-ONNX engine)
    var ttsMode: String get() = str("tts_mode", if (bool("speak_replies", false)) "system" else "off"); set(v) {
        put("tts_mode", v)
        put("speak_replies", v != "off")
    }
    var speakReplies: Boolean get() = ttsMode != "off"; set(v) {
        if (!v) ttsMode = "off" else if (ttsMode == "off") ttsMode = if (geminiKey != null) "gemini_tts" else "system"
    }
    /** Optional explicit Android TTS engine package (e.g. Sherpa-ONNX Jordanian ar_JO-kareem engine). */
    var ttsEnginePkg: String get() = str("tts_engine_pkg", ""); set(v) = put("tts_engine_pkg", v)
    /** Master switch to silence all automatic AI voice output (TTS, cues, and Live AI audio). */
    var muteAiVoice: Boolean get() = bool("mute_ai_voice", false); set(v) = put("mute_ai_voice", v)
    /** How assistant answers are displayed: "bubble" (default) | "notification" | "both" | "none". */
    var outputDisplay: String
        get() = OutputDisplay.normalize(sp.getString("output_display", OutputDisplay.BUBBLE))
        set(v) = put("output_display", OutputDisplay.normalize(v))
    /** Experimental: persist short-term conversation context locally for 24 hours across sessions (default OFF). */
    var memory24hEnabled: Boolean get() = bool("memory_24h_enabled", false); set(v) = put("memory_24h_enabled", v)

    // ---- Vision & Capabilities ----
    /** auto (smart 960px + SoM when tree is sparse/stuck), always, or never. */
    var screenshots: String get() = str("screenshots_mode", "auto"); set(v) = put("screenshots_mode", v)
    var setOfMarks: Boolean get() = bool("set_of_marks", true); set(v) = put("set_of_marks", v)
    var phoneBrainEnabled: Boolean get() = bool("phone_brain", true); set(v) = put("phone_brain", v)
    var teleportEnabled: Boolean get() = bool("teleport", true); set(v) = put("teleport", v)
    var macroReplayEnabled: Boolean get() = bool("macro_replay", true); set(v) = put("macro_replay", v)
    var fastScreenCapture: Boolean get() = bool("fast_screen_capture", false); set(v) = put("fast_screen_capture", v)
    /** Ends a Skydive session after 2 minutes with no use. */
    var quietAutoEnd: Boolean get() = bool("quiet_auto_end", true); set(v) = put("quiet_auto_end", v)
    /** When true, skip all Yes/No confirmation dialogs and execute user commands directly. */
    var yoloMode: Boolean get() = bool("yolo_mode", false); set(v) = put("yolo_mode", v)

    /** Wall-clock time until which a session auto-resumes after vivo pauses Accessibility in Settings. */
    var resumeUntil: Long get() = long("resume_until", 0L); set(v) = put("resume_until", v)
    var verifiedTapMs: Long get() = sp.getLong("verified_tap_ms", -1L); set(v) = put("verified_tap_ms", v)
    /** The step of the restricted-settings guide: 0 tap the grey switch, 1 allow in App info, 2 turn on the switch. */
    var restrictedStage: Int get() = sp.getInt("restricted_stage", 0); set(v) { sp.edit().putInt("restricted_stage", v).apply() }
    var tapChecked: Boolean get() = bool("tap_checked", false); set(v) = put("tap_checked", v)
    var finishedPractice: Boolean get() = bool("finished_practice", false); set(v) = put("finished_practice", v)
    var screenshotConsent: Boolean get() = bool("screenshot_consent", false); set(v) = put("screenshot_consent", v)
    var dismissedShortcutTip: Boolean get() = bool("dismissed_shortcut_tip", false); set(v) = put("dismissed_shortcut_tip", v)
    var dismissedBatteryTip: Boolean get() = bool("dismissed_battery_tip", false); set(v) = put("dismissed_battery_tip", v)
    var dismissedFollowBanner: Boolean get() = bool("dismissed_follow_banner", false); set(v) = put("dismissed_follow_banner", v)
    var updateCheckedAt: Long get() = long("update_checked_at", 0L); set(v) = put("update_checked_at", v)
    var latestVersion: String get() = str("latest_version", ""); set(v) = put("latest_version", v)
    /** The version that the user chose to install later. */
    var laterVersion: String get() = str("later_version", ""); set(v) = put("later_version", v)
    /** The time when the setup sent the user to the Accessibility settings. 0 = not waiting. */
    var accessSetupAt: Long
        get() = sp.getLong("access_setup_at", 0L)
        set(v) { sp.edit().putLong("access_setup_at", v).apply() }

    // ---- Official ChatGPT Sign-In (SIWC) Registration Metadata ----
    var chatGptHostId: String
        get() = sp.getString("cg_host", null) ?: "urn:uuid:${UUID.randomUUID()}".also { put("cg_host", it) }
        set(v) = put("cg_host", v)
    var chatGptClientId: String? get() = sp.getString("cg_client", null); set(v) = setOrRemove("cg_client", v)
    var chatGptPendingClient: String? get() = sp.getString("cg_pending_client", null); set(v) = setOrRemove("cg_pending_client", v)
    var chatGptSubjectHash: String? get() = sp.getString("cg_subject", null); set(v) = setOrRemove("cg_subject", v)
    var chatGptExpiresAt: Long get() = long("cg_exp", 0L); set(v) = put("cg_exp", v)
    val chatGptSignedIn: Boolean get() = !chatGptAccessToken.isNullOrBlank() && !chatGptClientId.isNullOrBlank()

    // ---- Skydive (ChatGPT Realtime WebRTC) Metadata ----
    var skydiveAccountId: String? get() = sp.getString("sd_acct", null); set(v) = setOrRemove("sd_acct", v)
    var skydiveExpiresAt: Long get() = long("sd_exp", 0L); set(v) = put("sd_exp", v)
    val skydiveSignedIn: Boolean get() = !skydiveAccessToken.isNullOrBlank()

    val hasActiveCredentials: Boolean
        get() = when (provider) {
            "skydive" -> skydiveSignedIn
            "gemini_live", "gemini_flash" -> !geminiKey.isNullOrBlank()
            "openai_realtime" -> !openaiKey.isNullOrBlank()
            "openrouter" -> !openrouterKey.isNullOrBlank()
            "chatgpt" -> chatGptSignedIn
            "deepseek" -> !deepseekKey.isNullOrBlank()
            "claude" -> bridgeUrl.isNotBlank()
            else -> true
        }

    fun hasCredentialsFor(providerId: String): Boolean = when (providerId) {
        "skydive" -> skydiveSignedIn
        "gemini_live", "gemini_flash" -> !geminiKey.isNullOrBlank()
        "openai_realtime" -> !openaiKey.isNullOrBlank()
        "openrouter" -> !openrouterKey.isNullOrBlank()
        "chatgpt" -> chatGptSignedIn
        "deepseek" -> !deepseekKey.isNullOrBlank()
        "claude" -> bridgeUrl.isNotBlank()
        else -> false
    }

    // ---- Encrypted Secrets (Android Keystore AES-GCM) ----
    var deepseekKey: String?
        get() = getSecret("dsk") ?: BuildConfig.SEED_DEEPSEEK_KEY.takeIf { it.isNotBlank() }?.also { setSecret("dsk", it) }
        set(v) = setSecret("dsk", v)
    var geminiKey: String?
        get() = getSecret("gmk") ?: BuildConfig.SEED_GEMINI_KEY.takeIf { it.isNotBlank() }?.also { setSecret("gmk", it) }
        set(v) = setSecret("gmk", v)
    var openaiKey: String? get() = getSecret("oak"); set(v) = setSecret("oak", v)
    var openrouterKey: String? get() = getSecret("ork"); set(v) = setSecret("ork", v)
    var chatGptAccessToken: String? get() = getSecret("cg_at"); set(v) = setSecret("cg_at", v)
    var chatGptRefreshToken: String? get() = getSecret("cg_rt"); set(v) = setSecret("cg_rt", v)
    var skydiveAccessToken: String? get() = getSecret("sd_at"); set(v) = setSecret("sd_at", v)
    var skydiveRefreshToken: String? get() = getSecret("sd_rt"); set(v) = setSecret("sd_rt", v)

    fun clearChatGptTokens() {
        chatGptAccessToken = null
        chatGptRefreshToken = null
        chatGptExpiresAt = 0L
    }

    fun clearSkydiveTokens() {
        skydiveAccessToken = null
        skydiveRefreshToken = null
        skydiveAccountId = null
        skydiveExpiresAt = 0L
    }

    private fun setOrRemove(name: String, v: String?) {
        if (v.isNullOrBlank()) sp.edit().remove(name).apply() else sp.edit().putString(name, v).apply()
    }

    private fun getSecret(name: String): String? =
        sp.getString(name, null)?.let { runCatching { decrypt(it) }.getOrNull() }

    private fun setSecret(name: String, v: String?) {
        if (v.isNullOrBlank()) sp.edit().remove(name).apply()
        else sp.edit().putString(name, encrypt(v.trim())).apply()
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    private fun encrypt(text: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    private fun decrypt(data: String): String {
        val bytes = Base64.decode(data, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        return String(cipher.doFinal(bytes, 12, bytes.size - 12))
    }

    private companion object { const val ALIAS = "phonedive.secrets" }
}
