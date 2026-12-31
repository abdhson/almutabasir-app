package com.openminis.app.live

import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class LiveModelCatalogTest {
    private lateinit var server: MockWebServer

    @Before fun startServer() {
        server = MockWebServer()
        server.start()
    }

    @After fun stopServer() { server.shutdown() }

    @Test fun fetchesEveryPageUsesHeaderAndClassifiesAllModels() = runBlocking {
        server.enqueue(MockResponse().setBody("""
            {"models":[
              {"name":"models/gemini-live-1","displayName":"Gemini Live 1","inputTokenLimit":1000},
              {"name":"models/gemini-transcribe-live-1","displayName":"Gemini Transcribe Live","supportedGenerationMethods":["bidiGenerateContent"]},
              {"name":"models/gemini-3.5-live-translate-preview","displayName":"Gemini 3.5 Live Translate","supportedGenerationMethods":["bidiGenerateContent"]},
              {"name":"models/gemini-robotics-er-2-streaming-preview","displayName":"Gemini Robotics ER 2","supportedGenerationMethods":["generateContent"]},
              {"name":"models/gemini-2.5-flash","displayName":"Gemini 2.5 Flash","supportedGenerationMethods":["generateContent"]}
            ],"nextPageToken":"page-secret-independent"}
        """.trimIndent()))
        server.enqueue(MockResponse().setBody("""
            {"models":[
              {"name":"models/gemini-4-live","displayName":"Gemini 4 Live","inputTokenLimit":2000,"supportedGenerationMethods":["bidiGenerateContent"]},
              {"name":"models/gemini-live-duplex-1","displayName":"Live Duplex","supportedGenerationMethods":["bidiGenerateContent"]},
              {"name":"models/gemini-4-live-translate","displayName":"Gemini 4 Live Translate","supportedGenerationMethods":["bidiGenerateContent"]}
            ]}
        """.trimIndent()))

        val catalog = GeminiModelRepository(
            client = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build(),
            endpoint = server.url("/v1beta/models"),
        ).fetch("test-key-do-not-log")

        assertEquals(8, catalog.models.size)
        assertEquals(setOf("gemini-live-1", "gemini-4-live"), catalog.liveModels.map { it.id }.toSet())
        assertEquals(listOf("gemini-transcribe-live-1"), catalog.transcriptionModels.map { it.id })
        assertEquals(listOf("gemini-3.5-live-translate-preview", "gemini-4-live-translate"), catalog.translationModels.map { it.id })
        assertEquals(listOf("gemini-robotics-er-2-streaming-preview"), catalog.roboticsModels.map { it.id })
        assertTrue(catalog.isSelectableModel("gemini-robotics-er-2-streaming-preview"))
        assertTrue(catalog.restModels.any { it.id == "gemini-2.5-flash" })
        assertTrue(catalog.interactionsModels.any { it.id == "gemini-live-duplex-1" })
        assertEquals("gemini-live-1", catalog.defaultLiveModel())

        val first = server.takeRequest(1, TimeUnit.SECONDS)!!
        val second = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("test-key-do-not-log", first.getHeader("x-goog-api-key"))
        assertEquals("test-key-do-not-log", second.getHeader("x-goog-api-key"))
        assertTrue(first.path!!.contains("pageSize=100"))
        assertFalse(first.path!!.contains("test-key-do-not-log"))
        assertTrue(second.path!!.contains("pageToken=page-secret-independent"))
        assertFalse(second.path!!.contains("test-key-do-not-log"))
        assertEquals(catalog.models.map { it.id }.toSet(), GeminiModelCatalog.fromJson(catalog.toJson())!!.models.map { it.id }.toSet())
    }

    @Test fun stopsSafelyAtTenPagesAndMarksTruncation() = runBlocking {
        repeat(10) { index ->
            server.enqueue(MockResponse().setBody("""{"models":[{"name":"models/m$index","supportedGenerationMethods":["generateContent"]}],"nextPageToken":"p${index + 1}"}"""))
        }
        val catalog = GeminiModelRepository(
            client = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build(),
            endpoint = server.url("/v1beta/models"),
        ).fetch("test-key")
        assertEquals(10, catalog.models.size)
        assertTrue(catalog.truncatedAtPageLimit)
        assertEquals(10, server.requestCount)
    }

    @Test fun reportsHttpAuthorizationAndQuotaFailuresWithoutResponseBody() = runBlocking {
        for (status in listOf(401, 403, 429)) {
            server.enqueue(MockResponse().setResponseCode(status).setBody("secret echoes should not surface"))
            val failure = runCatching {
                GeminiModelRepository(endpoint = server.url("/v1beta/models")).fetch("secret-key")
            }.exceptionOrNull() as ModelApiException
            assertEquals(status, failure.httpStatus)
            if (status == 429) assertTrue(failure.safeMessage.contains("حصة")) else assertTrue(failure.safeMessage.contains("غير صالح"))
            assertFalse(failure.safeMessage.contains("secret"))
        }
    }

    @Test fun executesHttpCallOffTheCallingThread() = runBlocking {
        server.enqueue(MockResponse().setBody("{\"models\":[]}"))
        val caller = Thread.currentThread()
        val observedOffCallerThread = AtomicBoolean(false)
        val client = OkHttpClient.Builder().eventListenerFactory {
            object : EventListener() {
                override fun callStart(call: Call) {
                    observedOffCallerThread.set(Thread.currentThread() !== caller)
                }
            }
        }.build()
        GeminiModelRepository(client = client, endpoint = server.url("/v1beta/models")).fetch("test-key")
        assertTrue("HTTP call must run on Dispatchers.IO", observedOffCallerThread.get())
    }
}
