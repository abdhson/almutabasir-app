package io.github.nanomuse.cloud

/** Routing policy for nanoMuse Cloud and independent model providers. */
internal object RelayRequestPolicy {
    @Volatile
    internal var testAuthBaseOverride: String? = null

    private val modelEndpointPrefixes = listOf(
        "/v1/models",
        "/v1/chat/completions",
        "/v1/completions",
        "/v1/responses",
        "/v1/embeddings",
        "/v1/images",
        "/v1/videos",
        "/v1/video",
        "/v1/audio",
        "/v1/realtime",
    )

    // Conversation history, turn records, and blobs remain local-only.
    private val localConversationOnlyPrefixes = listOf("/v1/sync", "/v1/turns", "/v1/blobs")

    fun isModelEndpoint(path: String): Boolean {
        val normalized = normalize(path)
        return modelEndpointPrefixes.any { normalized == it || normalized.startsWith("$it/") }
    }

    /** Every enabled first-party route uses the original official Cloud host. */
    fun baseFor(path: String): String? {
        val normalized = normalize(path)
        if (localConversationOnlyPrefixes.any { normalized == it || normalized.startsWith("$it/") }) return null
        return testAuthBaseOverride ?: NanoMuseCloud.DEFAULT_BASE
    }

    private fun normalize(path: String): String = path.substringBefore('?').trimEnd('/').lowercase()
}
