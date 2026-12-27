package com.openminis.app.ui.chat

/** Display-only cleanup for tool cards; execution and persisted tool output stay unchanged. */
internal object ToolDetailPresentation {
    private val valueTag = Regex("""</?value#[0-9a-fA-F]+>""")

    fun sanitizeTitle(title: String): String = valueTag.replace(title, "").trim()

    fun visibleOutput(output: String): String =
        output.removePrefix(ModelSupervisor.SUPERVISOR_BLOCK_PREFIX)

    fun clampIndex(index: Int, itemCount: Int): Int =
        if (itemCount <= 0) 0 else index.coerceIn(0, itemCount - 1)
}
