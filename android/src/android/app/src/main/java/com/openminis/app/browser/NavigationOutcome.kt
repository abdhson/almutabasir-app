package com.openminis.app.browser

/** Terminal outcome of a top-level WebView navigation. */
internal data class NavigationOutcome(
    val failureReason: String? = null,
    val httpStatus: Int? = null,
    val httpReasonPhrase: String? = null,
)

/** Converts navigation completion into the externally reported browser action result. */
internal fun navigationActionResult(
    metadata: String,
    outcome: NavigationOutcome,
): BrowserActionResult {
    if (outcome.failureReason == null && outcome.httpStatus == null) {
        return BrowserActionResult(text = metadata)
    }

    val detail = if (outcome.httpStatus != null) {
        buildString {
            append("HTTP ")
            append(outcome.httpStatus)
            outcome.httpReasonPhrase
                ?.takeIf(String::isNotBlank)
                ?.let { append(" ").append(it) }
            outcome.failureReason
                ?.takeIf(String::isNotBlank)
                ?.let { append(" (").append(it).append(")") }
        }
    } else {
        outcome.failureReason ?: "Navigation failed"
    }
    return BrowserActionResult.error("Navigation failed: $detail")
}
