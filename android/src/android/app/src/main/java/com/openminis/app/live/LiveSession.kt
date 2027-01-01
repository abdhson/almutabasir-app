package com.openminis.app.live

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Base64
import androidx.core.content.ContextCompat
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class LiveSession(
    private val context: Context,
    private val apiKey: String,
    private val model: String = LiveProtocol.MODEL,
    private val audioEnabled: Boolean = false,
    private val thinkingLevel: String = LiveProtocol.THINKING_AUTO,
    private val inactivityTimeoutMs: Long = LiveProtocol.INACTIVITY_TIMEOUT_MS,
    private val screenCaptureFactory: (() -> LiveScreenCapture?)? = null,
    private val listener: Listener,
    private val onDiagnostic: (String) -> Unit = {},
    private val clientFactory: () -> OkHttpClient = { LiveConnectionTester.liveClient() },
    /** Mutes model playback only; microphone capture and AUDIO protocol/transcription stay enabled. */
    responseAudioMuted: Boolean = false,
    outputGainPercent: Int = 100,
    preferClearSpeaker: Boolean = true,
    private val audioTrackUsage: Int = AudioAttributes.USAGE_VOICE_COMMUNICATION,
    private val onSetVolumeControlStream: (Int) -> Unit = {},
) {
    interface Listener {
        fun onState(state: State)
        fun onText(text: String)
        fun onInputText(text: String) {}
        fun onTurnComplete() {}
        fun onToolCall(call: LiveProtocol.FunctionCall)
        fun onToolCallCancellation(ids: List<String>)
        fun onError(message: String)
    }
    enum class State { CONNECTING, ACTIVE, STOPPING, STOPPED }

    private val running = AtomicBoolean(false)
    private val setupReady = SetupCompleteGate()
    private val microphoneMuted = AtomicBoolean(false)
    private val muteMicDuringModelSpeech = AtomicBoolean(false)
    private val modelSpeechActive = AtomicBoolean(false)
    private val audioGeneration = AtomicInteger(0)
    private val cleanupStarted = AtomicBoolean(false)
    private val firstFrameSent = AtomicBoolean(false)
    private val firstAudioSent = AtomicBoolean(false)
    private val firstAudioReceived = AtomicBoolean(false)
    private val closeReported = CloseEventGate()
    private val handler = Handler(Looper.getMainLooper())
    private val inactivity = InactivityGuard()
    private val encodedAudioQueue = EncodedAudioQueue(MAX_ENCODED_AUDIO_CHARS)
    private val playbackQueue = PlaybackQueue(MAX_QUEUED_AUDIO_BYTES)
    private val responseOutputEnabled = AtomicBoolean(!responseAudioMuted)
    private val responseGain = AtomicInteger(LiveAudioGain.clampPercent(outputGainPercent))
    private val microphoneBytes = AtomicLong(0L)
    private val microphoneChunks = AtomicLong(0L)
    private val receivedAudioBytes = AtomicLong(0L)
    private val receivedAudioChunks = AtomicLong(0L)
    private val playedAudioBytes = AtomicLong(0L)
    private val droppedAudioChunks = AtomicLong(0L)
    private val interruptionCount = AtomicLong(0L)
    @Volatile private var client: OkHttpClient? = null
    @Volatile private var socket: WebSocket? = null
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var audioInitThread: Thread? = null
    @Volatile private var audioThread: Thread? = null
    @Volatile private var decoderThread: Thread? = null
    @Volatile private var player: AudioTrack? = null
    @Volatile private var playbackThread: Thread? = null
    @Volatile private var echoCanceler: AcousticEchoCanceler? = null
    @Volatile private var noiseSuppressor: NoiseSuppressor? = null
    @Volatile private var echoCancelerAvailable = false
    @Volatile private var savedAudioMode: Int? = null
    @Volatile private var savedSpeakerphoneOn: Boolean? = null
    @Volatile private var focusRequest: AudioFocusRequest? = null
    @Volatile private var audioManager: AudioManager? = null
    @Volatile private var audioDeviceCallback: AudioDeviceCallback? = null
    @Volatile private var communicationDeviceListener: AudioManager.OnCommunicationDeviceChangedListener? = null
    @Volatile private var preferClearSpeaker = preferClearSpeaker
    @Volatile private var audioCallbacksRegistered = false
    @Volatile private var receiverRegistered = false
    @Volatile private var screenCapture: LiveScreenCapture? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            if (i?.action == Intent.ACTION_SCREEN_OFF) {
                onDiagnostic("قفل الشاشة: إيقاف جلسة Live")
                stop()
            }
        }
    }

    private val setupTimeout = Runnable {
        if (running.get() && !setupReady.isReady()) fail("انتهت مهلة انتظار setupComplete من Gemini")
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        emitState(State.CONNECTING)
        runCatching {
            ContextCompat.registerReceiver(context, receiver, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
        }.onFailure { onDiagnostic("تعذر تسجيل مراقب قفل الشاشة") }
        handler.postDelayed(setupTimeout, SETUP_TIMEOUT_MS)
        Thread({
            if (!running.get()) return@Thread
            val networkClient = runCatching { clientFactory() }.getOrElse {
                fail("تعذر تهيئة اتصال Gemini"); return@Thread
            }
            client = networkClient
            if (!running.get()) return@Thread
            val request = try {
                liveWebSocketRequest(WS_ENDPOINT.toHttpUrl(), apiKey)
            } catch (_: Exception) {
                fail("تعذر بناء عنوان اتصال Gemini"); return@Thread
            }
            onDiagnostic("بدء WebSocket إلى BidiGenerateContent")
            socket = networkClient.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(ws: WebSocket, response: Response) {
                    onDiagnostic("تم فتح WebSocket؛ إرسال Setup")
                    val setup = LiveProtocol.setup(model, audioEnabled, thinkingLevel)
                    onDiagnostic(LiveProtocol.setupSummary(setup, apiKey))
                    if (!ws.send(setup.toString())) fail("تعذر إرسال إعداد جلسة Gemini")
                }

                override fun onMessage(ws: WebSocket, text: String) {
                    handleIncomingFrame(text.toByteArray(Charsets.UTF_8), isBinary = false)
                }

                override fun onMessage(ws: WebSocket, bytes: ByteString) {
                    handleIncomingFrame(bytes.toByteArray(), isBinary = true)
                }

                override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                    if (!running.get()) return
                    val code = response?.code
                    val safe = when (code) {
                        401, 403, 429 -> GeminiModelRepository.messageForHttpStatus(code)
                        else -> "فشل WebSocket في جلسة جيمني لايف${code?.let { " (HTTP $it)" } ?: ""}"
                    }
                    onDiagnostic(safe)
                    fail(safe)
                }

                override fun onClosing(ws: WebSocket, code: Int, reason: String) { handleClose(code, reason) }
                override fun onClosed(ws: WebSocket, code: Int, reason: String) { handleClose(code, reason) }
            })
        }, "GeminiLiveNetwork").start()
        handler.post(inactivityCheck)
    }

    private fun handleIncomingFrame(bytes: ByteArray, isBinary: Boolean) {
        inactivity.markInput()
        when (val frame = LiveProtocol.decodeBinaryFrame(bytes)) {
            is LiveProtocol.DecodedServerFrame.Message -> handle(frame.value)
            is LiveProtocol.DecodedServerFrame.JsonArray -> onDiagnostic(
                "وصل إطار ${if (isBinary) "ثنائي" else "نصي"} يحوي JSON array لا غلاف Bidi (الطول ${bytes.size} بايت؛ العناصر ${frame.length})",
            )
            is LiveProtocol.DecodedServerFrame.Invalid -> onDiagnostic(
                "تجاهل إطار ${if (isBinary) "ثنائي" else "نصي"} غير JSON (الطول ${bytes.size} بايت؛ ${frame.reason})",
            )
        }
    }

    private fun handleClose(code: Int, reason: String) {
        if (!closeReported.claim() || !running.get()) return
        val safe = LiveDiagnostics.websocketClose(code, reason, apiKey)
        onDiagnostic(safe)
        if (code == 1000) stop() else fail(safe)
    }

    private val inactivityCheck = object : Runnable {
        override fun run() {
            if (!running.get()) return
            if (inactivity.expired(inactivityTimeoutMs)) {
                onDiagnostic("إيقاف تلقائي بعد مهلة الخمول")
                stop()
            } else handler.postDelayed(this, 5_000L)
        }
    }

    private fun handle(message: JSONObject) {
        if (message.has("error")) {
            val code = LiveProtocol.serverErrorCode(message)
            val generic = when (code) {
                401, 403, 429 -> GeminiModelRepository.messageForHttpStatus(code)
                1007 -> "رفض الخادم إعداد النموذج (1007)؛ تحقق من توافق Bidi وإعداد AUDIO"
                else -> "أبلغ Gemini عن خطأ في جلسة Live${code?.let { " ($it)" } ?: ""}"
            }
            val reason = LiveDiagnostics.redact(message.optJSONObject("error")?.optString("message").orEmpty(), apiKey)
            val safe = if (reason.isBlank()) generic else "$generic — سبب الخادم: $reason"
            onDiagnostic(safe)
            fail(safe)
            return
        }
        if (setupReady.accept(message)) {
            handler.removeCallbacks(setupTimeout)
            inactivity.markInput()
            onDiagnostic("استُلم setupComplete")
            try {
                screenCapture = screenCaptureFactory?.invoke()
                onDiagnostic("بدأ التقاط الشاشة بعد setupComplete")
            } catch (_: Exception) {
                fail("تعذر بدء التقاط الشاشة بعد تهيئة الجلسة")
                return
            }
            if (audioEnabled) startAudio()
            emitState(State.ACTIVE)
        }
        message.optJSONObject("serverContent")?.let { content ->
            LiveProtocol.outputTranscriptionText(message)?.let {
                emitMain { listener.onText(it) }
                onDiagnostic("وصل تفريغ صوتي صادر")
            }
            LiveProtocol.inputTranscriptionText(message)?.let { emitMain { listener.onInputText(it) } }
            if (LiveProtocol.isRoboticsTextModel(model)) {
                LiveProtocol.modelTurnText(message).forEach { text -> emitMain { listener.onText(text) } }
            }
            if (audioEnabled && content.optBoolean("interrupted")) {
                audioGeneration.incrementAndGet()
                interruptionCount.incrementAndGet()
                encodedAudioQueue.clear()
                playbackQueue.interrupt()
                onDiagnostic("مقاطعة صوت النموذج؛ مسح الصوت المعلّق")
            }
            content.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                for (i in 0 until parts.length()) {
                    val data = parts.optJSONObject(i)?.optJSONObject("inlineData")?.optString("data") ?: continue
                    if (audioEnabled && responseOutputEnabled.get() && data.isNotEmpty() && !encodedAudioQueue.offer(data, audioGeneration.get())) {
                        droppedAudioChunks.incrementAndGet()
                    }
                }
            }
            if (content.optBoolean("turnComplete")) {
                emitMain { listener.onTurnComplete() }
                if (audioEnabled && responseOutputEnabled.get()) {
                    encodedAudioQueue.finishReply(audioGeneration.get())
                }
            }
        }
        LiveProtocol.functionCalls(message).forEach { call ->
            onDiagnostic("استُلم طلب أداة: ${call.name.take(40)}")
            emitMain { listener.onToolCall(call) }
        }
        LiveProtocol.cancelledToolCallIds(message).takeIf { it.isNotEmpty() }?.let { ids ->
            onDiagnostic("طلب الخادم إلغاء أداة؛ جارٍ إنهاؤها (${ids.size})")
            emitMain { listener.onToolCallCancellation(ids) }
        }
        LiveProtocol.goAwayMs(message)?.let { delay ->
            val boundedDelay = delay.coerceAtMost(60_000L)
            onDiagnostic("أرسل Gemini GoAway؛ إغلاق بعد ${boundedDelay}ms")
            handler.postDelayed({ if (running.get()) stop() }, boundedDelay)
        }
    }

    fun sendText(text: String) {
        if (!running.get() || !setupReady.isReady()) return
        inactivity.markInput()
        socket?.send(LiveProtocol.text(text).toString())
    }

    fun sendScreenJpeg(jpeg: ByteArray) {
        if (!running.get() || !setupReady.isReady()) return
        inactivity.markInput()
        if (socket?.send(LiveProtocol.jpeg(jpeg).toString()) == true && firstFrameSent.compareAndSet(false, true)) {
            onDiagnostic("أُرسل أول إطار شاشة عبر WebSocket")
        }
    }

    fun sendToolResponse(call: LiveProtocol.FunctionCall, response: JSONObject): Boolean {
        if (!running.get() || !setupReady.isReady()) return false
        inactivity.markInput()
        return socket?.send(LiveProtocol.toolResponse(call.id, call.name, response).toString()) == true
    }

    fun requestScreenFrameAfterAction(onComplete: ((Long, String) -> Unit)? = null) {
        val capture = screenCapture
        if (capture == null) onComplete?.invoke(0L, "unavailable")
        else capture.requestFrameAfterAction(onComplete)
    }

    fun toggleMicrophone(): Boolean {
        if (!audioEnabled || !running.get()) return false
        val nowMuted = !microphoneMuted.get()
        microphoneMuted.set(nowMuted)
        return nowMuted
    }

    /** Mute/unmute model playback independently; microphone capture and AUDIO/transcription protocol are untouched. */
    fun setResponseAudioMuted(muted: Boolean) {
        val enabled = !muted
        if (responseOutputEnabled.getAndSet(enabled) == enabled) return
        audioGeneration.incrementAndGet()
        encodedAudioQueue.clear()
        if (muted) {
            runCatching { player?.pause() }
            modelSpeechActive.set(false)
        }
        if (running.get()) playbackQueue.setOutputEnabled(enabled)
    }

    /** Keep response gain in the supported safe range (100–180%). */
    fun setOutputGainPercent(percent: Int) {
        responseGain.set(LiveAudioGain.clampPercent(percent))
    }

    /** Re-apply the safe speaker/headset route when the user changes the clear-speaker option. */
    fun setPreferClearSpeaker(enabled: Boolean) {
        preferClearSpeaker = enabled
        audioManager?.let(::applyCommunicationRoute)
    }

    /** Enable/disable muting the input mic while Gemini audio is being played. */
    fun setMuteMicrophoneDuringModelSpeech(enabled: Boolean) {
        muteMicDuringModelSpeech.set(enabled)
    }

    private fun shouldMuteMicrophone(): Boolean = microphoneMuted.get() ||
        (modelSpeechActive.get() && (muteMicDuringModelSpeech.get() || !echoCancelerAvailable))

    private fun startAudio() {
        val initializer = Thread({
            var createdPlayer: AudioTrack? = null
            var createdRecorder: AudioRecord? = null
            try {
                val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                this.audioManager = audioManager
                savedAudioMode = audioManager.mode
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) savedSpeakerphoneOn = audioManager.isSpeakerphoneOn
                requestAudioFocus(audioManager)
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                registerAudioDeviceMonitoring(audioManager)
                applyCommunicationRoute(audioManager)
                runCatching {
                    onSetVolumeControlStream(
                        if (audioTrackUsage == AudioAttributes.USAGE_MEDIA) AudioManager.STREAM_MUSIC
                        else AudioManager.STREAM_VOICE_CALL,
                    )
                }

                val inputMin = AudioRecord.getMinBufferSize(INPUT_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                if (inputMin <= 0) throw IllegalStateException("invalid_input_audio_buffer")
                createdPlayer = createAudioTrack(audioManager)

                createdRecorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    INPUT_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(inputMin * 2, INPUT_RATE * PCM16_MONO_BYTES_PER_SAMPLE / 5),
                )
                if (createdRecorder.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("audio_record_uninitialized")
                val audioSessionId = createdRecorder.audioSessionId
                val aec = runCatching { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(audioSessionId) else null }.getOrNull()
                if (aec != null) {
                    val enabled = runCatching { aec.enabled = true; aec.enabled }.getOrDefault(false)
                    if (enabled) echoCanceler = aec else runCatching { aec.release() }
                }
                echoCancelerAvailable = runCatching { echoCanceler?.enabled == true }.getOrDefault(false)
                val ns = runCatching { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(audioSessionId) else null }.getOrNull()
                if (ns != null) {
                    val enabled = runCatching { ns.enabled = true; ns.enabled }.getOrDefault(false)
                    if (enabled) noiseSuppressor = ns else runCatching { ns.release() }
                }
                if (!running.get()) throw InterruptedException("session_stopped")

                val input = createdRecorder ?: throw IllegalStateException("audio_record_missing")
                player = createdPlayer
                recorder = input
                input.startRecording()
                if (input.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw IllegalStateException("audio_record_not_recording")
                val output = createdPlayer ?: throw IllegalStateException("audio_track_missing")
                playbackThread = Thread({
                    runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
                    playbackLoop(output)
                }, "GeminiLivePlayback").apply { start() }
                decoderThread = Thread({ decodeAudioLoop() }, "GeminiLiveAudioDecode").apply { start() }
                audioThread = Thread({
                    runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
                    microphoneLoop(input, inputMin)
                }, "GeminiLiveAudioInput").apply { start() }
                onDiagnostic("بدأ PCM16 أحادي 16kHz؛ خرج 24kHz=${responseOutputEnabled.get()}؛ AEC=${if (echoCancelerAvailable) "مفعّل" else "غير متاح"}؛ NS=${if (noiseSuppressor?.enabled == true) "مفعّل" else "غير متاح"}")
            } catch (security: SecurityException) {
                releaseAudioSetup(createdRecorder, createdPlayer)
                onDiagnostic("رفض Android إذن الميكروفون (SecurityException)")
                fail("تعذر تشغيل الميكروفون؛ تحقق من الإذن")
            } catch (_: Exception) {
                releaseAudioSetup(createdRecorder, createdPlayer)
                if (running.get()) fail("تعذر تهيئة الصوت؛ تحقق من الميكروفون وأعد المحاولة")
            }
        }, "GeminiLiveAudioInit")
        audioInitThread = initializer
        initializer.start()
    }

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            runCatching { player?.pause() }
            modelSpeechActive.set(false)
        }
    }

    private fun requestAudioFocus(manager: AudioManager) {
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener(focusChangeListener, handler)
            .setWillPauseWhenDucked(false)
            .build()
        focusRequest = request
        if (manager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            focusRequest = null
            throw IllegalStateException("audio_focus_denied")
        }
    }

    private fun createAudioTrack(manager: AudioManager): AudioTrack {
        val outputMin = AudioTrack.getMinBufferSize(OUTPUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (outputMin <= 0) throw IllegalStateException("invalid_output_audio_buffer")
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(audioTrackUsage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build())
            .setAudioFormat(AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(OUTPUT_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build())
            .setBufferSizeInBytes(calculatedOutputBufferBytes(outputMin))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            throw IllegalStateException("audio_track_uninitialized")
        }
        val route = preferredOutputDevice(manager)
        if (route != null) runCatching { track.setPreferredDevice(route) }
        return track
    }

    private fun registerAudioDeviceMonitoring(manager: AudioManager) {
        val deviceCallback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = applyCommunicationRoute(manager)
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = applyCommunicationRoute(manager)
        }
        audioDeviceCallback = deviceCallback
        manager.registerAudioDeviceCallback(deviceCallback, handler)
        audioCallbacksRegistered = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val listener = AudioManager.OnCommunicationDeviceChangedListener { _ ->
                applyCommunicationRoute(manager)
            }
            communicationDeviceListener = listener
            manager.addOnCommunicationDeviceChangedListener(ContextCompat.getMainExecutor(context), listener)
        }
    }

    private fun preferredOutputDevice(manager: AudioManager): AudioDeviceInfo? {
        val outputs = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        val eligibleHeadset = outputs.firstOrNull { LiveAudioPolicy.isCommunicationHeadset(it.type) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val commDevices = manager.availableCommunicationDevices
            val commHeadset = commDevices.firstOrNull { LiveAudioPolicy.isCommunicationHeadset(it.type) }
            if (commHeadset != null) return commHeadset
            if (preferClearSpeaker) {
                commDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }?.let { return it }
            }
        }
        return eligibleHeadset ?: if (preferClearSpeaker) {
            outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        } else null
    }

    private fun applyCommunicationRoute(manager: AudioManager) {
        val outputs = runCatching { manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList() }.getOrDefault(emptyList())
        val headsetPresent = outputs.any { LiveAudioPolicy.isCommunicationHeadset(it.type) }
        val selected = preferredOutputDevice(manager)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val commDevices = runCatching { manager.availableCommunicationDevices }.getOrDefault(emptyList())
            val commSelected = commDevices.firstOrNull { LiveAudioPolicy.isCommunicationHeadset(it.type) }
                ?: if (preferClearSpeaker) commDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER } else null
            if (commSelected != null) runCatching { manager.setCommunicationDevice(commSelected) }
            else runCatching { manager.clearCommunicationDevice() }
        } else {
            // One-way Bluetooth, BLE broadcast/speaker and USB device endpoints do not count as call headsets.
            runCatching { manager.isSpeakerphoneOn = preferClearSpeaker && !headsetPresent }
        }
        player?.let { track -> if (selected != null) runCatching { track.setPreferredDevice(selected) } }
    }

    private fun releaseAudioRoutingAndFocus() {
        val manager = audioManager ?: (context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)
        if (audioCallbacksRegistered && manager != null) {
            runCatching { audioDeviceCallback?.let(manager::unregisterAudioDeviceCallback) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching { communicationDeviceListener?.let(manager::removeOnCommunicationDeviceChangedListener) }
                runCatching { manager.clearCommunicationDevice() }
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && manager != null) {
            runCatching { manager.clearCommunicationDevice() }
        }
        audioCallbacksRegistered = false
        audioDeviceCallback = null
        communicationDeviceListener = null
        savedSpeakerphoneOn?.let { previous -> runCatching { manager?.isSpeakerphoneOn = previous } }
        savedSpeakerphoneOn = null
        val previousMode = savedAudioMode
        savedAudioMode = null
        if (previousMode != null) runCatching { manager?.mode = previousMode }
        val request = focusRequest
        focusRequest = null
        if (request != null && manager != null) runCatching { manager.abandonAudioFocusRequest(request) }
        audioManager = null
    }

    private fun releaseAudioSetup(input: AudioRecord?, output: AudioTrack?) {
        runCatching { input?.stop() }
        runCatching { input?.release() }
        runCatching { output?.release() }
        runCatching { echoCanceler?.release() }
        runCatching { noiseSuppressor?.release() }
        echoCanceler = null
        noiseSuppressor = null
        recorder = null
        player = null
        releaseAudioRoutingAndFocus()
    }

    private fun restoreAudioMode() {
        releaseAudioRoutingAndFocus()
    }

    private fun microphoneLoop(input: AudioRecord, requestedBufferBytes: Int) {
        val buffer = ByteArray(requestedBufferBytes.coerceAtLeast(PCM16_MONO_BYTES_PER_SAMPLE))
        while (running.get()) {
            val read = try { input.read(buffer, 0, buffer.size) } catch (_: Exception) { break }
            if (read > 0 && setupReady.isReady()) {
                val evenBytes = read and -2
                if (evenBytes > 0 && !shouldMuteMicrophone()) {
                    inactivity.markInput()
                    microphoneBytes.addAndGet(evenBytes.toLong())
                    microphoneChunks.incrementAndGet()
                    if (socket?.send(LiveProtocol.pcm16k(buffer.copyOf(evenBytes)).toString()) == true && firstAudioSent.compareAndSet(false, true)) {
                        onDiagnostic("أُرسل أول إطار صوت PCM16 أحادي 16kHz")
                    }
                }
            } else if (read < 0) {
                if (running.get()) onDiagnostic("توقف قارئ الميكروفون؛ رمز القراءة $read")
                break
            }
        }
    }

    /** Base64 decoding is deliberately isolated from OkHttp's WebSocket callback thread. */
    private fun decodeAudioLoop() {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
        while (running.get() || encodedAudioQueue.hasItems()) {
            val entry = encodedAudioQueue.take(250L) ?: continue
            if (entry.generation != audioGeneration.get() || !responseOutputEnabled.get()) continue
            when (entry) {
                is EncodedEntry.End -> {
                    playbackQueue.finishReply(entry.generation)
                }
                is EncodedEntry.Payload -> {
                    val pcm = try { Base64.decode(entry.payload, Base64.DEFAULT) } catch (_: IllegalArgumentException) { null }
                    if (pcm == null || pcm.isEmpty()) {
                        droppedAudioChunks.incrementAndGet()
                        continue
                    }
                    if (entry.generation != audioGeneration.get() || !running.get()) continue
                    val usableBytes = pcm.size and -2
                    if (usableBytes <= 0) continue
                    val aligned = if (usableBytes == pcm.size) pcm else pcm.copyOf(usableBytes)
                    if (playbackQueue.offer(aligned, entry.generation)) {
                        receivedAudioBytes.addAndGet(aligned.size.toLong())
                        receivedAudioChunks.incrementAndGet()
                        if (firstAudioReceived.compareAndSet(false, true)) onDiagnostic("استُلم أول إطار صوتي من Gemini")
                    } else {
                        droppedAudioChunks.incrementAndGet()
                    }
                }
            }
        }
    }

    private fun playbackLoop(initialOutput: AudioTrack) {
        var output: AudioTrack? = initialOutput
        val buffered = ArrayList<ByteArray>()
        var bufferedBytes = 0
        var firstBufferedAt = 0L
        var replyActive = false
        var replyFramesWritten = 0L
        var replyHeadBase = 0L

        fun writeChunk(bytes: ByteArray) {
            val gainedBytes = LiveAudioGain.apply(bytes, responseGain.get())
            var offset = 0
            var zeroWrites = 0
            while (offset < gainedBytes.size && running.get() && responseOutputEnabled.get()) {
                val current = output ?: return
                val count = try { current.write(gainedBytes, offset, gainedBytes.size - offset, OUTPUT_WRITE_MODE) } catch (_: Exception) { -1 }
                when {
                    count > 0 -> {
                        offset += count
                        playedAudioBytes.addAndGet(count.toLong())
                        replyFramesWritten += count / PCM16_MONO_BYTES_PER_SAMPLE
                        zeroWrites = 0
                    }
                    count == AudioTrack.ERROR_DEAD_OBJECT -> {
                        val manager = audioManager
                        val replacement = runCatching {
                            createAudioTrack(manager ?: throw IllegalStateException("audio_manager_missing"))
                        }.getOrNull()
                        if (replacement == null) {
                            onDiagnostic("تعذر استرداد AudioTrack بعد ERROR_DEAD_OBJECT")
                            runCatching { current.release() }
                            if (player === current) player = null
                            output = null
                            replyActive = false
                            modelSpeechActive.set(false)
                            return
                        }
                        runCatching { current.release() }
                        output = replacement
                        player = replacement
                        replyHeadBase = replacement.playbackHeadPosition.toLong() and 0xffffffffL
                        replyFramesWritten = 0L
                        if (replyActive) runCatching { replacement.play() }
                    }
                    count == 0 && zeroWrites++ < 10 -> Thread.yield()
                    else -> {
                        onDiagnostic("خطأ في كتابة خرج PCM؛ code=$count")
                        return
                    }
                }
            }
        }

        fun beginReply() {
            val current = output ?: return
            if (replyActive || !responseOutputEnabled.get()) return
            replyHeadBase = current.playbackHeadPosition.toLong() and 0xffffffffL
            replyFramesWritten = 0L
            current.play()
            modelSpeechActive.set(true)
            replyActive = true
            buffered.forEach(::writeChunk)
            buffered.clear()
            bufferedBytes = 0
        }

        fun endReply() {
            if (!replyActive) return
            while (running.get()) {
                val current = output ?: break
                val head = current.playbackHeadPosition.toLong() and 0xffffffffL
                val playedFrames = (head - replyHeadBase) and 0xffffffffL
                if (playedFrames >= replyFramesWritten) break
                try { Thread.sleep(10L) } catch (_: InterruptedException) { if (!running.get()) break }
            }
            runCatching { output?.pause() }
            modelSpeechActive.set(false)
            replyActive = false
            replyFramesWritten = 0L
            replyHeadBase = output?.playbackHeadPosition?.toLong()?.and(0xffffffffL) ?: 0L
        }

        try {
            while (running.get() || playbackQueue.hasItems()) {
                val event = playbackQueue.take(250L) ?: continue
                when (event.kind) {
                    PlaybackQueue.Kind.INTERRUPT -> {
                        buffered.clear()
                        bufferedBytes = 0
                        runCatching {
                            output?.pause()
                            if (shouldFlushOnPlaybackEvent(event.kind)) output?.flush()
                        }
                        modelSpeechActive.set(false)
                        replyActive = false
                        replyFramesWritten = 0L
                        replyHeadBase = output?.playbackHeadPosition?.toLong()?.and(0xffffffffL) ?: 0L
                    }
                    PlaybackQueue.Kind.OUTPUT_MUTED -> {
                        buffered.clear()
                        bufferedBytes = 0
                        val mutedTrack = output
                        runCatching { mutedTrack?.pause() }
                        runCatching { mutedTrack?.release() }
                        if (player === mutedTrack) player = null
                        output = null
                        modelSpeechActive.set(false)
                        replyActive = false
                        replyFramesWritten = 0L
                        replyHeadBase = 0L
                    }
                    PlaybackQueue.Kind.OUTPUT_ENABLED -> {
                        buffered.clear()
                        bufferedBytes = 0
                        val previousTrack = output
                        runCatching { previousTrack?.pause() }
                        runCatching { previousTrack?.release() }
                        if (player === previousTrack) player = null
                        val manager = audioManager
                        output = runCatching {
                            createAudioTrack(manager ?: throw IllegalStateException("audio_manager_missing"))
                        }.onFailure { onDiagnostic("تعذر إعادة تهيئة AudioTrack بعد إلغاء الكتم") }.getOrNull()
                        player = output
                        replyActive = false
                        replyFramesWritten = 0L
                        replyHeadBase = 0L
                    }
                    PlaybackQueue.Kind.CHUNK -> {
                        if (!responseOutputEnabled.get()) continue
                        val chunk = event.bytes ?: continue
                        if (!replyActive) {
                            if (buffered.isEmpty()) firstBufferedAt = System.nanoTime()
                            buffered.add(chunk)
                            bufferedBytes += chunk.size
                            if (bufferedBytes >= PREBUFFER_BYTES) beginReply()
                        } else {
                            writeChunk(chunk)
                        }
                    }
                    PlaybackQueue.Kind.END_REPLY -> {
                        if (!responseOutputEnabled.get()) continue
                        if (!replyActive && buffered.isNotEmpty()) {
                            val ageMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - firstBufferedAt)
                            val waitMs = (PREBUFFER_MS - ageMs).coerceAtLeast(0L)
                            if (waitMs > 0L) try { Thread.sleep(waitMs) } catch (_: InterruptedException) { }
                            if (running.get()) beginReply()
                        }
                        endReply()
                        buffered.clear()
                        bufferedBytes = 0
                    }
                }
            }
        } finally {
            modelSpeechActive.set(false)
        }
    }

    private fun fail(message: String) {
        emitMain { listener.onError(message) }
        stop()
    }

    private fun emitState(state: State) = emitMain { listener.onState(state) }
    private fun emitMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else handler.post(action)
    }

    /** Stop is idempotent; update UI immediately and release resources after every audio worker ends. */
    fun stop() {
        if (!running.compareAndSet(true, false)) return
        emitState(State.STOPPING)
        handler.removeCallbacks(inactivityCheck)
        handler.removeCallbacks(setupTimeout)
        encodedAudioQueue.clear()
        playbackQueue.clear()
        microphoneMuted.set(true)
        Thread({
            if (!cleanupStarted.compareAndSet(false, true)) return@Thread
            if (receiverRegistered) runCatching { context.unregisterReceiver(receiver) }
            receiverRegistered = false
            joinWorker(audioInitThread)
            audioInitThread = null
            runCatching { recorder?.stop() }
            joinWorker(audioThread)
            audioThread = null
            runCatching { player?.pause() }
            runCatching { player?.stop() }
            joinWorker(decoderThread)
            decoderThread = null
            joinWorker(playbackThread)
            playbackThread = null
            val underruns = runCatching { player?.underrunCount ?: -1 }.getOrDefault(-1)
            runCatching { echoCanceler?.release() }
            runCatching { noiseSuppressor?.release() }
            echoCanceler = null
            noiseSuppressor = null
            runCatching { recorder?.release() }
            recorder = null
            runCatching { player?.flush() }
            runCatching { player?.release() }
            player = null
            restoreAudioMode()
            screenCapture?.close()
            socket?.let { ws ->
                runCatching { ws.close(1000, "session_stopped") }
                runCatching { ws.cancel() }
            }
            socket = null
            client?.let { network ->
                runCatching { network.connectionPool.evictAll() }
                runCatching { network.dispatcher.executorService.shutdown() }
            }
            client = null
            onDiagnostic("إحصاءات الصوت: mic=${microphoneChunks.get()} chunks/${microphoneBytes.get()} bytes؛ received=${receivedAudioChunks.get()} chunks/${receivedAudioBytes.get()} bytes؛ played=${playedAudioBytes.get()} bytes؛ dropped=${droppedAudioChunks.get()}؛ interrupted=${interruptionCount.get()}؛ AEC=${if (echoCancelerAvailable) "on" else "off"}؛ underruns=$underruns")
            emitState(State.STOPPED)
        }, "GeminiLiveCleanup").start()
    }

    private fun joinWorker(thread: Thread?) {
        if (thread == null || thread === Thread.currentThread()) return
        while (thread.isAlive) runCatching { thread.join() }
    }

    private sealed interface EncodedEntry {
        val generation: Int
        data class Payload(val payload: String, override val generation: Int) : EncodedEntry
        data class End(override val generation: Int) : EncodedEntry
    }

    private class EncodedAudioQueue(private val maxChars: Int) {
        private val lock = Object()
        private val entries = ArrayDeque<EncodedEntry>()
        private var queuedChars = 0
        fun offer(payload: String, generation: Int): Boolean = synchronized(lock) {
            if (payload.length > maxChars || queuedChars + payload.length > maxChars || entries.size >= MAX_AUDIO_QUEUE_ITEMS - 1) return@synchronized false
            entries.addLast(EncodedEntry.Payload(payload, generation))
            queuedChars += payload.length
            lock.notifyAll()
            true
        }
        fun finishReply(generation: Int) = synchronized(lock) {
            if (entries.size < MAX_AUDIO_QUEUE_ITEMS) {
                entries.addLast(EncodedEntry.End(generation))
                lock.notifyAll()
            }
        }
        fun take(timeoutMs: Long): EncodedEntry? = synchronized(lock) {
            if (entries.isEmpty()) lock.wait(timeoutMs)
            val entry = entries.pollFirst() ?: return@synchronized null
            if (entry is EncodedEntry.Payload) queuedChars -= entry.payload.length
            entry
        }
        fun hasItems(): Boolean = synchronized(lock) { entries.isNotEmpty() }
        fun clear() = synchronized(lock) { entries.clear(); queuedChars = 0; lock.notifyAll() }
    }

    internal class PlaybackQueue(private val maxBytes: Int) {
        enum class Kind { CHUNK, END_REPLY, INTERRUPT, OUTPUT_MUTED, OUTPUT_ENABLED }
        data class Event(val kind: Kind, val bytes: ByteArray? = null, val generation: Int = 0)
        private val lock = Object()
        private val events = ArrayDeque<Event>()
        private var queuedBytes = 0
        fun offer(bytes: ByteArray, generation: Int): Boolean = synchronized(lock) {
            if (bytes.size > maxBytes || queuedBytes + bytes.size > maxBytes || events.size >= MAX_AUDIO_QUEUE_ITEMS - 1) return@synchronized false
            events.addLast(Event(Kind.CHUNK, bytes, generation))
            queuedBytes += bytes.size
            lock.notifyAll()
            true
        }
        fun finishReply(generation: Int) = synchronized(lock) {
            if (events.size < MAX_AUDIO_QUEUE_ITEMS) {
                events.addLast(Event(Kind.END_REPLY, generation = generation))
                lock.notifyAll()
            }
        }
        fun interrupt() = synchronized(lock) {
            events.clear()
            queuedBytes = 0
            events.addLast(Event(Kind.INTERRUPT))
            lock.notifyAll()
        }
        fun setOutputEnabled(enabled: Boolean) = synchronized(lock) {
            events.clear()
            queuedBytes = 0
            events.addLast(Event(if (enabled) Kind.OUTPUT_ENABLED else Kind.OUTPUT_MUTED))
            lock.notifyAll()
        }
        fun take(timeoutMs: Long): Event? = synchronized(lock) {
            if (events.isEmpty()) lock.wait(timeoutMs)
            val event = events.pollFirst() ?: return@synchronized null
            if (event.kind == Kind.CHUNK) queuedBytes -= event.bytes?.size ?: 0
            event
        }
        fun hasItems(): Boolean = synchronized(lock) { events.isNotEmpty() }
        fun clear() = synchronized(lock) { events.clear(); queuedBytes = 0; lock.notifyAll() }
    }

    companion object {
        private const val SETUP_TIMEOUT_MS = 20_000L
        private const val WS_ENDPOINT = "https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        internal const val INPUT_RATE = 16_000
        internal const val OUTPUT_RATE = 24_000
        private const val PCM16_MONO_BYTES_PER_SAMPLE = 2
        internal const val PREBUFFER_MS = 200L
        internal const val PREBUFFER_BYTES = OUTPUT_RATE * PCM16_MONO_BYTES_PER_SAMPLE * PREBUFFER_MS.toInt() / 1000
        internal const val OUTPUT_WRITE_MODE = AudioTrack.WRITE_BLOCKING
        private const val MAX_QUEUED_AUDIO_BYTES = OUTPUT_RATE * PCM16_MONO_BYTES_PER_SAMPLE * 4
        private const val MAX_ENCODED_AUDIO_CHARS = MAX_QUEUED_AUDIO_BYTES * 4 / 3
        private const val MAX_AUDIO_QUEUE_ITEMS = 64

        internal fun calculatedOutputBufferBytes(minBufferSize: Int): Int =
            maxOf(minBufferSize * 4, OUTPUT_RATE * PCM16_MONO_BYTES_PER_SAMPLE * 400 / 1000)

        internal fun shouldFlushOnPlaybackEvent(kind: PlaybackQueue.Kind): Boolean =
            kind == PlaybackQueue.Kind.INTERRUPT
    }
}

