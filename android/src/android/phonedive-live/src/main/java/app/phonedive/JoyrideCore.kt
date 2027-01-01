package app.phonedive

import android.content.Context
import android.content.pm.PackageInstaller
import android.content.res.Resources
import android.os.Build
import android.text.InputType
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import org.webrtc.EglBase
import org.webrtc.EncodedImage
import org.webrtc.HardwareVideoEncoderFactory
import org.webrtc.RtpParameters
import org.webrtc.RtpSender
import org.webrtc.VideoCodecInfo
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoEncoder
import org.webrtc.VideoEncoderFactory
import org.webrtc.VideoFrame
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport

/**
 * Universal Android editor safety & navigation rules shared across all PhoneDive providers
 * (ported and generalized from `fundotinc/joyride` MIT).
 */
object EditorSecurity {
    private val camelBoundary = Regex("([a-z0-9])([A-Z])")
    private val passwordCue = Regex(
        """(?i)(?:^|[^a-z0-9])(?:password|passwd|pwd|passcode|passphrase|pin\s*code|enter\s+pin|secret|otp|cvv|cvc|security\s*code|verification\s*code)(?:$|[^a-z0-9])|كلمة\s*(?:المرور|السر)|الرقم\s*السري|رمز\s*(?:التحقق|المرور|سري)"""
    )
    private val pinToken = Regex("""(?i)(?:^|[^a-z0-9])pin(?:$|[^a-z0-9])""")

    /**
     * Unconditionally masked Android password InputType variations:
     * textPassword (0x81), textWebPassword (0xe1), numberPassword (0x12).
     */
    fun isMaskedPasswordInputType(inputType: Int): Boolean =
        when (inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)) {
            0x81, 0xe1, 0x12 -> true
            else -> false
        }

    /**
     * textVisiblePassword (0x91). Apps set this both for "Show password" toggles AND as an Android
     * idiom to disable keyboard autocorrect/suggestions on non-password inputs (e.g., hex color pickers,
     * SKU/voucher codes, search boxes).
     */
    fun isVisiblePasswordInputType(inputType: Int): Boolean =
        (inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)) == 0x91

    fun hasPasswordCue(vararg cues: CharSequence?): Boolean = cues.any { raw ->
        val s = raw?.toString()?.trim().orEmpty()
        if (s.isEmpty()) return@any false
        val expanded = camelBoundary.replace(s, "$1 $2")
        passwordCue.containsMatchIn(expanded) ||
            (pinToken.containsMatchIn(expanded) &&
                !expanded.contains("map", ignoreCase = true) &&
                !expanded.contains("drop", ignoreCase = true))
    }

    /**
     * Detects sensitive password InputTypes while avoiding false positives on visible non-password
     * fields (like hex color inputs) that set `TYPE_TEXT_VARIATION_VISIBLE_PASSWORD` (0x91) only
     * to disable keyboard suggestions/autocorrect.
     */
    fun isSensitiveInputType(inputType: Int, vararg fieldCues: CharSequence?): Boolean = when {
        isMaskedPasswordInputType(inputType) -> true
        isVisiblePasswordInputType(inputType) -> hasPasswordCue(*fieldCues)
        else -> false
    }

    /**
     * Resolves safe IME form navigation without ever accidentally triggering Send, Go, or Done.
     */
    fun safeNavigationAction(key: String, imeOptions: Int): Int? {
        val action = imeOptions and EditorInfo.IME_MASK_ACTION
        return when (key.lowercase()) {
            "tab" -> EditorInfo.IME_ACTION_NEXT.takeIf {
                action == it || (imeOptions and EditorInfo.IME_FLAG_NAVIGATE_NEXT) != 0
            }
            "enter", "return" -> action.takeIf {
                (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0 &&
                    (it == EditorInfo.IME_ACTION_NEXT || it == EditorInfo.IME_ACTION_PREVIOUS)
            }
            else -> null
        }
    }

    /**
     * Non-destructive splice into existing text at selection `[selStart, selEnd]`.
     * Returns `(newText, newCaretPos)` or `null` if selection bounds are invalid/unknown.
     */
    fun spliceText(existing: String, selStart: Int, selEnd: Int, insert: String): Pair<String, Int>? {
        val start = minOf(selStart, selEnd)
        val end = maxOf(selStart, selEnd)
        if (start < 0 || end > existing.length) return null
        val updated = existing.replaceRange(start, end, insert)
        return updated to (start + insert.length)
    }
}

