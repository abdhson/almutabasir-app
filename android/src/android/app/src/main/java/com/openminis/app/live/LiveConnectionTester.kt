package com.openminis.app.live

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** A no-input check: full Setup, wait for setupComplete, then one minimal retry after 1007. */
class LiveConnectionTester(
    client: OkHttpClient? = null,
    private val endpoint: HttpUrl = "https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent".toHttpUrl(),
    private val timeoutMs: Long = 15_000L,
) {
    private val client: OkHttpClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { client ?: liveClient() }

    suspend fun test(
        apiKey: String,
        model: String,
        audio: Boolean = false,
        thinkingLevel: String = LiveProtocol.THINKING_AUTO,
    ): ConnectionCheckResult = withContext(Dispatchers.IO) {
        require(apiKey.isNotBlank()) { "مفتاح Gemini غير مضاف" }
        val fullSetup = LiveProtocol.setup(model, audio, thinkingLevel)
        val full = testOnce(apiKey, model, fullSetup)
        val fullAttempt = "Setup الكامل (${LiveProtocol.setupSummary(fullSetup, apiKey)}): ${full.safeMessage}"
        if (full.success || full.code != 1007) return@withContext full.copy(attempts = listOf(fullAttempt) + full.attempts)

        val minimalSetup = LiveProtocol.minimalSetup(model)
        val minimal = testOnce(apiKey, model, minimalSetup)
        val attempts = listOf(
            fullAttempt,
            "Setup الأدنى (${LiveProtocol.setupSummary(minimalSetup, apiKey)}): ${minimal.safeMessage}",
        ) + full.attempts + minimal.attempts
        if (minimal.success) {
            ConnectionCheckResult(
                true,
                "فشل Setup الكامل (1007)، لكن Setup الأدنى نجح واستلم setupComplete؛ راجع توافق خيارات التفكير أو التفريغ الصوتي.",
                1007,
                attempts,
            )
        } else {
            ConnectionCheckResult(false, "فشل Setup الكامل (1007) وSetup الأدنى: ${minimal.safeMessage}", minimal.code ?: 1007, attempts)
        }
    }

    private suspend fun testOnce(apiKey: String, model: String, setup: org.json.JSONObject): ConnectionCheckResult {
        val result = CompletableDeferred<ConnectionCheckResult>()
        val terminalHandled = AtomicBoolean(false)
        val socketRef = AtomicReference<WebSocket?>()
        val frameNotes = java.util.concurrent.CopyOnWriteArrayList<String>()
        fun finish(value: ConnectionCheckResult) {
            if (terminalHandled.compareAndSet(false, true)) {
                val notes = frameNotes.toList()
                result.complete(if (notes.isEmpty()) value else value.copy(
                    safeMessage = value.safeMessage + " — تشخيص الإطارات: " + notes.joinToString("؛ "),
                    attempts = value.attempts + notes,
                ))
            }
        }
        val request = liveWebSocketRequest(endpoint, apiKey)
        val socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!webSocket.send(setup.toString())) {
                    finish(ConnectionCheckResult(false, "تعذر إرسال إعداد فحص الاتصال"))
                    webSocket.close(1000, "check_send_failed")
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                consumeFrame(text.toByteArray(Charsets.UTF_8), "نصي", apiKey, frameNotes, ::finish, webSocket)
            }

            override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
                consumeFrame(bytes.toByteArray(), "ثنائي", apiKey, frameNotes, ::finish, webSocket)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val code = response?.code
                finish(ConnectionCheckResult(false, when (code) {
                    401, 403 -> GeminiModelRepository.messageForHttpStatus(code)
                    429 -> GeminiModelRepository.messageForHttpStatus(code)
                    else -> "تعذر إكمال فحص WebSocket${code?.let { " (HTTP $it)" } ?: ""}"
                }, code))
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                finish(ConnectionCheckResult(false, LiveDiagnostics.websocketClose(code, reason, apiKey), code))
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (code != 1000) finish(ConnectionCheckResult(false, LiveDiagnostics.websocketClose(code, reason, apiKey), code))
            }
        })
        socketRef.set(socket)
        return try {
            withTimeout(timeoutMs) { result.await() }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            ConnectionCheckResult(false, "انتهت مهلة فحص WebSocket قبل استلام setupComplete")
        } finally {
            socketRef.get()?.let { ws ->
                if (result.isCompleted) ws.close(1000, "connectivity_check_finished") else ws.cancel()
            }
        }
    }

    private fun consumeFrame(
        bytes: ByteArray,
        type: String,
        apiKey: String,
        frameNotes: MutableList<String>,
        finish: (ConnectionCheckResult) -> Unit,
        webSocket: WebSocket,
    ) {
        when (val frame = LiveProtocol.decodeBinaryFrame(bytes)) {
            is LiveProtocol.DecodedServerFrame.Message -> consumeMessage(frame.value, apiKey, finish, webSocket)
            is LiveProtocol.DecodedServerFrame.JsonArray -> recordFrameNote(frameNotes, "إطار $type يحوي JSON array لا غلاف Bidi (الطول ${bytes.size} بايت؛ العناصر ${frame.length})")
            is LiveProtocol.DecodedServerFrame.Invalid -> recordFrameNote(frameNotes, "تجاهل إطار $type غير JSON (الطول ${bytes.size} بايت؛ ${frame.reason})")
        }
    }

    private fun recordFrameNote(notes: MutableList<String>, note: String) {
        if (notes.size < 8) notes.add(note.take(200))
    }

    private fun consumeMessage(
        message: org.json.JSONObject,
        apiKey: String,
        finish: (ConnectionCheckResult) -> Unit,
        webSocket: WebSocket,
    ) {
        if (LiveProtocol.isSetupComplete(message)) {
            finish(ConnectionCheckResult(true, "استلمنا setupComplete من WebSocket"))
            webSocket.close(1000, "connectivity_check_complete")
            return
        }
        val error = message.optJSONObject("error") ?: return
        val code = error.optInt("code").takeIf { it > 0 }
        val safeMessage = LiveDiagnostics.redact(error.optString("message"), apiKey)
        val generic = when (code) {
            401, 403 -> GeminiModelRepository.messageForHttpStatus(code)
            429 -> GeminiModelRepository.messageForHttpStatus(code)
            1007 -> "رفض الخادم إعداد النموذج (1007)؛ تحقق من عائلة النموذج وخيارات Setup"
            else -> "رفض الخادم فحص الاتصال${code?.let { " ($it)" } ?: ""}"
        }
        val detail = safeMessage.takeIf(String::isNotBlank)?.let { " — سبب الخادم: $it" }.orEmpty()
        finish(ConnectionCheckResult(false, LiveDiagnostics.redact(generic + detail), code))
        webSocket.close(1000, "connectivity_check_error")
    }

    companion object {
        fun liveClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .pingInterval(30, TimeUnit.SECONDS)
            .build()
    }
}

data class ConnectionCheckResult(
    val success: Boolean,
    val safeMessage: String,
    val code: Int? = null,
    val attempts: List<String> = emptyList(),
)

/** HttpUrl supports HTTP(S); OkHttp upgrades an HTTPS request to WSS internally. */
internal fun liveWebSocketRequest(endpoint: HttpUrl, apiKey: String): Request {
    require(apiKey.isNotBlank()) { "Gemini API key is empty" }
    require(endpoint.isHttps) { "Gemini Live requires TLS" }
    return Request.Builder()
        .url(endpoint.newBuilder().addQueryParameter("key", apiKey).build())
        .build()
}
