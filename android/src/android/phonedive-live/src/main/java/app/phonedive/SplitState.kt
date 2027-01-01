package app.phonedive

/** Pure, JVM-testable window snapshot used for Android split-screen / multi-window detection. */
data class WindowBox(
    val kind: Kind,
    val pkg: String,
    val app: String = pkg,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    enum class Kind { APP, DIVIDER, OTHER }

    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val area: Long get() = width.toLong() * height.toLong()
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2

    fun contains(x: Int, y: Int): Boolean = x in left..right && y in top..bottom
}

/**
 * Detects Android split-screen layouts across OEMs (divider-based like Pixel/Samsung and
 * dual-pane OEMs like Vivo/Xiaomi) while ignoring floating PiP windows, dialogs, and IMEs.
 */
object SplitState {
    private const val MIN_SHARE = 0.20
    private const val MAX_SHARE = 0.85

    /** Returns the split panes ordered top-to-bottom / left-to-right, or empty when not split. */
    fun panes(windows: List<WindowBox>, screenW: Int, screenH: Int): List<WindowBox> {
        val screen = screenW.toLong() * screenH.toLong()
        if (screen <= 0L) return emptyList()
        val apps = windows.filter { it.kind == WindowBox.Kind.APP && it.pkg.isNotEmpty() }
        val parts = apps
            .filter { it.area >= screen * MIN_SHARE && it.area <= screen * MAX_SHARE }
            .distinctBy { it.pkg }
        val hasDivider = windows.any { it.kind == WindowBox.Kind.DIVIDER }
        return if (parts.size >= 2 || (hasDivider && parts.isNotEmpty())) {
            parts.sortedWith(compareBy<WindowBox> { it.top }.thenBy { it.left })
        } else {
            emptyList()
        }
    }

    fun isSplit(windows: List<WindowBox>, screenW: Int, screenH: Int): Boolean =
        panes(windows, screenW, screenH).isNotEmpty()

    /** Human-readable pane label ("top"/"bottom" or "left"/"right") for each pane in a 2-pane split. */
    fun positionLabel(paneIndex: Int, panes: List<WindowBox>): String {
        if (panes.size < 2) return "pane${paneIndex + 1}"
        val a = panes[0]
        val b = panes[1]
        val horizontal = kotlin.math.abs(b.centerX - a.centerX) > kotlin.math.abs(b.centerY - a.centerY)
        return when {
            horizontal && paneIndex == 0 -> "left"
            horizontal && paneIndex == 1 -> "right"
            !horizontal && paneIndex == 0 -> "top"
            !horizontal && paneIndex == 1 -> "bottom"
            else -> "pane${paneIndex + 1}"
        }
    }

    /** Formats a compact banner for prompts when split screen is active, or null when full-screen. */
    fun describe(panes: List<WindowBox>): String? {
        if (panes.isEmpty()) return null
        val summary = panes.mapIndexed { idx, w ->
            val pos = positionLabel(idx, panes)
            val label = w.app.ifBlank { w.pkg }
            "$pos=${label} (${w.pkg})"
        }.joinToString(" | ")
        return "Split screen active: $summary"
    }

    /** Returns the pane tag for a point (e.g. "top"/"bottom"/"left"/"right") when split screen is active. */
    fun paneTagForPoint(x: Int, y: Int, panes: List<WindowBox>): String? {
        if (panes.size < 2) return null
        val idx = panes.indexOfFirst { it.contains(x, y) }
        return if (idx >= 0) positionLabel(idx, panes) else null
    }
}
