package app.phonedive

/**
 * Controls how PhoneDive displays assistant answers (Issue #2 items 1 & 4):
 * - [BUBBLE]: Floating movable speech card (default)
 * - [NOTIFICATION]: System notification only (no floating speech card)
 * - [BOTH]: Both floating speech card and system notification
 * - [NONE]: Completely hide floating speech card and reply notifications
 */
object OutputDisplay {
    const val BUBBLE = "bubble"
    const val NOTIFICATION = "notification"
    const val BOTH = "both"
    const val NONE = "none"

    val ALL = listOf(BUBBLE, NOTIFICATION, BOTH, NONE)

    fun normalize(raw: String?): String = when (raw?.trim()?.lowercase()) {
        NOTIFICATION -> NOTIFICATION
        BOTH -> BOTH
        NONE, "off" -> NONE
        else -> BUBBLE
    }

    fun showsBubble(mode: String): Boolean {
        val m = normalize(mode)
        return m == BUBBLE || m == BOTH
    }

    fun showsNotification(mode: String): Boolean {
        val m = normalize(mode)
        return m == NOTIFICATION || m == BOTH
    }

    fun isSilentUi(mode: String): Boolean = normalize(mode) == NONE
}
