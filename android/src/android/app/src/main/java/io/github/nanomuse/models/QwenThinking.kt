package io.github.nanomuse.models

import org.json.JSONObject
import java.util.Locale

/** Explicit OFF for verified hybrid models that otherwise default to thinking. */
object QwenThinking {
    // https://help.aliyun.com/zh/model-studio/deep-thinking documents the switch.
    // https://help.aliyun.com/zh/model-studio/qwen3-8-max lists the snapshot and its alias.
    // Keep exact IDs: other Qwen variants only support thinking and cannot accept false.
    private val hybridMaxModels = setOf(
        "qwen3.8-max",
        "qwen3.8-max-0902",
        "qwen3.8-max-2026-09-02",
    )

    private fun isOmniFlash(modelId: String): Boolean =
        modelId.lowercase(Locale.ROOT).substringBefore(':') == "qwen/qwen3.8-omni-flash"

    fun applyOff(modelId: String, body: JSONObject) {
        val normalized = modelId.lowercase(Locale.ROOT)
        if (normalized !in hybridMaxModels && !isOmniFlash(modelId)) return
        body.put("enable_thinking", false)
        val extra = body.optJSONObject("extra_body") ?: JSONObject()
        extra.put("enable_thinking", false)
        body.put("extra_body", extra)
    }
}
