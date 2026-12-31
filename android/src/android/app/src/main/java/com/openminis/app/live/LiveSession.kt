package com.openminis.app.live

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Base64
import androidx.core.content.ContextCompat
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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
) {
    interface Listener {
        fun onState(state: State)
        fun onText(text: String)
        fun onInputText(text: String) {}
        fun onToolCall(call: LiveProtocol.FunctionCall)
        fun onToolCallCancellation(ids: List<String>)
        fun onError(message: String)
    }
    enum class State { CONNECTING, ACTIVE, STOPPING, STOPPED }

    private val running = AtomicBoolean(false)
    private val setupReady = SetupCompleteGate()
    private val microphoneMuted = AtomicBoolean(false)
    private val cleanupStarted = AtomicBoolean(false)
    private val firstFrameSent = AtomicBoolean(false)
    private val firstAudioSent = AtomicBoolean(false)
    private val firstAudioReceived = AtomicBoolean(false)
    private val closeReported = CloseEventGate()
    private val handler = Handler(Looper.getMainLooper())
    private val inactivity = InactivityGuard()
    private val playbackQueue = LinkedBlockingQueue<ByteArray>(24)
    @Volatile private var client: OkHttpClient? = null
    @Volatile private var socket: WebSocket? = null
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var audioThread: Thread? = null
    @Volatile private var player: AudioTrack? = null
    @Volatile private var playbackThread: Thread? = null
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
                    if (!ws.send(setup.toString())) {
                        fail("تعذر إرسال إعداد جلسة Gemini")
                    }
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

                override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                    handleClose(code, reason)
                }

                override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                    handleClose(code, reason)
                }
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
                LiveProtocol.inputTranscriptionText(message)?.let {
                    emitMain { listener.onInputText(it) }
                }
                if (LiveProtocol.isRoboticsTextModel(model)) {
                    LiveProtocol.modelTurnText(message).forEach { text -> emitMain { listener.onText(text) } }
                }
            if (content.optBoolean("interrupted")) playbackQueue.clear()
            content.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                for (i in 0 until parts.length()) {
                    val data = parts.optJSONObject(i)?.optJSONObject("inlineData")?.optString("data") ?: continue
                    if (audioEnabled) runCatching {
                        Base64.decode(data, Base64.DEFAULT).takeIf { it.isNotEmpty() }?.let { chunk ->
                            if (playbackQueue.offer(chunk) && firstAudioReceived.compareAndSet(false, true)) {
                                onDiagnostic("استُلم أول إطار صوتي من Gemini")
                            }
                        }
                    }
                }
            }
        }
        LiveProtocol.functionCalls(message).forEach { call ->
            onDiagnostic("استُلم طلب أداة: ${call.name.take(40)}")
            emitMain { listener.onToolCall(call) }
        }
        LiveProtocol.cancelledToolCallIds(message).takeIf { it.isNotEmpty() }?.let { ids ->
            onDiagnostic("ألغى الخادم ${ids.size} طلب أداة؛ لن يُرسل طلب إلغاء عكسي")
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

    fun sendToolResponse(call: LiveProtocol.FunctionCall, response: JSONObject) {
        if (!running.get() || !setupReady.isReady()) return
        inactivity.markInput()
        socket?.send(LiveProtocol.toolResponse(call.id, call.name, response).toString())
    }

    fun requestScreenFrameAfterAction() { screenCapture?.requestFrameAfterAction() }

    fun toggleMicrophone(): Boolean {
        if (!audioEnabled || !running.get()) return false
        val nowMuted = !microphoneMuted.get()
        microphoneMuted.set(nowMuted)
        return nowMuted
    }

    private fun startAudio() {
        Thread({
            var createdPlayer: AudioTrack? = null
            var createdRecorder: AudioRecord? = null
            try {
                val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                if (min <= 0) throw IllegalStateException("invalid_audio_buffer")
                createdPlayer = AudioTrack.Builder()
                    .setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(24000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(min * 4)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                if (createdPlayer.state != AudioTrack.STATE_INITIALIZED) throw IllegalStateException("audio_track_uninitialized")
                createdPlayer.play()
                createdRecorder = AudioRecord(MediaRecorder.AudioSource.MIC, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 2)
                if (createdRecorder.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("audio_record_uninitialized")
                createdRecorder.startRecording()
                if (createdRecorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw IllegalStateException("audio_record_not_recording")
                if (!running.get()) throw InterruptedException("session_stopped")
                player = createdPlayer
                recorder = createdRecorder
                val output = createdPlayer
                playbackThread = Thread({
                    while (running.get() || playbackQueue.isNotEmpty()) {
                        val chunk = runCatching { playbackQueue.poll(250, TimeUnit.MILLISECONDS) }.getOrNull() ?: continue
                        runCatching { output.write(chunk, 0, chunk.size, AudioTrack.WRITE_BLOCKING) }
                    }
                }, "GeminiLivePlayback").apply { start() }
                audioThread = Thread({
                    val input = createdRecorder
                    val buffer = ByteArray(min)
                    while (running.get()) {
                        val read = try { input.read(buffer, 0, buffer.size) } catch (_: Exception) { break }
                        if (read > 0 && !microphoneMuted.get() && setupReady.isReady()) {
                            inactivity.markInput()
                            if (socket?.send(LiveProtocol.pcm16k(buffer.copyOf(read)).toString()) == true && firstAudioSent.compareAndSet(false, true)) {
                                onDiagnostic("أُرسل أول إطار صوت PCM 16kHz عبر WebSocket")
                            }
                        } else if (read < 0) {
                            onDiagnostic("توقف قارئ الميكروفون؛ رمز القراءة $read")
                            break
                        }
                    }
                }, "GeminiLiveAudio").apply { start() }
                onDiagnostic("بدأ بث PCM 16kHz بعد setupComplete")
            } catch (security: SecurityException) {
                runCatching { createdRecorder?.release() }
                runCatching { createdPlayer?.release() }
                onDiagnostic("رفض Android إذن الميكروفون (SecurityException)")
                fail("تعذر تشغيل الميكروفون؛ تحقق من الإذن")
            } catch (_: Exception) {
                runCatching { createdRecorder?.release() }
                runCatching { createdPlayer?.release() }
                if (running.get()) fail("تعذر تهيئة الصوت؛ تحقق من الميكروفون وأعد المحاولة")
            }
        }, "GeminiLiveAudioInit").start()
    }

    private fun fail(message: String) {
        emitMain { listener.onError(message) }
        stop()
    }

    private fun emitState(state: State) = emitMain { listener.onState(state) }
    private fun emitMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else handler.post(action)
    }

    /** Stop is idempotent; update UI immediately and release blocking resources off the caller thread. */
    fun stop() {
        if (!running.compareAndSet(true, false)) return
        emitState(State.STOPPING)
        handler.removeCallbacks(inactivityCheck)
        handler.removeCallbacks(setupTimeout)
        playbackQueue.clear()
        Thread({
            if (!cleanupStarted.compareAndSet(false, true)) return@Thread
            if (receiverRegistered) runCatching { context.unregisterReceiver(receiver) }
            receiverRegistered = false
            runCatching { recorder?.stop() }
            runCatching { recorder?.release() }
            recorder = null
            runCatching { audioThread?.join(1_000L) }
            audioThread = null
            runCatching { player?.pause() }
            runCatching { player?.flush() }
            runCatching { player?.stop() }
            runCatching { player?.release() }
            player = null
            runCatching { playbackThread?.join(1_000L) }
            playbackThread = null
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
            emitState(State.STOPPED)
        }, "GeminiLiveCleanup").start()
    }

    companion object {
        private const val SETUP_TIMEOUT_MS = 20_000L
        private const val WS_ENDPOINT = "https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    }
}
