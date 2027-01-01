package app.phonedive

/** Decides if an action from Skydive may run. Each function returns null, or a short reason for the log. */
object SkydiveGate {
    const val MAX_FRAME_AGE_SEC = 3.0
    const val MAX_COMMAND_AGE_SEC = 5.0

    /** The model must have seen the current screen before it acts on it. */
    fun timing(checking: Boolean, sameView: Boolean, afterFence: Boolean, movedSince: Boolean, frameAgeSec: Double, commandAgeSec: Double): String? = when {
        checking -> "safety check is running"
        !sameView || !afterFence -> "the screen changed after the model looked"
        movedSince -> "the page scrolled after the model looked"
        frameAgeSec >= MAX_FRAME_AGE_SEC -> "no recent picture of the screen"
        commandAgeSec >= MAX_COMMAND_AGE_SEC -> "the action is too old"
        else -> null
    }

    /**
     * After a scroll, an older plan points at the wrong place. After a drawn line nothing moved,
     * so the other lines of the same drawing may follow. A tap may not.
     */
    fun plannedBeforeMove(arrival: Double, movedAt: Double, movedByDrag: Boolean, type: String): Boolean =
        arrival < movedAt && type != "computer.scroll" && !(movedByDrag && type in strokeParts)

    private val strokeParts = setOf("computer.move", "computer.drag", "computer.release")

    /**
     * The model may not tap or type in PhoneDive itself, because it could change the owner's settings.
     * [leaves] is true for actions that only go to another place: open an app, Home, recent apps.
     */
    fun target(app: String?, own: String, leaves: Boolean): String? = when {
        leaves -> null
        app == null -> "no app is in front"
        app == own -> "PhoneDive itself is in front"
        app == "com.android.systemui" -> "a system window is in front"
        else -> null
    }
}

/**
 * Android 15 and later paint a whole app black in a screen share while it shows a field that looks private,
 * for example the color code box in Sketchbook. Android shows its message only once per app and share,
 * so later cases are found in the picture.
 */
object HiddenScreen {
    /** Android's message and the PhoneDive button cover about 6% of the measured part. */
    const val BLACK_SHARE = 0.90
    private const val BLACK_LUMA = 18

    /** [luma] is the Y plane of an I420 picture, where 16 is black. */
    fun blackShare(luma: java.nio.ByteBuffer, stride: Int, width: Int, height: Int): Double {
        if (width <= 0 || height <= 0) return 0.0
        var black = 0
        for (y in 0 until height) for (x in 0 until width) {
            if ((luma.get(y * stride + x).toInt() and 0xFF) <= BLACK_LUMA) black++
        }
        return black.toDouble() / (width * height)
    }

    /** Going back is right only for a panel that the model opened in the same app, and never on a password screen. */
    fun shouldGoBack(before: String?, now: String?, hasPassword: Boolean): Boolean =
        now != null && before == now && !hasPassword
}
