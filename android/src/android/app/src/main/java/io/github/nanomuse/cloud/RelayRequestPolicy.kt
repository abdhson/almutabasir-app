package io.github.nanomuse.cloud

/** Routing policy for the self-hosted relay and the app's independent model providers. */
internal object RelayRequestPolicy {
    const val VPS_AUTH_BASE = "https://almutabasir.duckdns.org"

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

    private val localConversationOnlyPrefixes = listOf("/v1/sync", "/v1/turns", "/v1/blobs")

    fun isModelEndpoint(path: String): Boolean {
        val normalized = normalize(path)
        return modelEndpointPrefixes.any { normalized == it || normalized.startsWith("$it/") }
    }

    /** All first-party relay paths use the VPS; conversation-sync and record endpoints fail closed. */
    fun baseFor(path: String, hasVpsAuthSession: Boolean, legacyBase: String): String? {
        val normalized = normalize(path)
        if (localConversationOnlyPrefixes.any { normalized == it || normalized.startsWith("$it/") }) return null
        return testAuthBaseOverride ?: VPS_AUTH_BASE
    }

    /** Migrate legacy nanoMuse and saved VPS bases to the new VPS default. */
    fun inferenceBase(savedBase: String?, defaultBase: String): String {
        val normalized = savedBase?.trim()?.trimEnd('/')
        val bare = normalized?.removeSuffix("/v1")
        return if (normalized.isNullOrBlank() || isVpsBase(normalized) ||
            bare.equals("https://cloud.nanomuse.cn", ignoreCase = true)
        ) {
            defaultBase
        } else {
            normalized
        }
    }

    fun isVpsBase(url: String): Boolean {
        val normalized = url.trim().trimEnd('/').removeSuffix("/v1")
        return normalized.equals(VPS_AUTH_BASE, ignoreCase = true)
    }

    private fun normalize(path: String): String = path.substringBefore('?').trimEnd('/').lowercase()
}
