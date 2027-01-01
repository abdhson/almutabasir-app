package app.phonedive

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.ParcelFileDescriptor
import android.speech.RecognizerIntent
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.Closeable

/**
 * Hardware Acoustic Echo Canceler (AEC) pipe for Android 13+ `SpeechRecognizer` (`EXTRA_AUDIO_SOURCE`).
 * Keeps one `VOICE_COMMUNICATION` `AudioRecord` + `AcousticEchoCanceler` warm across utterances so the
 * echo filter stays trained even while YouTube/music/TTS plays out loud, without modifying global audio mode.
 */
@TargetApi(33)
internal class NativeEchoInput private constructor(
    private val recorder: AudioRecord,
    private val effect: AcousticEchoCanceler,
    private val onFailure: (String) -> Unit,
    private val onRead: () -> Unit,
) : Closeable {

    companion object {
        private const val RATE = 16_000
        private const val FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        private const val TAG = "DirectControl"

        @SuppressLint("MissingPermission")
        fun open(onFailure: (String) -> Unit, onRead: () -> Unit): NativeEchoInput {
            check(AcousticEchoCanceler.isAvailable()) { "no device echo canceler" }
            val minimum = AudioRecord.getMinBufferSize(RATE, CHANNEL, FORMAT)
            check(minimum > 0) { "unsupported microphone format" }
            val mic = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(RATE)
                        .setChannelMask(CHANNEL)
                        .setEncoding(FORMAT)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minimum, 6400))
                .build()
            var aec: AcousticEchoCanceler? = null
            try {
                aec = checkNotNull(AcousticEchoCanceler.create(mic.audioSessionId)) { "echo filter unavailable" }
                if (!aec.enabled) aec.enabled = true
                check(aec.enabled) { "echo filter disabled" }
                mic.startRecording()
                check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "microphone unavailable" }
                L.i(TAG, "Native AEC enabled (session=${mic.audioSessionId})")
                return NativeEchoInput(mic, aec, onFailure, onRead).also { it.start() }
            } catch (e: Exception) {
                runCatching { aec?.release() }
                runCatching { mic.release() }
                throw e
            }
        }
    }

    @Volatile private var closed = false
    private var reader: ParcelFileDescriptor? = null
    private var writer: ParcelFileDescriptor? = null
    private var confirmed = false
    @Volatile var consumed = false
        private set

    @Synchronized
    fun attach(intent: Intent) {
        detach()
        consumed = false
        confirmed = false
        val pair = ParcelFileDescriptor.createPipe()
        reader = pair[0]
        writer = pair[1]
        runCatching {
            val flags = Os.fcntlInt(writer!!.fileDescriptor, OsConstants.F_GETFL, 0)
            Os.fcntlInt(writer!!.fileDescriptor, OsConstants.F_SETFL, flags or OsConstants.O_NONBLOCK)
        }
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, reader)
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, FORMAT)
        intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE)
    }

    @Synchronized
    fun detach() {
        runCatching { writer?.close() }
        runCatching { reader?.close() }
        writer = null
        reader = null
    }

    private fun start() {
        val worker = Thread({
            val buf = ByteArray(1280) // 40ms @ 16kHz 16-bit mono
            var writtenTotal = 0
            while (!closed) {
                val n = recorder.read(buf, 0, buf.size)
                if (n < 0) {
                    if (!closed) onFailure("AudioRecord read error $n")
                    break
                }
                if (n == 0) continue
                val fd = synchronized(this) { writer?.fileDescriptor } ?: continue
                try {
                    val wrote = Os.write(fd, buf, 0, n)
                    if (wrote > 0) {
                        writtenTotal += wrote
                        // Once the recognizer drains beyond the initial kernel pipe fill, we know it consumes AEC audio.
                        if (!confirmed && writtenTotal > 24_576) {
                            confirmed = true
                            consumed = true
                            onRead()
                        }
                    }
                } catch (e: ErrnoException) {
                    if (e.errno == OsConstants.EAGAIN) {
                        // Consumer hasn't drained pipe yet — drop frame without blocking the echo loop.
                    } else if (e.errno == OsConstants.EPIPE || e.errno == OsConstants.EBADF) {
                        detach()
                    }
                } catch (_: Exception) {
                    detach()
                }
            }
        }, "PhoneDive-NativeAEC")
        worker.isDaemon = true
        worker.start()
    }

    override fun close() {
        if (closed) return
        closed = true
        detach()
        runCatching { recorder.stop() }
        runCatching { effect.release() }
        runCatching { recorder.release() }
    }
}

/**
 * Self-speech echo guard: filters out PhoneDive's own TTS words picked up by the microphone
 * while letting real user interruptions ("stop", "wait", "no, the second one") pass immediately.
 */
object EchoFilter {
    private const val SHARE = 0.6

    fun isEcho(heard: String, spoken: String): Boolean {
        val words = Words.norm(heard).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val said = Words.norm(spoken).split(' ').filter { it.isNotEmpty() }.toSet()
        if (said.isEmpty()) return false
        val shared = words.count { it in said }
        return shared >= SHARE * words.size
    }

    /** Delayed echo needs a multi-word phrase match so short fresh commands ("stop", "back") stay instant. */
    fun isDelayedEcho(heard: String, spoken: String): Boolean {
        val words = Words.norm(heard).split(' ').filter { it.isNotEmpty() }
        val said = Words.norm(spoken).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty() || said.isEmpty()) return false
        if (words == said) return true
        if (words.size < 3 || words.size > said.size) return false
        for (i in 0..(said.size - words.size)) {
            if (said.subList(i, i + words.size) == words) return true
        }
        return false
    }

    /** Two replies conveying nearly the same text (avoids repeating spoken feedback). */
    fun sameMessage(a: String, b: String): Boolean {
        val x = Words.norm(a).split(' ').filter { it.isNotEmpty() }.toSet()
        val y = Words.norm(b).split(' ').filter { it.isNotEmpty() }.toSet()
        if (x.isEmpty() || y.isEmpty()) return false
        val common = x.intersect(y).size
        return common >= 0.7 * minOf(x.size, y.size)
    }
}