/**
 * Active IME binding captured from `AccessibilityService.InputMethod.onStartInput` so
 * tree-less editors (WebViews, games, Flutter/Compose custom inputs) work safely across all providers.
 */
data class EditorBinding(
    val windowId: Int,
    val packageName: String,
    val inputType: Int,
    val fieldCues: String = "",
) {
    fun matches(
        activeWindowId: Int,
        editorPkg: String?,
        editorInputType: Int,
        editorFieldCues: CharSequence? = fieldCues,
    ): Boolean {
        val inputClass = editorInputType and InputType.TYPE_MASK_CLASS
        val allowedClass = inputClass == InputType.TYPE_CLASS_TEXT ||
            inputClass == InputType.TYPE_CLASS_NUMBER ||
            inputClass == InputType.TYPE_CLASS_PHONE ||
            inputClass == InputType.TYPE_CLASS_DATETIME
        return windowId == activeWindowId &&
            packageName.isNotBlank() &&
            packageName == editorPkg &&
            allowedClass &&
            !EditorSecurity.isSensitiveInputType(editorInputType, fieldCues, editorFieldCues)
    }
}

/**
 * Classifies `com.android.systemui` windows so safe navigation panels (Quick Settings,
 * Notification Shade, Volume Panel) remain controllable while System UI confirmation/permission
 * dialogs stay protected.
 */
object SystemUiPolicy {
    private val safePanelIds = listOf(
        "notification_stack_scroller",
        "qs_panel",
        "quick_settings_panel",
        "volume_panel_expand_view_contents",
    )

    private val blockedPackages = setOf(
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
    )

    fun isSafeNavigationPanel(root: AccessibilityNodeInfo?): Boolean {
        root ?: return false
        if (safePanelIds.any {
                runCatching { root.findAccessibilityNodeInfosByViewId("com.android.systemui:id/$it").isNotEmpty() }
                    .getOrDefault(false)
            }
        ) {
            return true
        }
        // Compose exposes VolumePanel on a virtual node near the root; keep the BFS bounded.
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        pending.add(root)
        var remaining = 24
        while (pending.isNotEmpty()) {
            val node = pending.removeFirst()
            if (node.viewIdResourceName == "com.android.systemui:id/VolumePanel") return true
            val count = minOf(node.childCount, remaining)
            for (i in 0 until count) {
                remaining--
                node.getChild(i)?.let(pending::addLast)
            }
        }
        return false
    }

    fun isSensitiveSystemWindow(windowType: Int, pkg: String, root: AccessibilityNodeInfo?): Boolean {
        if (pkg in blockedPackages) return true
        if (pkg == "com.android.systemui" && windowType == AccessibilityWindowInfo.TYPE_SYSTEM) {
            return !isSafeNavigationPanel(root)
        }
        return false
    }
}

/**
 * Ordered mute state machine that honors mute toggles made before or during live connection
 * and applies true hardware audio recording stop/start.
 */
class SessionMicrophone(
    private val applyRecording: (enabled: Boolean, applied: () -> Unit) -> Unit,
    private val onStatus: (muted: Boolean, connected: Boolean) -> Unit = { _, _ -> },
) {
    @Volatile var muted: Boolean = false
        private set
    @Volatile var connected: Boolean = false
        private set

    fun connect() {
        if (connected) return
        connected = true
        if (muted) {
            onStatus(true, true)
        } else {
            applyMute(false)
        }
    }

    fun setMuted(value: Boolean) {
        if (muted == value) return
        muted = value
        if (connected) {
            applyMute(value)
        } else {
            onStatus(value, false)
        }
    }

    fun reset() {
        connected = false
        muted = false
    }

    private fun applyMute(value: Boolean) {
        applyRecording(!value) {
            if (muted == value) onStatus(value, true)
        }
    }
}

/** Device-aware Accessibility & Restricted Settings onboarding helper (ported from Joyride). */
enum class AccessGuide {
    ANDROID, GALAXY_13, GALAXY_14, GALAXY_15, GALAXY_16, GALAXY_RECENT;

    val isSamsung: Boolean get() = this != ANDROID

