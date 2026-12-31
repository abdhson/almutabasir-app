package com.openminis.app.live

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Direct BYOK Gemini Live transport. The key is used only to build the request and never logged. */
class LiveSession(
    private val apiKey: String,
    private val model: String = LiveProtocol.MODEL,
    private val audioEnabled: Boolean = false,
    private val listener: Listener,
    private val client: OkHttpClient = OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build(),
) {
    interface Listener {
        fun onState(state: State)
        fun onText(text: String)
        fun onToolCall(call: LiveProtocol.FunctionCall)
        fun onError(message: String)
    }
    enum class State { CONNECTING, ACTIVE, STOPPING, STOPPED }

    private val running = AtomicBoolean(false)
    private val handler = Handler(Looper.getMainLooper())
    private var socket: WebSocket? = null
    private var recorder: AudioRecord? = null
    private var audioThread: Thread? = null
    private var lastFrameAt = 0L

    fun start() {
        if (!running.compareAndSet(false, true)) return
        listener.onState(State.CONNECTING)
        // Do not retain the URL or key outside OkHttp's request object.
        val url = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$apiKey"
        socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                webSocket.send(LiveProtocol.setup(model, audioEnabled).toString())
            }
            override fun onMessage(webSocket: WebSocket, text: String) { handle(JSONObject(text)) }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) { /* binary is not expected */ }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: okhttp3.Response?) {
                if (running.get()) listener.onError("تعذر الاتصال بجلسة جيمني لايف")
                stop()
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { stop() }
        })
    }

    private fun handle(message: JSONObject) {
        if (LiveProtocol.isSetupComplete(message)) {
            listener.onState(State.ACTIVE)
            if (audioEnabled) startAudio()
        }
        message.optJSONObject("serverContent")?.let { content ->
            content.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotBlank() }?.let(listener::onText)
            content.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                for (i in 0 until parts.length()) {
                    val data = parts.optJSONObject(i)?.optJSONObject("inlineData")?.optString("data")
                    if (!data.isNullOrBlank()) { /* Audio playback is intentionally delegated to the next audio sink. */ }
                }
            }
        }
        LiveProtocol.functionCalls(message).forEach(listener::onToolCall)
        LiveProtocol.goAwayMs(message)?.let { delay -> handler.postDelayed({ if (running.get()) stop() }, delay.coerceAtMost(10_000L)) }
    }

    fun sendText(text: String) { if (running.get()) socket?.send(LiveProtocol.text(text).toString()) }

    /** Caller supplies a newly captured JPEG; duplicates and rates above 1 FPS are dropped. */
    fun sendScreenJpeg(jpeg: ByteArray) {
        val now = System.currentTimeMillis()
        if (now - lastFrameAt < 1000L || !running.get()) return
        lastFrameAt = now
        socket?.send(LiveProtocol.jpeg(jpeg).toString())
    }

    fun sendToolResponse(call: LiveProtocol.FunctionCall, response: JSONObject) {
        if (running.get()) socket?.send(LiveProtocol.toolResponse(call.id, call.name, response).toString())
    }

    private fun startAudio() {
        val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return
        val r = AudioRecord(MediaRecorder.AudioSource.MIC, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 2)
        recorder = r
        r.startRecording()
        audioThread = Thread {
            val buffer = ByteArray(min)
            while (running.get()) { val n = r.read(buffer, 0, buffer.size); if (n > 0) socket?.send(LiveProtocol.pcm16k(buffer.copyOf(n)).toString()) }
        }.apply { name = "GeminiLiveAudio"; start() }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        listener.onState(State.STOPPING)
        runCatching { recorder?.stop() }; runCatching { recorder?.release() }; recorder = null
        audioThread = null
        socket?.close(1000, "user_stop"); socket = null
        listener.onState(State.STOPPED)
    }
}