/** Pure device-routing policy kept separate from Android service side effects. */
internal object LiveAudioPolicy {
    enum class Route { COMMUNICATION_HEADSET, BUILTIN_SPEAKER, SYSTEM_DEFAULT }

    fun isCommunicationHeadset(type: Int): Boolean = when (type) {
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_HEARING_AID,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_USB_HEADSET -> true
        // Explicitly reject one-way endpoints even if a platform reports them as outputs.
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLE_BROADCAST,
        AudioDeviceInfo.TYPE_USB_DEVICE -> false
        else -> false
    }

    fun eligibleCommunicationTypes(types: Collection<Int>): List<Int> = types.filter(::isCommunicationHeadset)

    fun chooseRoute(types: Collection<Int>, preferClearSpeaker: Boolean = true): Route = when {
        eligibleCommunicationTypes(types).isNotEmpty() -> Route.COMMUNICATION_HEADSET
        preferClearSpeaker -> Route.BUILTIN_SPEAKER
        else -> Route.SYSTEM_DEFAULT
    }
}

/** Saturating PCM16 gain transform; it bounds gain to 100–180% and soft-clips peaks without overflow. */
internal object LiveAudioGain {
    const val MIN_PERCENT = 100
    const val MAX_PERCENT = 180

    fun clampPercent(percent: Int): Int = percent.coerceIn(MIN_PERCENT, MAX_PERCENT)

    fun apply(pcm: ByteArray, requestedPercent: Int): ByteArray {
        val percent = clampPercent(requestedPercent)
        if (percent == MIN_PERCENT) return pcm
        val result = pcm.copyOf()
        var index = 0
        while (index + 1 < pcm.size) {
            val unsigned = (pcm[index].toInt() and 0xff) or ((pcm[index + 1].toInt() and 0xff) shl 8)
            val sample = if (unsigned >= 0x8000) unsigned - 0x1_0000 else unsigned
            val amplified = sample.toDouble() * percent / 100.0 / 32768.0
            val magnitude = kotlin.math.abs(amplified)
            val clippedMagnitude = if (magnitude <= 0.8) magnitude else 0.8 + 0.2 * (1.0 - kotlin.math.exp(-((magnitude - 0.8) / 0.2)))
            val normalized = if (amplified < 0) -clippedMagnitude else clippedMagnitude
            val output = (normalized * 32768.0).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            result[index] = output.toByte()
            result[index + 1] = (output shr 8).toByte()
            index += 2
        }
        return result
    }
}
