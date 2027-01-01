package com.openminis.app.live

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.openminis.app.MainActivity
import com.openminis.app.R
import java.lang.ref.WeakReference
import java.util.UUID
import kotlin.math.roundToInt

class LiveForegroundService : Service() {
    private var controls: TextView? = null
    private var statusCapsule: TextView? = null
    private var popover: LinearLayout? = null
    private var windowManager: WindowManager? = null
    private var controlsParams: WindowManager.LayoutParams? = null
    private var statusParams: WindowManager.LayoutParams? = null
    private var statusText: TextView? = null
    private var resultText: TextView? = null
    private var muteButton: TextView? = null
    private var replyMuteButton: TextView? = null
    private var popoverParams: WindowManager.LayoutParams? = null
    private var popoverAutoHide: Runnable? = null
    private var lastForegroundPackage: String = ""
    private var displayBounds: DisplayBounds? = null
    private var uiPreferences = LiveSettingsStore.UiPreferences()
    private var uiPreferencesLoaded = false
    private var uiPreferencesLoading = false
    private var microphoneIsMuted = false
    private var observedInput = ""
    private var observedOutput = ""
    private var lastCaption = ""
    private var lastCaptionAt = 0L
    private var thinkingUntil = 0L
    private var lastOrbState = ""
    private var lastOrbAction = ""
    private var foregroundStarted = false
    private var sessionReady = false
    private var appForeground = true
    private var notification: android.app.Notification? = null
    private val pendingConfirmations = mutableMapOf<String, PendingConfirmation>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val overlayRefresh = object : Runnable {
        override fun run() {
            refreshLiveOverlay()
            if (sessionReady) mainHandler.postDelayed(this, 350L)
        }
    }

    private data class PendingConfirmation(
        val id: String,
        val manager: WindowManager,
        val view: View,
        val callback: (String) -> Unit,
        val timeout: Runnable,
        var resolved: Boolean = false,
    )

    override fun onCreate() {
        super.onCreate()
        synchronized(companionLock) { activeService = WeakReference(this) }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Gemini Live", NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                LiveRegistry.controller?.stop()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SESSION_STATE -> {
                sessionReady = intent.getBooleanExtra(EXTRA_SESSION_ACTIVE, false)
                mainHandler.removeCallbacks(overlayRefresh)
                if (sessionReady) mainHandler.post(overlayRefresh)
                updateFloatingVisibility()
                updateNotification()
                return START_NOT_STICKY
            }
            ACTION_APP_VISIBILITY -> {
                appForeground = intent.getBooleanExtra(EXTRA_APP_FOREGROUND, true)
                uiPreferencesLoaded = false
                updateFloatingVisibility()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_PREFERENCES -> {
                hideFloatingControls()
                uiPreferencesLoaded = false
                updateFloatingVisibility()
                return START_NOT_STICKY
            }
            ACTION_TOOL_RESULT -> {
                showToolResult(sanitizeSafeStatus(intent.getStringExtra(EXTRA_TOOL_RESULT).orEmpty()))
                return START_NOT_STICKY
            }
        }

