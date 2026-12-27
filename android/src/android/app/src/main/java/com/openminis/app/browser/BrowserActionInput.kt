package com.openminis.app.browser

import com.openminis.app.util.StrictJsonValues
import org.json.JSONArray
import org.json.JSONObject

/**
 * Parsed input for a browser_use tool call, mirroring iOS BrowserActionInput.
 */
data class BrowserActionInput(
    val action: BrowserAction,
    val url: String? = null,
    val selector: String? = null,
    val text: String? = null,
    val coordinateX: Int? = null,
    val coordinateY: Int? = null,
    val direction: ScrollDirection? = null,
    val amount: Int? = null,
    val script: String? = null,
    val userAgent: UserAgentProfile? = null,
    val maxDepth: Int? = null,
    val tabId: Int? = null,
    /** Viewport width override (set_viewport action). */
    val viewportWidth: Int? = null,
    /** Viewport height override (set_viewport action). */
    val viewportHeight: Int? = null,
    /** When true on set_viewport, drop the session-level viewport override. */
    val reset: Boolean = false,
    /** Cookie-name / scroll_and_collect keyword filter. */
    val keywords: List<String>? = null,
    /** Fuzzy-match cookie names for get_cookies (exact matching is the default). */
    val fuzzy: Boolean = false,
    /** Item selector for scroll_and_collect (each matching element is captured). */
    val itemSelector: String? = null,
    /** Scroll iterations for scroll_and_collect. */
    val scrollCount: Int? = null,
    /** Milliseconds to wait (wait_for_dom_stable). */
    val timeoutMs: Int? = null,
    /** When true on screenshot, stretch viewport to full document.scrollHeight before capture. */
    val fullPage: Boolean = false,
    /**
     * Cookies to write (set_cookies). Each entry has keys name + value
     * (required) and optional domain, path, secure, http_only, expires
     * (Unix seconds). Values are loosely typed (String / Boolean / Number).
     */
    val cookies: List<Map<String, Any?>>? = null,
) {
    companion object {
        // Marker repair is intentionally limited to the browser action enum;
        // values in all other fields are parsed strictly without marker repair.
        private val malformedActionValuePrefix = Regex("^<value#[0-9a-fA-F]+>")

        fun parse(json: String): BrowserActionInput? {
            return try {
                val obj = JSONObject(json)
                val action = parseAction(obj.optString("action", "")) ?: return null

                BrowserActionInput(
                    action = action,
                    url = obj.optString("url").ifEmpty { null },
                    selector = obj.optString("selector").ifEmpty { null },
                    text = obj.optString("text").ifEmpty { null },
                    coordinateX = StrictJsonValues.optionalInt(obj, "coordinate_x"),
                    coordinateY = StrictJsonValues.optionalInt(obj, "coordinate_y"),
                    direction = obj.optString("direction").ifEmpty { null }?.let { ScrollDirection.fromString(it) },
                    amount = StrictJsonValues.optionalInt(obj, "amount"),
                    script = obj.optString("script").ifEmpty { null },
                    userAgent = obj.optString("user_agent").ifEmpty { null }?.let { UserAgentProfile.fromString(it) },
                    maxDepth = StrictJsonValues.optionalInt(obj, "max_depth"),
                    tabId = StrictJsonValues.optionalInt(obj, "tab_id"),
                    viewportWidth = StrictJsonValues.optionalInt(obj, "viewport_width"),
                    viewportHeight = StrictJsonValues.optionalInt(obj, "viewport_height"),
                    reset = StrictJsonValues.optionalBoolean(obj, "reset") ?: false,
                    keywords = obj.optJSONArray("keywords")?.let { arr ->
                        (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
                            .takeIf { it.isNotEmpty() }
                    },
                    fuzzy = StrictJsonValues.optionalBoolean(obj, "fuzzy") ?: false,
                    itemSelector = obj.optString("item_selector").ifEmpty { null },
                    scrollCount = StrictJsonValues.optionalInt(obj, "scroll_count"),
                    timeoutMs = StrictJsonValues.optionalInt(obj, "timeout"),
                    fullPage = StrictJsonValues.optionalBoolean(obj, "full_page") ?: false,
                    cookies = parseCookies(obj),
                )
            } catch (_: Exception) {
                null
            }
        }

        /**
         * Some model/tool transports can prefix an enum value with a token marker
         * and escaped-newline artefacts (for example, `<value#6dd60f6a>nnavigate`).
         * Repair only that exact marker form and only when the remaining suffix is
         * one of the known browser actions; unknown values must remain rejected.
         */
        private fun parseAction(raw: String): BrowserAction? {
            val direct = raw.trim()
            BrowserAction.fromString(direct)?.let { return it }

            val withoutMarker = malformedActionValuePrefix.replaceFirst(direct, "")
            if (withoutMarker == direct) return null

            val candidate = withoutMarker.trimStart()
            BrowserAction.fromString(candidate)?.let { return it }

            return BrowserAction.allValues.asSequence()
                .mapNotNull { value ->
                    if (!candidate.endsWith(value)) return@mapNotNull null
                    val prefix = candidate.removeSuffix(value)
                    if (prefix.isNotEmpty() && prefix.all { it == 'n' || it == '\n' || it == '\r' }) {
                        BrowserAction.fromString(value)
                    } else {
                        null
                    }
                }
                .firstOrNull()
        }

        /**
         * `cookies` may arrive either as a real JSON array or — because the tool
         * schema can only type it as a string — as a JSON-encoded STRING like
         * `"[{\"name\":...}]"`. Accept both so a schema-faithful model (which
         * emits the string form) isn't silently dropped to empty. Returns null
         * when absent / unparseable / empty.
         */
        private fun parseCookies(obj: JSONObject): List<Map<String, Any?>>? {
            val arr: JSONArray? = obj.optJSONArray("cookies")
                ?: obj.optString("cookies").takeIf { it.isNotBlank() }
                    ?.let { runCatching { JSONArray(it) }.getOrNull() }
            arr ?: return null
            return (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { co ->
                    co.keys().asSequence().associateWith { k -> co.get(k) }
                }
            }.takeIf { it.isNotEmpty() }
        }
    }
}
