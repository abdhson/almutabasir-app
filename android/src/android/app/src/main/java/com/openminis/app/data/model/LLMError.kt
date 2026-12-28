package com.openminis.app.data.model

enum class RequestDelivery { DEFINITELY_NOT_SENT, UNKNOWN }

sealed class LLMError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class InvalidApiKey(val detail: String = "") : LLMError(if (detail.isBlank()) "Invalid API key" else "Invalid API key: $detail")
    class NetworkError(
        cause: Throwable,
        val delivery: RequestDelivery = classifyDelivery(cause),
    ) : LLMError("Network error: ${cause.message}", cause)
    class ProviderError(val detail: String) : LLMError("Provider error: $detail")
    class DecodingError(cause: Throwable) : LLMError("Decoding error: ${cause.message}", cause)
    class RateLimited(
        val retryAfterS: Int? = null,
        val isPermanentQuota: Boolean = false,
    ) : LLMError("Rate limited — please try again later")
    class TransientError(
        val detail: String,
        val retryAfterS: Int? = null,
    ) : LLMError("Transient error: $detail")
    class Cancelled : LLMError("Request was cancelled")
    /** The provider call exceeded its deadline after it may have been sent. */
    class AmbiguousTimeout(cause: Throwable? = null) : LLMError("Provider request timed out after dispatch", cause)
    class Unknown(cause: Throwable?) : LLMError("Unknown error: ${cause?.message}", cause)

    /** Pure connectivity failure — the request didn't land at all. */
    val isNetworkError: Boolean get() = this is NetworkError

    /** Team runs retry network failures only when the transport proves no request was sent. */
    val isSafeToRetryTeamRun: Boolean get() = when (this) {
        is NetworkError -> delivery == RequestDelivery.DEFINITELY_NOT_SENT
        is TransientError -> true
        is RateLimited -> !isPermanentQuota
        else -> false
    }

    /** Worth retrying on the same provider (bounded backoff). */
    val isRetryable: Boolean get() = this is NetworkError || this is TransientError || (this is RateLimited && !isPermanentQuota)

    /** Should immediately fall back to the next model in the group — same model won't help. */
    val isFallbackable: Boolean get() = this is RateLimited || this is InvalidApiKey || this is ProviderError

    /** Short user-facing reason shown when a fallback engages. */
    val fallbackReason: String
        get() = when (this) {
            is RateLimited -> "Rate limited"
            is InvalidApiKey -> "Invalid API key"
            is ProviderError -> "Provider error"
            is TransientError -> "Transient error"
            is NetworkError -> "Network error"
            is DecodingError -> "Decoding error"
            is Cancelled -> "Cancelled"
            is AmbiguousTimeout -> "Ambiguous timeout"
            is Unknown -> "Unknown error"
        }

    companion object {
        private fun classifyDelivery(cause: Throwable): RequestDelivery {
            var current: Throwable? = cause
            while (current != null) {
                if (current is java.net.UnknownHostException ||
                    current is java.net.ConnectException ||
                    current is java.net.NoRouteToHostException ||
                    current is java.nio.channels.UnresolvedAddressException
                ) return RequestDelivery.DEFINITELY_NOT_SENT
                current = current.cause
            }
            return RequestDelivery.UNKNOWN
        }
    }
}
