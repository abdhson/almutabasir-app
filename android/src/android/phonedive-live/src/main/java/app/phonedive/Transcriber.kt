package app.phonedive

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.log10
import kotlin.math.sqrt

private val STT_NOISE_LABELS = setOf(
    "small noise", "noise", "background noise", "static", "silence", "inaudible", "unintelligible",
    "music", "applause", "cough", "coughing", "sigh", "breathing", "laughter", "clicking",
)

/** Drops non-speech Gemini STT sound descriptions (e.g. "[music]", "(background noise)", "small noise"). */
internal fun cleanSttNoiseLabel(raw: String): String {
    val t = raw.trim()
    if (t.isEmpty()) return ""
    if ((t.startsWith("[") && t.endsWith("]")) || (t.startsWith("(") && t.endsWith(")"))) {
        val inner = t.substring(1, t.length - 1).trim().lowercase(Locale.US)
        if (inner in STT_NOISE_LABELS || inner.contains("noise") || inner.contains("music") || inner.contains("silence")) return ""
    }
    val lower = t.lowercase(Locale.US).trimEnd('.', '!', '?')
    if (lower in STT_NOISE_LABELS) return ""
    return t
}

/**
 * Speech probability for one 32 ms frame, from the Silero VAD model (MIT) on ONNX Runtime.
 * If the model does not load, a simple energy gate replaces it.
 */
class SileroVad(private val context: Context) {
    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var failed = false
    private val state = FloatArray(2 * 128)
    private val window = FloatArray(CONTEXT + FRAME) // The model needs the last 64 samples of the frame before.
    private var noise = 120.0

    @Synchronized
    private fun load(): Boolean {
        if (session != null) return true
        if (failed) return false
        return runCatching {
            val t0 = SystemClock.uptimeMillis()
            val e = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            val bytes = context.assets.open("vad/silero_vad.onnx").use { it.readBytes() }
            session = e.createSession(bytes, opts)
            env = e
            L.i(TAG, "Silero VAD loaded in ${SystemClock.uptimeMillis() - t0} ms")
            true
        }.getOrElse {
            failed = true
            L.w(TAG, "Silero VAD load failed, using the energy gate: ${it.message}")
            false
        }
    }

    @Synchronized
    fun reset() {
        state.fill(0f)
        window.fill(0f)
    }

    /** [frame] has 512 samples of 16 kHz audio. [rms] is the level of the same frame. */
    @Synchronized
    fun prob(frame: ShortArray, rms: Double): Float {
        if (!load()) return energy(rms)
        val e = env!!
        val s = session!!
        System.arraycopy(window, FRAME, window, 0, CONTEXT)
        for (i in 0 until FRAME) window[CONTEXT + i] = frame[i] / 32768f
        return runCatching {
            OnnxTensor.createTensor(e, FloatBuffer.wrap(window), longArrayOf(1, (CONTEXT + FRAME).toLong())).use { x ->
                OnnxTensor.createTensor(e, FloatBuffer.wrap(state), longArrayOf(2, 1, 128)).use { st ->
                    OnnxTensor.createTensor(e, LongBuffer.wrap(longArrayOf(16000L)), longArrayOf()).use { sr ->
                        s.run(mapOf("input" to x, "state" to st, "sr" to sr)).use { res ->
                            @Suppress("UNCHECKED_CAST")
                            val next = res[1].value as Array<Array<FloatArray>>
                            System.arraycopy(next[0][0], 0, state, 0, 128)
                            System.arraycopy(next[1][0], 0, state, 128, 128)
                            @Suppress("UNCHECKED_CAST")
                            (res[0].value as Array<FloatArray>)[0][0]
                        }
                    }
                }
            }
        }.getOrElse {
            failed = true
            session = null
            L.w(TAG, "Silero VAD run failed, using the energy gate: ${it.message}")
            energy(rms)
        }
    }

    private fun energy(rms: Double): Float {
        if (rms < noise * 2) noise = noise * 0.95 + rms * 0.05
        return if (rms > maxOf(noise * 3, 300.0)) 1f else 0f
    }

    companion object {
        const val FRAME = 512
        private const val CONTEXT = 64
        private const val TAG = "DirectControl"
    }
}

