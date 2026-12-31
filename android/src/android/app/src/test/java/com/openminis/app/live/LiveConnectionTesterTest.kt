package com.openminis.app.live

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

class LiveConnectionTesterTest {
    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var endpoint: okhttp3.HttpUrl
    private val serverSockets = CopyOnWriteArrayList<WebSocket>()

    @Before fun setUp() {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        server = MockWebServer()
        server.useHttps(serverTls.sslSocketFactory(), false)
        server.start()
        client = OkHttpClient.Builder()
            .sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
        endpoint = server.url("/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent")
            .newBuilder().scheme("https").host("localhost").build()
    }

    @After fun tearDown() {
        serverSockets.forEach { it.cancel() }
        server.shutdown()
    }

    @Test fun websocketRequestUsesTlsAndSendsKeyOnlyAsQueryForProtocolHandshake() {
        val request = liveWebSocketRequest(endpoint, "dummy-test-key")
        assertEquals("https", request.url.scheme)
        assertTrue(request.url.isHttps)
        assertEquals("/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent", request.url.encodedPath)
        assertEquals("dummy-test-key", request.url.queryParameter("key"))
        assertTrue(request.header("x-goog-api-key") == null)
    }

    @Test fun websocketRequestRejectsNonTlsEndpoint() {
        val error = runCatching { liveWebSocketRequest("http://example.test/live".toHttpUrl(), "dummy-test-key") }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }

    @Test fun decodesBinarySetupCompleteAndReportsRejectedFrameLengthWithoutFailingCheck() = runBlocking {
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                serverSockets += webSocket
                webSocket.send("noise".encodeUtf8())
                webSocket.send("{\"setupComplete\":{}}".encodeUtf8())
            }
        }))
        val result = LiveConnectionTester(client, endpoint, timeoutMs = 3_000).test(
            apiKey = "dummy-test-key",
            model = "gemini-live-1",
        )
        assertTrue(result.safeMessage, result.success)
        assertTrue("binary frame diagnostics must include safe type and length", result.safeMessage.contains("إطار ثنائي غير JSON") && result.safeMessage.contains("5 بايت"))
        assertTrue(result.attempts.any { it.contains("Setup الكامل") && it.contains("responseModalities=AUDIO") })
        assertFalse(result.attempts.joinToString(" ").contains("dummy-test-key"))
    }

    @Test fun retriesExactlyOnceWithMinimalSetupAfter1007AndReportsBothAttempts() = runBlocking {
        val fullSetupSeen = AtomicReference<JSONObject?>()
        val minimalSetupSeen = AtomicReference<JSONObject?>()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                serverSockets += webSocket
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                fullSetupSeen.set(JSONObject(text).getJSONObject("setup"))
                webSocket.send("""{"error":{"code":1007,"message":"Invalid Setup field; https://example.test/debug?key=dummy-test-key"}}""")
            }
        }))
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                serverSockets += webSocket
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                minimalSetupSeen.set(JSONObject(text).getJSONObject("setup"))
                webSocket.send("{\"setupComplete\":{}}".encodeUtf8())
            }
        }))

        val result = LiveConnectionTester(client, endpoint, timeoutMs = 3_000).test(
            apiKey = "dummy-test-key",
            model = "gemini-live-1",
            audio = true,
            thinkingLevel = "HIGH",
        )
        assertTrue(result.safeMessage, result.success)
        assertEquals(1007, result.code)
        assertEquals(2, result.attempts.count { it.startsWith("Setup ") })
        assertTrue(result.attempts.any { it.contains("Setup الكامل") && it.contains("thinkingLevel=HIGH") })
        assertTrue(result.attempts.any { it.contains("Setup الأدنى") && it.contains("thinkingLevel=محذوف") })
        assertFalse(result.attempts.joinToString(" ").contains("dummy-test-key"))
        assertFalse(result.attempts.joinToString(" ").contains("example.test"))
        val full = fullSetupSeen.get()
        val minimal = minimalSetupSeen.get()
        assertNotNull(full)
        assertNotNull(minimal)
        assertTrue(full!!.has("tools"))
        assertTrue(full.has("inputAudioTranscription"))
        assertEquals(setOf("model", "generationConfig"), minimal!!.keys().asSequence().toSet())
        assertEquals(setOf("responseModalities"), minimal.getJSONObject("generationConfig").keys().asSequence().toSet())
        assertEquals(2, server.requestCount)
    }
}