        val stop = PendingIntent.getService(
            this, 2, Intent(this, LiveForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = PendingIntent.getActivity(
            this, 3, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val connectingNotification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("جيمني لايف")
            .setContentText("جارٍ الاتصال…")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "إيقاف", stop)
            .build()
        notification = connectingNotification
        foregroundStarted = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val types = (if (intent?.hasExtra(EXTRA_PROJECTION_RESULT) == true) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0) or
                    if (intent?.getBooleanExtra(EXTRA_AUDIO, false) == true) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
                startForeground(ID, connectingNotification, types)
            } else startForeground(ID, connectingNotification)
        }.isSuccess
        if (!foregroundStarted) {
            LiveRegistry.controller?.onForegroundServiceFailed()
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.hasExtra(EXTRA_PROJECTION_RESULT) == true) {
            val resultCode = intent.getIntExtra(EXTRA_PROJECTION_RESULT, 0)
            val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(EXTRA_PROJECTION_DATA)
            }
            // Controller constructs LiveSession only after this service has entered foreground.
            LiveRegistry.controller?.startAfterForegroundService(resultCode, resultData)
        } else {
            LiveRegistry.controller?.startAfterAccessibilityForegroundService()
        }
        return START_NOT_STICKY
    }

    private fun updateNotification() {
        if (!foregroundStarted) return
        val current = notification ?: return
        val showNotificationCaption = uiPreferences.captionDisplay in setOf(LIVE_CAPTION_NOTIFICATION, LIVE_CAPTION_BOTH)
        val text = if (showNotificationCaption && lastCaption.isNotBlank()) {
            lastCaption.take(160)
        } else if (sessionReady) "جلسة Live جاهزة" else "جارٍ الاتصال؛ بانتظار تهيئة Gemini…"
        val updated = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("جيمني لايف")
            .setContentText(text)
            .setContentIntent(current.contentIntent)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "إيقاف", current.actions.firstOrNull()?.actionIntent)
            .build()
        notification = updated
        getSystemService(NotificationManager::class.java).notify(ID, updated)
    }

    private fun updateFloatingVisibility() {
        if (!uiPreferencesLoaded) {
            if (uiPreferencesLoading) return
            uiPreferencesLoading = true
            Thread {
                val loaded = LiveSettingsStore(this).uiPreferences()
                mainHandler.post {
                    uiPreferences = loaded
                    uiPreferencesLoaded = true
                    uiPreferencesLoading = false
                    updateNotification()
                    updateFloatingVisibility()
                }
            }.start()
            return
        }
        if (sessionReady && !appForeground && Settings.canDrawOverlays(this)) showFloatingControls() else hideFloatingControls()
    }

    private fun showFloatingControls() {
        if (controls != null || !Settings.canDrawOverlays(this)) return
        val density = resources.displayMetrics.density
        val manager = getSystemService(WindowManager::class.java)
        windowManager = manager
        val bounds = safeDisplayBounds(manager)
        displayBounds = bounds
        if (lastCaption.isBlank()) {
            lastCaption = "${getString(R.string.live_stage_listen)} · Gemini Live"
            lastCaptionAt = SystemClock.elapsedRealtime()
        }

        val orb = TextView(this).apply {
            text = "≈"
            textSize = 23f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            contentDescription = "استماع؛ انقر لفتح عناصر التحكم أو اسحب للالتصاق بالحافة"
            background = orbBackground(density, Color.rgb(27, 139, 221))
            elevation = 9 * density
        }
        val caption = TextView(this).apply {
            text = "${getString(R.string.live_stage_listen)} · Gemini Live"
            textSize = 12f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxWidth = (260 * density).roundToInt()
            setPadding((12 * density).roundToInt(), (8 * density).roundToInt(), (12 * density).roundToInt(), (8 * density).roundToInt())
            background = capsuleBackground(density, Color.argb(224, 19, 28, 43), Color.argb(150, 94, 126, 166))
            visibility = if (uiPreferences.captionDisplay in setOf(LIVE_CAPTION_FLOATING, LIVE_CAPTION_BOTH)) View.VISIBLE else View.GONE
        }

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else WindowManager.LayoutParams.TYPE_PHONE
        val orbWindow = WindowManager.LayoutParams(
            (56 * density).roundToInt(),
            (56 * density).roundToInt(),
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = (bounds.width - bounds.right - (56 * density).roundToInt()).coerceAtLeast(bounds.left)
            y = bounds.top + (92 * density).roundToInt()
        }
        val captionWindow = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = bounds.left
            y = orbWindow.y
        }

        controls = orb
        statusCapsule = caption
        controlsParams = orbWindow
        statusParams = captionWindow
        statusText = orb
        resultText = caption
        installDrag(orb, orbWindow, caption, captionWindow)
        try {
            manager.addView(caption, captionWindow)
            manager.addView(orb, orbWindow)
            orb.post { positionStatusCapsule() }
            mainHandler.removeCallbacks(overlayRefresh)
            mainHandler.post(overlayRefresh)
        } catch (_: Throwable) {
            runCatching { manager.removeView(caption) }
            runCatching { manager.removeView(orb) }
            clearFloatingReferences()
        }
    }

    private fun orbBackground(density: Float, fill: Int) = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(fill, Color.rgb(38, 61, 91)),
    ).apply {
        shape = GradientDrawable.OVAL
        setStroke((1.5f * density).roundToInt(), Color.argb(180, 185, 220, 255))
    }

    private fun capsuleBackground(density: Float, fill: Int, stroke: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 24 * density
        setColor(fill)
        setStroke((1 * density).roundToInt(), stroke)
    }

    private fun safeDisplayBounds(manager: WindowManager): DisplayBounds {
        val density = resources.displayMetrics.density
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = manager.currentWindowMetrics
            val insetTypes = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            val insets = metrics.windowInsets.getInsets(insetTypes)
            return DisplayBounds(metrics.bounds.width(), metrics.bounds.height(), insets.left, insets.top, insets.right, insets.bottom)
        }
        val statusId = resources.getIdentifier("status_bar_height", "dimen", "android")
        val navId = resources.getIdentifier("navigation_bar_height", "dimen", "android")
        val top = if (statusId != 0) resources.getDimensionPixelSize(statusId) else 0
        val bottom = if (navId != 0) resources.getDimensionPixelSize(navId) else 0
        return DisplayBounds(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels, 0, top, 0, bottom)
    }

    private data class DisplayBounds(
        val width: Int,
        val height: Int,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
    )

    private fun refreshLiveOverlay() {
        val controller = LiveRegistry.controller ?: return
        val input = controller.lastInputTranscript.takeLast(180)
        val output = controller.lastReply.takeLast(180)
        val now = SystemClock.elapsedRealtime()
        var newCaption = false
        if (input.isNotBlank() && input != observedInput) {
            observedInput = input
            lastCaption = getString(R.string.live_caption_user, input)
            thinkingUntil = now + 1_000L
            newCaption = true
        }
        if (output.isNotBlank() && output != observedOutput) {
            observedOutput = output
            lastCaption = getString(R.string.live_caption_model, output)
            newCaption = true
        }
        if (newCaption) {
            lastCaptionAt = now
            statusCapsule?.apply {
                text = lastCaption
                alpha = 1f
                visibility = if (uiPreferences.captionDisplay in setOf(LIVE_CAPTION_FLOATING, LIVE_CAPTION_BOTH)) View.VISIBLE else View.GONE
            }
            if (uiPreferences.captionDisplay in setOf(LIVE_CAPTION_NOTIFICATION, LIVE_CAPTION_BOTH)) updateNotification()
            positionStatusCapsule()
        }
        val fgPackage = runCatching { controller.foregroundPackageName() }.getOrDefault("")
        if (fgPackage.isNotBlank()) {
            if (lastForegroundPackage.isNotBlank() && fgPackage != lastForegroundPackage) hidePopover()
            lastForegroundPackage = fgPackage
        }
        if (controller.toolStatus.startsWith("جارٍ تنفيذ")) hidePopover()
        val status = controller.toolStatus
        val nextState = when {
            status.startsWith("جارٍ تنفيذ") || status.startsWith("ينتظر تأكيد") -> "execute"
            status.contains("تفكير") || status.contains("جارٍ الرد") || now < thinkingUntil -> "think"
            else -> "listen"
        }
        if (nextState != lastOrbState) {
            lastOrbState = nextState
            statusText?.apply {
                text = when (nextState) { "execute" -> "✓"; "think" -> "◌"; else -> "≈" }
                contentDescription = when (nextState) {
                    "execute" -> getString(R.string.live_stage_execute)
                    "think" -> getString(R.string.live_stage_think)
                    else -> getString(R.string.live_stage_listen)
                }
                background = orbBackground(resources.displayMetrics.density, when (nextState) {
                    "execute" -> Color.rgb(28, 145, 105)
                    "think" -> Color.rgb(189, 130, 31)
                    else -> Color.rgb(27, 139, 221)
                })
                animate().cancel()
                alpha = 1f
                scaleX = 0.92f
                scaleY = 0.92f
                animate().scaleX(1f).scaleY(1f).setDuration(180L).setInterpolator(DecelerateInterpolator()).start()
            }
            lastOrbAction = if (nextState == "execute") latestToolResult.take(28) else ""
        }
        val capsule = statusCapsule
        if (capsule != null && lastCaption.isNotBlank()) {
            val age = now - lastCaptionAt
            if (age > 5_000L && capsule.visibility == View.VISIBLE) {
                capsule.animate().cancel()
                capsule.animate().alpha(0f).setDuration(450L).withEndAction { capsule.visibility = View.GONE }.start()
            }
        }
    }

    private fun installDrag(orb: View, orbParams: WindowManager.LayoutParams, caption: View, captionParams: WindowManager.LayoutParams) {
        var downX = 0f
        var downY = 0f
        var originX = 0
        var originY = 0
        var moved = false
        var downAt = 0L
        orb.setOnTouchListener { _, event ->
            val bounds = displayBounds ?: return@setOnTouchListener false
            val density = resources.displayMetrics.density
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    originX = orbParams.x
                    originY = orbParams.y
                    downAt = SystemClock.elapsedRealtime()
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (kotlin.math.abs(dx) > 7f || kotlin.math.abs(dy) > 7f) moved = true
                    if (moved) {
                        val maxX = (bounds.width - bounds.right - orb.width).coerceAtLeast(bounds.left)
                        val maxY = (bounds.height - bounds.bottom - orb.height).coerceAtLeast(bounds.top)
                        orbParams.x = (originX + dx).roundToInt().coerceIn(bounds.left, maxX)
                        orbParams.y = (originY + dy).roundToInt().coerceIn(bounds.top + (70 * density).roundToInt(), maxY)
                        positionStatusCapsule()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (moved) {
                        val snapRight = event.rawX >= bounds.width / 2f
                        orbParams.x = if (snapRight) (bounds.width - bounds.right - orb.width).coerceAtLeast(bounds.left) else bounds.left
                        runCatching { windowManager?.updateViewLayout(orb, orbParams) }
                        positionStatusCapsule()
                        if (popover != null) positionPopover()
                    } else if (SystemClock.elapsedRealtime() - downAt >= 500L) {
                        LiveRegistry.controller?.stop()
                        stopSelf()
                    } else {
                        if (popover == null) showPopover() else hidePopover()
                    }
                    true
                }
                else -> true
            }
        }
    }

    private fun positionStatusCapsule() {
        val manager = windowManager ?: return
        val orb = controls ?: return
        val caption = statusCapsule ?: return
        val orbParams = controlsParams ?: return
        val captionParams = statusParams ?: return
        val bounds = displayBounds ?: return
        val gap = (8 * resources.displayMetrics.density).roundToInt()
        val onRight = orbParams.x >= bounds.width / 2
        captionParams.x = if (onRight) {
            (orbParams.x - caption.width - gap).coerceAtLeast(bounds.left)
        } else {
            (orbParams.x + orb.width + gap).coerceAtMost((bounds.width - bounds.right - caption.width).coerceAtLeast(bounds.left))
        }
        captionParams.y = orbParams.y + (orb.height - caption.height) / 2
        runCatching { manager.updateViewLayout(orb, orbParams) }
        runCatching { manager.updateViewLayout(caption, captionParams) }
    }

    private fun showPopover() {
        val manager = windowManager ?: return
        if (popover != null) return
        val density = resources.displayMetrics.density
        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((6 * density).roundToInt(), (6 * density).roundToInt(), (6 * density).roundToInt(), (6 * density).roundToInt())
            background = capsuleBackground(density, Color.rgb(22, 31, 47), Color.rgb(93, 132, 175))
            elevation = 12 * density
        }
        val mic = menuRow(getString(if (microphoneIsMuted) R.string.live_popover_unmute_mic else R.string.live_popover_mute_mic), density)
        val reply = menuRow(getString(if (uiPreferences.muteModelReply) R.string.live_popover_unmute_reply else R.string.live_popover_mute_reply), density)
        val settings = menuRow(getString(R.string.live_popover_open_settings), density)
        val stop = menuRow(getString(R.string.live_popover_stop), density, Color.rgb(255, 139, 129))
        muteButton = mic
        replyMuteButton = reply
        menu.addView(mic)
        menu.addView(reply)
        menu.addView(settings)
        menu.addView(stop)
        mic.setOnClickListener {
            hidePopover()
            val muted = LiveRegistry.controller?.toggleMicrophone() ?: microphoneIsMuted
            microphoneIsMuted = muted
            mic.text = getString(if (muted) R.string.live_popover_unmute_mic else R.string.live_popover_mute_mic)
        }
        reply.setOnClickListener {
            hidePopover()
            val controller = LiveRegistry.controller
            val muted = controller?.toggleResponseAudioMute() ?: !uiPreferences.muteModelReply
            uiPreferences = uiPreferences.copy(muteModelReply = muted)
            reply.text = getString(if (muted) R.string.live_popover_unmute_reply else R.string.live_popover_mute_reply)
            if (controller == null) Thread { LiveSettingsStore(this).saveMuteModelReply(muted) }.start()
        }
        settings.setOnClickListener {
            hidePopover()
            LiveRegistry.requestOpenLivePanel()
            runCatching {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
        }
        stop.setOnClickListener { LiveRegistry.controller?.stop(); stopSelf() }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        val params = WindowManager.LayoutParams(
            (220 * density).roundToInt(), WindowManager.LayoutParams.WRAP_CONTENT, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH, PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.LEFT }
        menu.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_OUTSIDE) { hidePopover(); true } else false
        }
        schedulePopoverAutoHide()
        popover = menu
        popoverParams = params
        try {
            manager.addView(menu, params)
            positionPopover()
        } catch (_: Throwable) {
            popover = null
            popoverParams = null
        }
    }

    private fun menuRow(label: String, density: Float, color: Int = Color.WHITE) = TextView(this).apply {
        text = label
        textSize = 14f
        setTextColor(color)
        gravity = Gravity.CENTER_VERTICAL
        setPadding((14 * density).roundToInt(), (12 * density).roundToInt(), (14 * density).roundToInt(), (12 * density).roundToInt())
        isClickable = true
        isFocusable = true
    }

    private fun positionPopover() {
        val manager = windowManager ?: return
        val menu = popover ?: return
        val params = popoverParams ?: return
        val orb = controls ?: return
        val orbParams = controlsParams ?: return
        val bounds = displayBounds ?: return
        val density = resources.displayMetrics.density
        val onRight = orbParams.x >= bounds.width / 2
        params.x = if (onRight) (orbParams.x + orb.width - menu.width).coerceAtLeast(bounds.left) else orbParams.x
        params.y = (orbParams.y + orb.height + (6 * density).roundToInt()).coerceAtMost((bounds.height - bounds.bottom - menu.height).coerceAtLeast(bounds.top))
        runCatching { manager.updateViewLayout(menu, params) }
    }

    private fun schedulePopoverAutoHide() {
        popoverAutoHide?.let { mainHandler.removeCallbacks(it) }
        val hide = Runnable { hidePopover() }
        popoverAutoHide = hide
        mainHandler.postDelayed(hide, 5_000L)
    }

    private fun hideOverlayForScreenshot() {
        hidePopover()
        statusCapsule?.visibility = View.INVISIBLE
        controls?.visibility = View.INVISIBLE
    }

    private fun restoreOverlayAfterScreenshot() {
        if (sessionReady && !appForeground && Settings.canDrawOverlays(this)) {
            controls?.visibility = View.VISIBLE
            if (uiPreferences.captionDisplay in setOf(LIVE_CAPTION_FLOATING, LIVE_CAPTION_BOTH)) {
                statusCapsule?.visibility = View.VISIBLE
            }
        }
    }

    fun hidePopoverNow() {
        mainHandler.post { hidePopover() }
    }

    private fun hidePopover() {
        popoverAutoHide?.let { mainHandler.removeCallbacks(it) }
        popoverAutoHide = null
        val menu = popover ?: return
        runCatching { windowManager?.removeView(menu) }
        popover = null
        popoverParams = null
        muteButton = null
        replyMuteButton = null
    }

    private fun hideFloatingControls() {
        hidePopover()
        statusCapsule?.let { view -> runCatching { windowManager?.removeView(view) } }
        controls?.let { view -> runCatching { windowManager?.removeView(view) } }
        clearFloatingReferences()
    }

    private fun clearFloatingReferences() {
        controls = null
        statusCapsule = null
        controlsParams = null
        statusParams = null
        statusText = null
        resultText = null
        muteButton = null
        replyMuteButton = null
        displayBounds = null
    }

    private fun showToolConfirmation(call: LiveProtocol.FunctionCall, callback: (String) -> Unit) {
        if (!Settings.canDrawOverlays(this) || call.id.isBlank()) {
            callback(RESULT_CANCELLED)
            return
        }
        if (pendingConfirmations.isNotEmpty() || pendingConfirmations.containsKey(call.id)) {
            callback(RESULT_CANCELLED)
            return
        }
        val manager = getSystemService(WindowManager::class.java)
        val density = resources.displayMetrics.density
        val title = when (call.name) {
            "tap" -> "النقر على الشاشة"
            "swipe" -> "السحب على الشاشة"
            "write", "type_text" -> "كتابة نص"
            "back" -> "الرجوع"
            "home" -> "الانتقال إلى الشاشة الرئيسية"
            "open_app" -> "فتح تطبيق"
            else -> "تنفيذ إجراء"
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * density).roundToInt(), (16 * density).roundToInt(), (20 * density).roundToInt(), (14 * density).roundToInt())
            background = capsuleBackground(density, Color.rgb(23, 35, 59), Color.rgb(255, 197, 66))
            elevation = 12 * density
        }
        card.addView(TextView(this).apply {
            text = "هل تسمح بـ$title؟"
            textSize = 17f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        })
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, (14 * density).roundToInt(), 0, 0)
        }
        val cancel = TextView(this).apply {
            text = "إلغاء"
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding((16 * density).roundToInt(), (10 * density).roundToInt(), (16 * density).roundToInt(), (10 * density).roundToInt())
            background = buttonBackground(density, Color.rgb(74, 85, 105))
        }
        val approve = TextView(this).apply {
            text = "تأكيد"
            textSize = 14f
            setTextColor(Color.rgb(23, 35, 59))
            gravity = Gravity.CENTER
            setPadding((16 * density).roundToInt(), (10 * density).roundToInt(), (16 * density).roundToInt(), (10 * density).roundToInt())
            background = buttonBackground(density, Color.rgb(255, 197, 66))
        }
        buttons.addView(cancel)
        buttons.addView(approve)
        card.addView(buttons)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else WindowManager.LayoutParams.TYPE_PHONE
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.CENTER }
        val timeout = Runnable { resolveConfirmation(call.id, RESULT_CANCELLED) }
        val pending = PendingConfirmation(call.id, manager, card, callback, timeout)
        try {
            manager.addView(card, params)
            pendingConfirmations[call.id] = pending
        } catch (_: Throwable) {
            callback(RESULT_CANCELLED)
            return
        }
        cancel.setOnClickListener { resolveConfirmation(call.id, RESULT_USER_DENIED) }
        approve.setOnClickListener { resolveConfirmation(call.id, RESULT_APPROVED) }
        mainHandler.postDelayed(timeout, CONFIRMATION_TIMEOUT_MS)
    }

    private fun resolveConfirmation(id: String, result: String) {
        val pending = pendingConfirmations.remove(id) ?: return
        if (pending.resolved) return
        pending.resolved = true
        mainHandler.removeCallbacks(pending.timeout)
        runCatching { pending.manager.removeView(pending.view) }
        pending.callback(result)
    }

    private fun buttonBackground(density: Float, fill: Int) = GradientDrawable().apply {
        cornerRadius = 18 * density
        setColor(fill)
    }

    override fun onDestroy() {
        sessionReady = false
        mainHandler.removeCallbacks(overlayRefresh)
        pendingConfirmations.keys.toList().forEach { resolveConfirmation(it, RESULT_CANCELLED) }
        hideFloatingControls()
        synchronized(companionLock) {
            if (activeService?.get() === this) activeService = null
        }
        LiveRegistry.controller?.onForegroundServiceDestroyed()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_STOP = "com.openminis.app.live.STOP"
        private const val ACTION_SESSION_STATE = "com.openminis.app.live.SESSION_STATE"
        private const val ACTION_APP_VISIBILITY = "com.openminis.app.live.APP_VISIBILITY"
        private const val ACTION_TOOL_RESULT = "com.openminis.app.live.TOOL_RESULT"
        private const val ACTION_REFRESH_PREFERENCES = "com.openminis.app.live.REFRESH_PREFERENCES"
        const val EXTRA_AUDIO = "audio_enabled"
        const val EXTRA_PROJECTION_RESULT = "projection_result"
        const val EXTRA_PROJECTION_DATA = "projection_data"
        private const val EXTRA_SESSION_ACTIVE = "session_active"
        private const val EXTRA_APP_FOREGROUND = "app_foreground"
        private const val EXTRA_TOOL_RESULT = "safe_status"
        private const val CHANNEL = "gemini_live"
        private const val ID = 4802
        private const val CONFIRMATION_TIMEOUT_MS = 10_000L
        private const val TAP_INDICATOR_DURATION_MS = 180L
        const val RESULT_APPROVED = "approved"
        const val RESULT_USER_DENIED = "user_denied"
        const val RESULT_CANCELLED = "cancelled"
        private val mainHandler = Handler(Looper.getMainLooper())
        private val companionLock = Any()
        @Volatile private var activeService: WeakReference<LiveForegroundService>? = null
        @Volatile private var latestToolResult: String = "بانتظار الإجراء"

        fun reportSessionState(context: Context, active: Boolean) {
            if (LiveRegistry.controller?.session == null) return
            // A plain startService can be dropped after the service was stopped (background limits);
            // startForegroundService reliably recreates it and its floating controls.
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, LiveForegroundService::class.java)
                    .setAction(ACTION_SESSION_STATE).putExtra(EXTRA_SESSION_ACTIVE, active))
            }.onFailure {
                runCatching {
                    context.startService(Intent(context, LiveForegroundService::class.java)
                        .setAction(ACTION_SESSION_STATE).putExtra(EXTRA_SESSION_ACTIVE, active))
                }
            }
        }

        fun reportAppVisibility(context: Context, foreground: Boolean) {
            if (LiveRegistry.controller?.session == null) return
            context.startService(Intent(context, LiveForegroundService::class.java)
                .setAction(ACTION_APP_VISIBILITY).putExtra(EXTRA_APP_FOREGROUND, foreground))
        }

        fun refreshUiPreferences(context: Context) {
            if (LiveRegistry.controller?.session == null) return
            runCatching {
                context.startService(Intent(context, LiveForegroundService::class.java).setAction(ACTION_REFRESH_PREFERENCES))
            }
        }

        fun hidePopoverNow(context: Context) {
            val service = synchronized(companionLock) { activeService?.get() }
            service?.hidePopoverNow()
        }

        fun hideOverlayForCapture(context: Context) {
            val service = synchronized(companionLock) { activeService?.get() } ?: return
            mainHandler.post {
                service.hideOverlayForScreenshot()
                mainHandler.postDelayed({ service.restoreOverlayAfterScreenshot() }, 350L)
            }
        }

        /** Display a short, already-safe action summary; never pass tool arguments or screen text. */
        fun reportToolResult(context: Context, safeStatus: String) {
            if (LiveRegistry.controller?.session == null) return
            val summary = sanitizeSafeStatus(safeStatus)
            val service = synchronized(companionLock) { activeService?.get() }
            if (service != null) {
                mainHandler.post { service.showToolResult(summary) }
            } else {
                runCatching {
                    context.startService(Intent(context, LiveForegroundService::class.java)
                        .setAction(ACTION_TOOL_RESULT).putExtra(EXTRA_TOOL_RESULT, summary))
                }
            }
        }

        /** Brief touch-through gold marker at physical display pixel coordinates. */
        fun showTapIndicator(context: Context, xPx: Int, yPx: Int) {
            val appContext = context.applicationContext
            mainHandler.post {
                if (!Settings.canDrawOverlays(appContext)) return@post
                val density = appContext.resources.displayMetrics.density
                val diameter = (40 * density).roundToInt()
                val marker = TapRippleView(appContext)
                val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else WindowManager.LayoutParams.TYPE_PHONE
                val params = WindowManager.LayoutParams(
                    diameter, diameter, type,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.LEFT
                    x = (xPx - diameter / 2).coerceAtLeast(0)
                    y = (yPx - diameter / 2).coerceAtLeast(0)
                }
                val manager = appContext.getSystemService(WindowManager::class.java)
                try {
                    manager.addView(marker, params)
                    marker.animateRipple {
                        mainHandler.post { runCatching { manager.removeView(marker) } }
                    }
                } catch (_: Throwable) {
                    // Overlay permission can be revoked between the check and addView.
                }
            }
        }

        /** Ask once at a time; overlapping requests are explicitly resolved as cancelled. */
        fun requestToolConfirmation(context: Context, call: LiveProtocol.FunctionCall, onResult: (String) -> Unit) {
            val appContext = context.applicationContext
            if (!Settings.canDrawOverlays(appContext)) {
                mainHandler.post { onResult(RESULT_CANCELLED) }
                return
            }
            mainHandler.post {
                val service = synchronized(companionLock) { activeService?.get() }
                if (service == null) onResult(RESULT_CANCELLED) else service.showToolConfirmation(call, onResult)
            }
        }

        /** Explicitly dismiss a matching in-flight confirmation and resolve it as cancelled. */
        fun cancelToolConfirmation(context: Context, id: String) {
            mainHandler.post {
                synchronized(companionLock) { activeService?.get() }
                    ?.resolveConfirmation(id, RESULT_CANCELLED)
            }
        }

        /** Guidance text for the owner UI; this method never opens Settings. */
        fun overlayPermissionGuidance(context: Context): String = if (isXiaomiRedmi()) {
            "على Xiaomi/Redmi قد يلزم السماح بالظهور فوق التطبيقات من إعدادات الأذونات الخاصة."
        } else {
            "يتطلب الشريط العائم السماح بالظهور فوق التطبيقات."
        }

        fun isXiaomiRedmi(): Boolean {
            val brand = Build.BRAND.orEmpty().lowercase()
            val manufacturer = Build.MANUFACTURER.orEmpty().lowercase()
            val model = Build.MODEL.orEmpty().lowercase()
            return listOf(brand, manufacturer, model).any { it.contains("xiaomi") || it.contains("redmi") }
        }

        private fun sanitizeSafeStatus(value: String): String = value
            .filter { !it.isISOControl() }
            .trim()
            .take(64)
            .ifBlank { "اكتمل الإجراء" }
    }

    private fun showToolResult(summary: String) {
        val localized = LiveAccessibilityActionRules.localizeStatus(summary)
        latestToolResult = localized
        lastCaption = "${getString(R.string.live_stage_execute)} · $localized"
        lastCaptionAt = SystemClock.elapsedRealtime()
        resultText?.let { text ->
            if (uiPreferences.captionDisplay in setOf(LIVE_CAPTION_FLOATING, LIVE_CAPTION_BOTH)) {
                text.text = lastCaption
                text.visibility = View.VISIBLE
                text.alpha = 1f
                positionStatusCapsule()
            }
        }
        if (uiPreferences.captionDisplay in setOf(LIVE_CAPTION_NOTIFICATION, LIVE_CAPTION_BOTH)) updateNotification()
    }
}

private class TapRippleView(context: Context) : View(context) {
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 197, 66)
        style = Paint.Style.STROKE
    }
    private val center = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(220, 255, 230, 170) }
    private var progress = 0f

    fun animateRipple(onEnd: () -> Unit) {
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180L
            interpolator = DecelerateInterpolator()
            addUpdateListener { animator -> progress = animator.animatedValue as Float; invalidate() }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = onEnd()
            })
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = (width.coerceAtMost(height) / 2f - 3f) * progress
        ring.strokeWidth = (2f * resources.displayMetrics.density).coerceAtLeast(1f)
        ring.alpha = (210f * (1f - progress)).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, radius, ring)
        center.alpha = (190f * (1f - progress)).toInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, (3f * resources.displayMetrics.density) * (1f - progress / 2f), center)
    }
}

object LiveRegistry {
    var controller: LiveController? = null
    val sessionActive = kotlinx.coroutines.flow.MutableStateFlow(false)
    val openLivePanelRequest = kotlinx.coroutines.flow.MutableStateFlow(false)

    fun requestOpenLivePanel() {
        openLivePanelRequest.value = true
    }
}