/**
 * Streaming speech-to-text for Arabic and English in one sentence.
 *
 * The app records 16 kHz audio and finds speech on the phone with [SileroVad]. It streams each utterance to
 * `gemini-transcribe-live-1` on the Live API in manual activity mode, so the server returns one final text for the
 * full utterance. The app decides the end of speech: [Prefs.pauseMs] of silence, or the release of push-to-talk.
 */
class GeminiTranscriber(private val context: Context, private val prefs: Prefs, private val cb: Callbacks) {
    /** All callbacks run on the main thread. */
    interface Callbacks {
        fun sttSpeechStart()
        fun sttPartial(text: String)
        fun sttFinal(text: String)
        fun sttLevel(level: Float)
        fun sttSpeechEnd()
        fun sttResumeListening() {}
        fun sttNoSpeech()
        fun sttFailed(reason: String)
    }

    private val main = Handler(Looper.getMainLooper())
    private val vad = SileroVad(context)
    private val lock = Any()
    @Volatile private var run: Run? = null

    val active get() = run != null

    /**
     * @param continuous keep listening after each final text. If false, the run ends with the first final text.
     * @param hold push-to-talk is down: the utterance starts now and ends at [endNow].
     * @param noSpeechMs stop with [Callbacks.sttNoSpeech] when no speech starts in this time. 0 means no limit.
     * @param testPcm read this 16 kHz mono PCM file as if it came from the microphone.
     */
    fun start(continuous: Boolean, hold: Boolean, noSpeechMs: Long, vocabulary: List<String>, testPcm: File? = null) {
        val key = prefs.geminiKey
        if (key.isNullOrBlank()) { main.post { cb.sttFailed("no Gemini key") }; return }
        val r = Run(key, continuous, hold, noSpeechMs, vocabulary, testPcm)
        synchronized(lock) {
            stop()
            run = r
        }
        r.connect()
        Thread({ loop(r) }, "PhoneDive-STT").start()
    }

    /** Push-to-talk released: end the utterance now. */
    fun endNow() { run?.let { it.hold = false; it.endRequested = true } }

    /** Stop without a result. No callback follows. */
    fun stop() {
        synchronized(lock) {
            val r = run ?: return
            run = null
            r.cancelled = true
            r.alive = false
        }
    }

    fun release() = stop()

    private class Ev(val sock: Int, val kind: Int, val text: String = "", val extra: String = "")