    companion object {
        fun current(): AccessGuide = select(Build.MANUFACTURER, Build.BRAND, Build.VERSION.SDK_INT)

        fun select(manufacturer: String, brand: String, sdk: Int): AccessGuide = when {
            !manufacturer.equals("samsung", ignoreCase = true) && !brand.equals("samsung", ignoreCase = true) -> ANDROID
            sdk <= 33 -> GALAXY_13
            sdk == 34 -> GALAXY_14
            sdk == 35 -> GALAXY_15
            sdk == 36 -> GALAXY_16
            else -> GALAXY_RECENT
        }
    }
}

/**
 * Android blocks the Accessibility switch of an app that came from a browser or a file manager.
 * The app cannot read if the user has allowed it already (Android keeps that state private).
 */
object RestrictedSettings {
    fun mayBlock(context: Context): Boolean = Build.VERSION.SDK_INT >= 33 && runCatching {
        blockedSource(context.packageManager.getInstallSourceInfo(context.packageName).packageSource)
    }.getOrDefault(false)

    /** The words in the Settings app of this phone, such as "Remove setting restrictions" on vivo. */
    fun menuLabel(context: Context): String = runCatching {
        val settings = context.createPackageContext("com.android.settings", 0)
            .createConfigurationContext(Resources.getSystem().configuration).resources
        settings.getString(settings.getIdentifier("app_restricted_settings_lockscreen_title", "string", "com.android.settings"))
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: context.getString(R.string.setup_block_menu)

    fun blockedSource(source: Int): Boolean =
        source == PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE || source == PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE
}

/**
 * STIME v3 `user_data_unregistered` SEI injection before the first H.264 coded slice so
 * remote live vision backends can correlate actions with the exact encoded frame NTP timestamp.
 */
object StimeFrames {
    private val header = "0528768bb58b6d65473fa68d5354494d4503".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    const val HEADROOM = 72

    fun timedSampleOrNull(
        input: ByteBuffer,
        ntpMs: Long,
        elapsedUs: Long,
        out: ByteBuffer = ByteBuffer.allocateDirect(input.remaining() + HEADROOM),
    ): ByteBuffer? {
        val sample = input.slice()
        val cut = (0 until sample.limit() - 3).firstOrNull { i ->
            sample.get(i).toInt() == 0 &&
                sample.get(i + 1).toInt() == 0 &&
                sample.get(i + 2).toInt() == 1 &&
                (sample.get(i + 3).toInt() and 31) in 1..5
        } ?: return null
        val at = if (cut > 0 && sample.get(cut - 1).toInt() == 0) cut - 1 else cut
        val fraction = (((ntpMs % 1000) shl 32) + 999) / 1000
        val payload = ByteBuffer.allocate(42)
            .put(header)
            .putInt((ntpMs / 1000).toInt())
            .putInt(fraction.toInt())
            .putLong(elapsedUs)
            .putLong(Long.MIN_VALUE)
            .array()
        out.clear()
        out.put(sample.duplicate().apply { limit(at) }).putInt(1).put(6)
        var zeros = 0
        for (b in payload) {
            if (zeros == 2 && (b.toInt() and 255) <= 3) {
                out.put(3)
                zeros = 0
            }
            out.put(b)
            zeros = if (b.toInt() == 0) zeros + 1 else 0
        }
        out.put(0x80.toByte()).put(sample.apply { position(at) })
        out.flip()
        return out.slice()
    }

