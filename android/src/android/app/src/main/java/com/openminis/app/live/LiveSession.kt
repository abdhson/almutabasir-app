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
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class LiveSession(
    private val context: Context,
    private val apiKey: String,
    private val model: String = LiveProtocol.MODEL,
    private val audioEnabled: Boolean = false,
    private val thinkingLevel: String = "MINIMAL",
    private val inactivityTimeoutMs: Long = LiveProtocol.INACTIVITY_TIMEOUT_MS,
    private val screenCapture: LiveScreenCapture? = null,
    private val listener: Listener,
    private val client: OkHttpClient = OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build(),
) {
    interface Listener {
        fun onState(state: State)
        fun onText(text: String)
        fun onToolCall(call: LiveProtocol.FunctionCall)
        fun onToolCallCancellation(ids: List<String>)
        fun onError(message: String)
    }
    enum class State { CONNECTING, ACTIVE, STOPPING, STOPPED }
    private val running = AtomicBoolean(false)
    private val microphoneMuted = AtomicBoolean(false)
    private val handler = Handler(Looper.getMainLooper())
    private val inactivity = InactivityGuard()
    private var socket: WebSocket? = null
    private var recorder: AudioRecord? = null
    private var audioThread: Thread? = null
    private var player: AudioTrack? = null
    private val receiver = object : BroadcastReceiver() { override fun onReceive(c: Context?, i: Intent?) { if (i?.action == Intent.ACTION_SCREEN_OFF) stop() } }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        listener.onState(State.CONNECTING)
        context.registerReceiver(receiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        val url = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=$apiKey"
        socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: okhttp3.Response) { ws.send(LiveProtocol.setup(model, audioEnabled, thinkingLevel).toString()); inactivity.markInput() }
            override fun onMessage(ws: WebSocket, text: String) { inactivity.markInput(); handle(JSONObject(text)) }
            override fun onMessage(ws: WebSocket, bytes: ByteString) { inactivity.markInput() }
            override fun onFailure(ws: WebSocket, t: Throwable, response: okhttp3.Response?) { if (running.get()) listener.onError("تعذر الاتصال بجلسة جيمني لايف"); stop() }
            override fun onClosed(ws: WebSocket, code: Int, reason: String) { stop() }
        })
        handler.post(inactivityCheck)
    }
    private val inactivityCheck = object : Runnable { override fun run() { if (!running.get()) return; if (inactivity.expired(inactivityTimeoutMs)) stop() else handler.postDelayed(this, 5_000L) } }
    private fun handle(message: JSONObject) {
        if (LiveProtocol.isSetupComplete(message)) { listener.onState(State.ACTIVE); if (audioEnabled) startAudio() }
        message.optJSONObject("serverContent")?.let { content ->
            content.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotBlank() }?.let(listener::onText)
            content.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                for (i in 0 until parts.length()) {
                    val data = parts.optJSONObject(i)?.optJSONObject("inlineData")?.optString("data") ?: continue
                    runCatching { Base64.decode(data, Base64.DEFAULT).let { audio -> player?.write(audio, 0, audio.size) } }
                }
            }
        }
        LiveProtocol.functionCalls(message).forEach(listener::onToolCall)
        LiveProtocol.cancelledToolCallIds(message).takeIf { it.isNotEmpty() }?.let(listener::onToolCallCancellation)
        LiveProtocol.goAwayMs(message)?.let { delay -> handler.postDelayed({ if (running.get()) stop() }, delay.coerceAtMost(10_000L)) }
    }
    fun sendText(text: String) { if (running.get()) { inactivity.markInput(); socket?.send(LiveProtocol.text(text).toString()) } }
    fun sendScreenJpeg(jpeg: ByteArray) { if (running.get()) { inactivity.markInput(); socket?.send(LiveProtocol.jpeg(jpeg).toString()) } }
    fun sendToolResponse(call: LiveProtocol.FunctionCall, response: JSONObject) { if (running.get()) { inactivity.markInput(); socket?.send(LiveProtocol.toolResponse(call.id, call.name, response).toString()) } }
    fun requestScreenFrameAfterAction() { screenCapture?.requestFrameAfterAction() }
    fun toggleMicrophone(): Boolean {
        if (!audioEnabled || !running.get()) return false
        val muted = !microphoneMuted.getAndSet(!microphoneMuted.get())
        if (muted) socket?.send(LiveProtocol.audioStreamEnd().toString())
        return muted
    }

    private fun startAudio() {
        val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return
        player = AudioTrack.Builder().setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build()).setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(24000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()).setBufferSizeInBytes(min * 4).setTransferMode(AudioTrack.MODE_STREAM).build().also { it.play() }
        recorder = AudioRecord(MediaRecorder.AudioSource.MIC, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 2).also { it.startRecording() }
        audioThread = Thread {
            val r = recorder ?: return@Thread
            val buffer = ByteArray(min)
            while (running.get()) {
                val n = r.read(buffer, 0, buffer.size)
                if (n > 0 && !microphoneMuted.get()) socket?.send(LiveProtocol.pcm16k(buffer.copyOf(n)).toString())
            }
        }.apply { name = "GeminiLiveAudio"; start() }
    }
    fun stop() {
        if (!running.compareAndSet(true, false)) return
        listener.onState(State.STOPPING); handler.removeCallbacks(inactivityCheck)
        runCatching { context.unregisterReceiver(receiver) }
        runCatching { recorder?.stop() }; runCatching { recorder?.release() }; recorder = null
        audioThread?.interrupt(); audioThread = null
        runCatching { player?.stop() }; runCatching { player?.release() }; player = null
        screenCapture?.close()
        socket?.let { runCatching { it.close(1000, "user_stop") }; runCatching { it.cancel() } }; socket = null
        listener.onState(State.STOPPED)
    }
}
