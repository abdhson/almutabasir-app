package io.github.nanomuse.cloud

/** Routing policy for the auth-only VPS and the app's independent model providers. */
internal object RelayRequestPolicy {
    const val VPS_AUTH_BASE = "https://almutabasir.duckdns.org"

    @Volatile
    internal var testAuthBaseOverride: String? = null

    private val loginEndpoints = setOf(
        "/v1/auth/code",
        "/v1/auth/verify",
        "/v1/auth/login",
    )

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
        "/v1/turns",
    )

    private val vpsAccountPrefixes = listOf("/v1/me", "/v1/auth")

    fun isModelEndpoint(path: String): Boolean {
        val normalized = path.substringBefore('?').trimEnd('/').lowercase()
        return modelEndpointPrefixes.any { normalized == it || normalized.startsWith("$it/") }
    }

    /**
     * Login entry points always use the VPS. While a VPS auth session is active, only auth and
     * account paths are allowed; model, hub, estimate, and unknown routes fail closed.
     * Legacy sessions continue to use their selected relay.
     */
    fun baseFor(path: String, hasVpsAuthSession: Boolean, legacyBase: String): String? {
        val normalized = path.substringBefore('?').trimEnd('/').lowercase()
        val authBase = testAuthBaseOverride ?: VPS_AUTH_BASE
        if (normalized in loginEndpoints) return authBase
        if (hasVpsAuthSession) {
            val allowed = vpsAccountPrefixes.any { normalized == it || normalized.startsWith("$it/") }
            return if (allowed && !isModelEndpoint(normalized)) authBase else null
        }
        return legacyBase
    }

    /** A saved VPS address is never reused as an inference base by image/media selection code. */
    fun inferenceBase(savedBase: String?, defaultBase: String): String {
        val normalized = savedBase?.trim()?.trimEnd('/')
        return if (normalized.isNullOrBlank() || isVpsBase(normalized)) {
            defaultBase
        } else {
            normalized
        }
    }

    fun isVpsBase(url: String): Boolean {
        val normalized = url.trim().trimEnd('/').removeSuffix("/v1")
        return normalized.equals(VPS_AUTH_BASE, ignoreCase = true)
    }
}