    fun timedSample(
        input: ByteBuffer,
        ntpMs: Long,
        elapsedUs: Long,
        out: ByteBuffer = ByteBuffer.allocateDirect(input.remaining() + HEADROOM),
    ): ByteBuffer = timedSampleOrNull(input, ntpMs, elapsedUs, out) ?: error("Missing H.264 slice")
}

/** Monotonic NTP millisecond picture clock safe across high-FPS hardware encoder callbacks. */
class PictureClock(
    private val nowNanos: () -> Long = System::nanoTime,
    private val waitNanos: (Long) -> Unit = { LockSupport.parkNanos(it) },
    private val originNtpMs: Long = System.currentTimeMillis() + 2_208_988_800_000L,
) {
    private val start = nowNanos()
    private var earliest = 0L

    fun next(): Pair<Long, Long> {
        var elapsed = nowNanos() - start
        while (elapsed < earliest) {
            check(!Thread.currentThread().isInterrupted)
            waitNanos(earliest - elapsed)
            elapsed = nowNanos() - start
        }
        val millis = elapsed / 1_000_000
        earliest = (millis + 1) * 1_000_000
        return (originNtpMs + millis) to (elapsed / 1000)
    }
}

/**
 * Hardware H.264 WebRTC encoder factory with zero-copy buffer pooling and STIME v3 SEI timing
 * (ported from Joyride `SkydiveVideo.kt`).
 */
class StimeVideoEncoderFactory(
    eglContext: EglBase.Context,
    private val generation: () -> Long,
    private val onEncodedFrame: (epoch: Long, ntpMs: Long, width: Int, height: Int) -> Unit,
    private val onFailure: () -> Unit,
) : VideoEncoderFactory {
    companion object {
        const val MAX_FPS = 30

        /** Stable pixel budget across portrait & landscape with even H.264 dimensions (540px short edge). */
        fun captureSize(width: Int, height: Int): Pair<Int, Int> {
            val shortSide = minOf(width, height).coerceAtLeast(1)
            val longSide = maxOf(width, height).coerceAtLeast(1)
            val longEdge = (270 * longSide / shortSide * 2).coerceAtLeast(2)
            return if (width > height) longEdge to 540 else 540 to longEdge
        }

        /** Shed frames before scaling resolution so command coordinates stay pixel-locked. */
        fun configureSender(sender: RtpSender, maxBitrateBps: Int = 1_500_000) {
            val params = sender.parameters
            params.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION
            params.encodings.forEach { it.maxBitrateBps = maxBitrateBps }
            if (!sender.setParameters(params)) {
                Log.w("PhoneDive", "Using WebRTC default video rate control")
            }
        }
    }

    private val hardware = HardwareVideoEncoderFactory(eglContext, false, false)
    private val clock = PictureClock()

    override fun getSupportedCodecs(): Array<VideoCodecInfo> =
        hardware.supportedCodecs.filter { it.name.equals("H264", ignoreCase = true) }.toTypedArray()

    override fun createEncoder(codec: VideoCodecInfo): VideoEncoder? {
        if (!codec.name.equals("H264", ignoreCase = true)) return null
        val encoder = hardware.createEncoder(codec) ?: return null
        return object : VideoEncoder by encoder {
            private val spare = AtomicReference<ByteBuffer>()
            private val inputs = ConcurrentHashMap<Long, Long>()

            override fun encode(frame: VideoFrame, info: VideoEncoder.EncodeInfo): VideoCodecStatus {
                if (inputs.size > 64) inputs.clear()
                inputs[frame.timestampNs / 1_000_000] = generation()
                return encoder.encode(frame, info)
            }

            override fun initEncode(settings: VideoEncoder.Settings, callback: VideoEncoder.Callback): VideoCodecStatus =
                encoder.initEncode(settings) { image, info ->
                    try {
                        val needed = image.buffer.remaining() + StimeFrames.HEADROOM
                        val storage = spare.getAndSet(null)?.takeIf { it.capacity() >= needed }
                            ?: ByteBuffer.allocateDirect(needed)
                        val timed = synchronized(clock) {
                            val (stamp, elapsed) = clock.next()
                            val data = StimeFrames.timedSampleOrNull(image.buffer, stamp, elapsed, storage)
                                ?: run {
                                    spare.compareAndSet(null, storage)
                                    return@synchronized null
                                }
                            val encoded = EncodedImage.builder()
                                .setBuffer(data) { spare.compareAndSet(null, storage) }
                                .setEncodedWidth(image.encodedWidth)
                                .setEncodedHeight(image.encodedHeight)
                                .setCaptureTimeNs(image.captureTimeNs)
                                .setRotation(image.rotation)
                                .setFrameType(image.frameType)
                                .setQp(image.qp)
                                .createEncodedImage()
                            try {
                                val epoch = inputs.remove(image.captureTimeNs / 1_000_000)
                                if (epoch != null && epoch >= 0) {
                                    onEncodedFrame(epoch, stamp, image.encodedWidth, image.encodedHeight)
                                }
                                encoded
                            } catch (t: Throwable) {
                                encoded.release()
                                throw t
                            }
                        }
                        if (timed == null) {
                            // Standalone SPS/PPS or SEI-only config packet: forward untouched instead of dropping.
                            callback.onEncodedFrame(image, info)
                        } else {
                            try {
                                callback.onEncodedFrame(timed, info)
                            } finally {
                                timed.release()
                            }
                        }
                    } catch (_: Exception) {
                        onFailure()
                    }
                }
        }
    }
}
