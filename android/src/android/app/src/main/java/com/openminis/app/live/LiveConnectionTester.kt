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
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** A no-input connectivity check: send setup, wait for setupComplete, then close with code 1000. */
class LiveConnectionTester(
    client: OkHttpClient? = null,
    private val endpoint: HttpUrl = "https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent".toHttpUrl(),
    private val timeoutMs: Long = 15_000L,
) {
    private val client: OkHttpClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { client ?: liveClient() }

    suspend fun test(apiKey: String, model: String): ConnectionCheckResult = withContext(Dispatchers.IO) {
        require(apiKey.isNotBlank()) { "مفتاح Gemini غير مضاف" }
        val result = CompletableDeferred<ConnectionCheckResult>()
        val socketRef = AtomicReference<WebSocket?>()
        val request = liveWebSocketRequest(endpoint, apiKey)
        val socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!webSocket.send(LiveProtocol.setup(model = model).toString())) {
                    result.complete(ConnectionCheckResult(false, "تعذر إرسال إعداد فحص الاتصال"))
                    webSocket.close(1000, "check_send_failed")
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val message = runCatching { JSONObject(text) }.getOrNull() ?: return
                if (LiveProtocol.isSetupComplete(message)) {
                    result.complete(ConnectionCheckResult(true, "الاتصال صالح واستلمنا setupComplete"))
                    webSocket.close(1000, "connectivity_check_complete")
                    return
                }
                val error = message.optJSONObject("error") ?: return
                val code = error.optInt("code").takeIf { it > 0 }
                result.complete(ConnectionCheckResult(false, errorMessage(code, error.optString("message"))))
                webSocket.close(1000, "connectivity_check_error")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val code = response?.code
                result.complete(ConnectionCheckResult(false, when (code) {
                    401, 403 -> GeminiModelRepository.messageForHttpStatus(code)
                    429 -> GeminiModelRepository.messageForHttpStatus(code)
                    else -> "تعذر إكمال فحص WebSocket${code?.let { " (HTTP $it)" } ?: ""}"
                }, code))
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!result.isCompleted) result.complete(ConnectionCheckResult(false, closeMessage(code), code))
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (code != 1000 && !result.isCompleted) result.complete(ConnectionCheckResult(false, closeMessage(code), code))
            }
        })
        socketRef.set(socket)
        try {
            withTimeout(timeoutMs) { result.await() }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            ConnectionCheckResult(false, "انتهت مهلة فحص WebSocket قبل استلام setupComplete")
        } finally {
            socketRef.get()?.let { ws ->
                if (result.isCompleted) ws.close(1000, "connectivity_check_finished") else ws.cancel()
            }
        }
    }

    private fun errorMessage(code: Int?, serverMessage: String): String {
        val generic = when (code) {
            401, 403 -> GeminiModelRepository.messageForHttpStatus(code)
            429 -> GeminiModelRepository.messageForHttpStatus(code)
            1007 -> "رفض الخادم إعداد النموذج (1007)؛ تحقق من توافق Bidi وإعدادات AUDIO والتفكير"
            else -> "رفض الخادم فحص الاتصال${code?.let { " ($it)" } ?: ""}"
        }
        // Keep diagnostic text deliberately generic; never surface server URLs or request details.
        return if (serverMessage.contains("1007", ignoreCase = true) && code == null) "$generic (1007)" else generic
    }

    private fun closeMessage(code: Int): String = when (code) {
        1007 -> "رفض الخادم إعداد النموذج (1007)؛ تحقق من توافق Bidi وإعدادات AUDIO والتفكير"
        1008 -> "أغلق الخادم الاتصال لسياسة أو مهلة خمول (1008)"
        1006 -> "انقطع WebSocket قبل الإغلاق الطبيعي (1006)"
        else -> "أُغلق اتصال فحص WebSocket بالرمز $code قبل اكتمال الإعداد"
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

data class ConnectionCheckResult(val success: Boolean, val safeMessage: String, val code: Int? = null)

/**
 * HttpUrl supports only HTTP(S); OkHttp's WebSocket implementation upgrades an HTTPS request
 * to WSS internally. Do not call HttpUrl.Builder.scheme("wss") (it throws on OkHttp 4.12).
 */
internal fun liveWebSocketRequest(endpoint: HttpUrl, apiKey: String): Request {
    require(apiKey.isNotBlank()) { "Gemini API key is empty" }
    require(endpoint.isHttps) { "Gemini Live requires TLS" }
    return Request.Builder()
        .url(endpoint.newBuilder().addQueryParameter("key", apiKey).build())
        .build()
}
