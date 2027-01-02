package app.phonedive

/**
 * Manual-only Gemini key import bridge.
 *
 * Direct Control keeps its own encrypted key/provider store (see Prefs).
 * The ALMUTABASIR chat Gemini key is NEVER copied automatically. When the
 * user explicitly taps «استيراد مفتاح Gemini من شات المتبصر» inside Direct
 * Control, the host app's unified accessibility service (which registers
 * itself here) performs the one-time copy into this isolated store.
 * Keys are never logged.
 */
object DirectControlKeyImport {

    @Volatile
    var hostImporter: (() -> Boolean)? = null

    /** Manual import only. Returns true when a key was imported. */
    fun importGeminiKeyFromChatManually(): Boolean =
        runCatching { hostImporter?.invoke() ?: false }.getOrDefault(false)
}