    private inner class Run(
        val key: String,
        val continuous: Boolean,
        @Volatile var hold: Boolean,
        val noSpeechMs: Long,
        val vocabulary: List<String>,
        val testPcm: File?,
    ) {
        @Volatile var alive = true
        @Volatile var cancelled = false
        @Volatile var endRequested = false
        @Volatile var ws: WebSocket? = null
        @Volatile var sock = 0
        val events = LinkedBlockingQueue<Ev>()

        fun connect() {
            val id = ++sock
            val url = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta." +
                "GenerativeService.BidiGenerateContent?key=$key"
            ws = Http.cloud.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(setupFrame()) }
                override fun onMessage(webSocket: WebSocket, text: String) = parse(text)
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) = parse(bytes.utf8())
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    events.offer(Ev(id, CLOSED, "$code ${reason.take(160)}".trim()))
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    events.offer(Ev(id, CLOSED, "connection failed: ${t.javaClass.simpleName} ${t.message.orEmpty().take(120)}"))
                }

                private fun parse(raw: String) {
                    val msg = runCatching { JSONObject(raw) }.getOrNull() ?: return
                    if (msg.has("setupComplete")) { events.offer(Ev(id, READY)); return }
                    val sc = msg.optJSONObject("serverContent")
                    sc?.optJSONObject("interimInputTranscription")?.optStringOrNull("text")?.let { events.offer(Ev(id, INTERIM, it)) }
                    sc?.optJSONObject("inputTranscription")?.let {
                        events.offer(Ev(id, FINAL, it.optStringOrNull("text").orEmpty(), it.optStringOrNull("languageCode").orEmpty()))
                    }
                    val done = sc?.optBoolean("generationComplete") == true || sc?.optBoolean("turnComplete") == true ||
                        msg.optJSONObject("voiceActivity")?.optString("type") == "ACTIVITY_END"
                    if (done) events.offer(Ev(id, TURN_DONE))
                }
            })
        }

        private fun setupFrame(): String {
            val transcription = JSONObject()
            if (vocabulary.isNotEmpty()) transcription.put("customVocabulary", JSONArray(vocabulary))
            val setup = JSONObject()
                .put("model", "models/${prefs.sttModel}")
                .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("TEXT")))
                .put("inputAudioTranscription", transcription)
                .put("realtimeInputConfig", JSONObject()
                    .put("automaticActivityDetection", JSONObject().put("disabled", true)))
            return JSONObject().put("setup", setup).toString()
        }
    }

    private fun post(r: Run, block: () -> Unit) = main.post { if (!r.cancelled) block() }

    private fun loop(r: Run) {
        val startedAt = SystemClock.uptimeMillis()
        val src: Source? = r.testPcm?.let { FileSource(it) } ?: openMic(r)
        if (src == null) {
            if (!r.cancelled) fail(r, "microphone is not available")
            cleanup(r, null)
            return
        }
        vad.reset()
        val pauseMs = prefs.pauseMs
        val frame = ShortArray(SileroVad.FRAME)
        val preRoll = ArrayDeque<ShortArray>(PRE_ROLL_FRAMES + 1)
        val clip = ArrayList<ShortArray>(256)
        val batch = ByteBuffer.allocate(SileroVad.FRAME * 2 * FRAMES_PER_MESSAGE).order(ByteOrder.LITTLE_ENDIAN)
        val outbox = ArrayList<String>()
        var ready = false
        var readyAt = 0L
        var connectStartedAt = startedAt
        var consecutiveReconnectFails = 0
        var lastKeepAliveAt = startedAt
        var micOpen = true
        var state = WAITING
        var waitingSince = startedAt
        var speechRun = 0
        var silenceFrames = 0
        var speechEndShown = false
        var turnStartAt = 0L
        var endSentAt = 0L
        var turnDoneAt = 0L
        var emptyFinalStreak = 0
        var firstInterimAt = 0L
        var peak = 0.0
        var partial = ""
        var lang = ""
        val finals = StringBuilder()
        var frameCount = 0

        fun send(json: String) { if (ready) r.ws?.send(json) else outbox += json }
        fun flushBatch() {
            if (batch.position() == 0) return
            val b64 = Base64.encodeToString(batch.array(), 0, batch.position(), Base64.NO_WRAP)
            send("{\"realtimeInput\":{\"audio\":{\"data\":\"$b64\",\"mimeType\":\"audio/pcm;rate=16000\"}}}")
            batch.clear()
        }
        fun sendAudio(f: ShortArray) {
            for (s in f) batch.putShort(s)
            if (!batch.hasRemaining()) flushBatch()
            clip += f
        }
        fun beginTurn(now: Long) {
            state = SPEECH
            turnStartAt = now
            turnDoneAt = 0L
            silenceFrames = 0
            speechEndShown = false
            firstInterimAt = 0L
            peak = 0.0
            partial = ""
            lang = ""
            finals.setLength(0)
            clip.clear()
            send("{\"realtimeInput\":{\"activityStart\":{}}}")
            for (f in preRoll) sendAudio(f)
            preRoll.clear()
            post(r) { cb.sttSpeechStart() }
        }
        fun endTurn(now: Long, why: String) {
            flushBatch()
            send("{\"realtimeInput\":{\"activityEnd\":{}}}")
            endSentAt = now
            state = AWAIT
            L.d(TAG, "stt: end of speech ($why) after ${now - turnStartAt} ms, ready=$ready")
            if (!speechEndShown) post(r) { cb.sttSpeechEnd() }
        }
        /** @return true when the run must end. */
        fun finishTurn(now: Long, timedOut: Boolean): Boolean {
            val finalStr = finals.toString().trim()
            val usedPartial = finalStr.isEmpty() && partial.isNotBlank()
            val rawText = (if (finalStr.isNotEmpty()) finalStr else partial).trim().removeSuffix(".").trim()
            val text = cleanSttNoiseLabel(rawText)
            val clipName = saveClip(clip)
            L.i(TAG, "stt gemini: \"$rawText\"${if (rawText.isNotEmpty() && text.isEmpty()) " (filtered noise)" else ""}" +
                "${if (usedPartial) " (fallback partial)" else ""} " +
                "(lang=${lang.ifEmpty { "?" }}, speech ${endSentAt - turnStartAt} ms, " +
                "pause $pauseMs ms, first partial ${if (firstInterimAt > 0) firstInterimAt - turnStartAt else -1} ms, " +
                "final +${now - endSentAt} ms${if (timedOut) " TIMEOUT" else ""}, " +
                "peak rms ${peak.toInt()}, clip $clipName)")
            state = WAITING
            turnDoneAt = 0L
            speechRun = 0
            r.endRequested = false
            vad.reset()
            if (finalStr.isNotEmpty()) {
                emptyFinalStreak = 0
            } else if (usedPartial || peak >= 2000.0) {
                emptyFinalStreak++
            }
            // If the WebSocket stops delivering final inputTranscription frames (wedged session), recycle it cleanly.
            if (r.continuous && ready && emptyFinalStreak >= 2) {
                L.w(TAG, "stt: $emptyFinalStreak consecutive turns without final inputTranscription -> reconnecting socket")
                emptyFinalStreak = 0
                ready = false
                connectStartedAt = now
                outbox.clear()
                runCatching { r.ws?.close(1000, "reset") }
                r.connect()
            }
            if (text.isEmpty()) {
                // Do not immediately kill the mic on a brief click/breath/background sound — keep waiting until noSpeechMs expires!
                if (r.continuous) {
                    waitingSince = now
                    post(r) { cb.sttResumeListening() }
                    return false
                }
                if (r.noSpeechMs > 0 && now - waitingSince > r.noSpeechMs) {
                    post(r) { cb.sttNoSpeech() }
                    return true
                }
                post(r) { cb.sttResumeListening() }
                return false
            }
            waitingSince = now
            post(r) { cb.sttFinal(text) }
            if (!r.continuous) { src.close(); micOpen = false }
            return !r.continuous
        }
        /** @return true when the run must end. */
        fun handle(ev: Ev, now: Long): Boolean {
            if (ev.sock != r.sock) return false
            when (ev.kind) {
                READY -> {
                    ready = true
                    readyAt = now
                    lastKeepAliveAt = now
                    consecutiveReconnectFails = 0
                    L.d(TAG, "stt: connected in ${now - connectStartedAt} ms, ${outbox.size} queued messages")
                    for (m in outbox) r.ws?.send(m)
                    outbox.clear()
                }
                INTERIM -> if (state != WAITING && ev.text.isNotBlank() && ev.text != partial) {
                    if (firstInterimAt == 0L) firstInterimAt = now
                    partial = ev.text
                    val shown = partial.trim()
                    post(r) { cb.sttPartial(shown) }
                }
                FINAL -> if (state != WAITING && ev.text.isNotBlank()) {
                    if (finals.isNotEmpty()) finals.append(' ')
                    finals.append(ev.text.trim())
                    if (ev.extra.isNotEmpty()) lang = ev.extra
                    if (state == AWAIT && turnDoneAt > 0L) return finishTurn(now, timedOut = false)
                }
                TURN_DONE -> if (state == AWAIT) {
                    if (finals.isNotBlank() || partial.isBlank()) {
                        return finishTurn(now, timedOut = false)
                    }
                    // Give a trailing inputTranscription up to 350ms to arrive before falling back to partial.
                    if (turnDoneAt == 0L) turnDoneAt = now
                }
                CLOSED -> {
                    L.w(TAG, "stt: socket closed (${ev.text}), state=$state, ready=$ready")
                    if (state == AWAIT && (finals.isNotBlank() || partial.isNotBlank())) {
                        if (finishTurn(now, timedOut = true)) return true
                    }
                    // Seamless always-on mic: healthy sockets that close while idle (e.g. Google's ~120s timeout)
                    // reconnect cleanly across the whole session (up to 3 consecutive failures before falling back).
                    if (state == WAITING && ((ready && now - readyAt > 3000) || (r.continuous && consecutiveReconnectFails < 3))) {
                        consecutiveReconnectFails = if (ready && now - readyAt > 3000) 0 else consecutiveReconnectFails + 1
                        ready = false
                        connectStartedAt = now
                        runCatching { r.ws?.close(1000, "reconnect") }
                        r.connect()
                    } else {
                        fail(r, ev.text)
                        return true
                    }
                }
            }
            return false
        }

        try {
            while (r.alive) {
                val now0 = SystemClock.uptimeMillis()
                var end = false
                while (!end) { val ev = r.events.poll() ?: break; end = handle(ev, now0) }
                if (end || !r.alive) break
                if (!ready && now0 - connectStartedAt > SETUP_TIMEOUT_MS) {
                    if (r.continuous && state == WAITING && consecutiveReconnectFails < 3) {
                        consecutiveReconnectFails++
                        connectStartedAt = now0
                        L.w(TAG, "stt: reconnect setup timed out (attempt $consecutiveReconnectFails/3), retrying")
                        runCatching { r.ws?.close(1000, "retry") }
                        r.connect()
                    } else {
                        fail(r, "no answer from the server in $SETUP_TIMEOUT_MS ms")
                        break
                    }
                }
                if (state == WAITING && ready && r.continuous && now0 - lastKeepAliveAt >= 45_000L) {
                    lastKeepAliveAt = now0
                    r.ws?.send("{\"realtimeInput\":{\"audio\":{\"data\":\"$SILENT_FRAME_PCM\",\"mimeType\":\"audio/pcm;rate=16000\"}}}")
                }
                if (state == AWAIT && turnDoneAt > 0L && now0 - turnDoneAt >= FINAL_GRACE_MS) {
                    if (finishTurn(now0, timedOut = false)) break
                }
                if (state == AWAIT && now0 - endSentAt > FINAL_TIMEOUT_MS) { if (finishTurn(now0, timedOut = true)) break }

                if (!micOpen) {
                    val ev = r.events.poll(40, TimeUnit.MILLISECONDS) ?: continue
                    if (handle(ev, SystemClock.uptimeMillis())) break
                    continue
                }
                if (src.read(frame) < frame.size) { if (r.alive) fail(r, "microphone read failed"); break }
                if (!r.alive) break
                val now = SystemClock.uptimeMillis()
                var sum = 0.0
                for (s in frame) sum += s.toDouble() * s
                val rms = sqrt(sum / frame.size)
                if (++frameCount % 2 == 0) {
                    val level = (((20 * log10(maxOf(rms, 1.0) / 32768.0)) + 60) / 4).toFloat().coerceIn(-2f, 10f)
                    post(r) { cb.sttLevel(level) }
                }
                val p = vad.prob(frame, rms)
                when (state) {
                    WAITING, AWAIT -> {
                        preRoll.addLast(frame.copyOf())
                        if (preRoll.size > PRE_ROLL_FRAMES) preRoll.removeFirst()
                        if (state == WAITING) {
                            speechRun = if (p >= START_PROB) speechRun + 1 else 0
                            if (speechRun >= START_FRAMES || r.hold) beginTurn(now)
                            else if (r.noSpeechMs > 0 && now - waitingSince > r.noSpeechMs) {
                                L.d(TAG, "stt: no speech in ${r.noSpeechMs} ms")
                                post(r) { cb.sttNoSpeech() }
                                break
                            }
                        }
                    }
                    SPEECH -> {
                        sendAudio(frame.copyOf())
                        if (rms > peak) peak = rms
                        if (p >= END_PROB) {
                            silenceFrames = 0
                            if (speechEndShown) {
                                speechEndShown = false
                                post(r) { cb.sttSpeechStart() }
                            }
                        } else silenceFrames++
                        val silenceMs = silenceFrames * FRAME_MS
                        if (!r.hold && !speechEndShown && silenceMs >= 400) {
                            speechEndShown = true
                            post(r) { cb.sttSpeechEnd() }
                        }
                        when {
                            r.endRequested -> endTurn(now, "push-to-talk released")
                            !r.hold && silenceMs >= pauseMs -> endTurn(now, "silence $silenceMs ms")
                            now - turnStartAt > MAX_TURN_MS -> endTurn(now, "maximum length")
                        }
                    }
                }
            }
        } catch (e: Exception) {
            L.w(TAG, "stt: loop error: ${e.message}")
            if (r.alive) fail(r, "internal error")
        } finally {
            cleanup(r, src)
        }
    }

    private fun fail(r: Run, reason: String) {
        r.alive = false
        post(r) { cb.sttFailed(reason) }
    }

    private fun cleanup(r: Run, src: Source?) {
        r.alive = false
        runCatching { src?.close() }
        runCatching { r.ws?.close(1000, null) }
        synchronized(lock) { if (run === r) run = null }
    }

    // ---- Audio sources ----

    private interface Source {
        /** Blocks until [buf] is full. Returns the number of samples, or less than the size on an error. */
        fun read(buf: ShortArray): Int
        fun close()
    }

    @SuppressLint("MissingPermission")
    private fun openMic(r: Run): Source? {
        val rate = 16000
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        // The wake word or the Android recognizer can hold the microphone for a moment. Try again a few times.
        for (attempt in 0 until 6) {
            if (!r.alive) return null
            val rec = runCatching {
                AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf * 2, SileroVad.FRAME * 16))
            }.getOrNull()
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) {
                val started = runCatching { rec.startRecording(); rec.recordingState == AudioRecord.RECORDSTATE_RECORDING }
                    .getOrDefault(false)
                if (started) return MicSource(rec)
            }
            runCatching { rec?.release() }
            runCatching { Thread.sleep(150) }
        }
        return null
    }

    private class MicSource(private val rec: AudioRecord) : Source {
        private var closed = false
        override fun read(buf: ShortArray): Int {
            var got = 0
            while (got < buf.size) {
                val n = rec.read(buf, got, buf.size - got)
                if (n <= 0) return got
                got += n
            }
            return got
        }
        @Synchronized override fun close() {
            if (closed) return
            closed = true
            runCatching { rec.stop() }
            runCatching { rec.release() }
        }
    }

    /** Plays a PCM file at real-time speed, then silence. For tests without a voice. */
    private class FileSource(file: File) : Source {
        private val pcm: ShortArray = file.readBytes().let { bytes ->
            ShortArray(bytes.size / 2).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
        }
        private var pos = 0
        private var next = SystemClock.uptimeMillis()
        override fun read(buf: ShortArray): Int {
            next += buf.size * 1000L / 16000
            val wait = next - SystemClock.uptimeMillis()
            if (wait > 0) Thread.sleep(wait)
            for (i in buf.indices) buf[i] = if (pos < pcm.size) pcm[pos++] else 0
            return buf.size
        }
        override fun close() {}
    }

    // ---- A debug build keeps the last utterances as WAV files, so a wrong text can be traced. A public build saves no voice. ----

    private fun saveClip(frames: List<ShortArray>): String {
        if (!BuildConfig.DEBUG) {
            // Remove what an older version saved.
            File(context.filesDir, "stt").takeIf { it.exists() }?.deleteRecursively()
            return "off"
        }
        if (frames.isEmpty()) return "none"
        return runCatching {
            val dir = File(context.filesDir, "stt").apply { mkdirs() }
            val name = SimpleDateFormat("MMdd-HHmmss", Locale.US).format(Date()) + ".wav"
            val samples = frames.sumOf { it.size }
            val data = ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN)
            data.put("RIFF".toByteArray()).putInt(36 + samples * 2).put("WAVEfmt ".toByteArray())
                .putInt(16).putShort(1).putShort(1).putInt(16000).putInt(32000).putShort(2).putShort(16)
                .put("data".toByteArray()).putInt(samples * 2)
            for (f in frames) for (s in f) data.putShort(s)
            RandomAccessFile(File(dir, name), "rw").use { it.setLength(0); it.write(data.array()) }
            dir.listFiles()?.sortedByDescending { it.name }?.drop(KEEP_CLIPS)?.forEach { it.delete() }
            name
        }.getOrDefault("save failed")
    }

    companion object {
        private const val TAG = "DirectControl"
        private const val READY = 0
        private const val INTERIM = 1
        private const val FINAL = 2
        private const val TURN_DONE = 3
        private const val CLOSED = 4
        private const val WAITING = 0
        private const val SPEECH = 1
        private const val AWAIT = 2
        private const val FRAME_MS = 32
        private const val FRAMES_PER_MESSAGE = 3   // 96 ms of audio in one message
        private const val PRE_ROLL_FRAMES = 16     // 512 ms before the detected start of speech
        private const val START_PROB = 0.5f
        private const val END_PROB = 0.35f
        private const val START_FRAMES = 3         // 96 ms of speech starts an utterance
        private const val SETUP_TIMEOUT_MS = 4000L
        private const val FINAL_GRACE_MS = 350L
        private const val FINAL_TIMEOUT_MS = 4000L
        private const val MAX_TURN_MS = 60_000L
        private const val KEEP_CLIPS = 10
        private val SILENT_FRAME_PCM = Base64.encodeToString(ByteArray(3200), Base64.NO_WRAP)
    }
}
