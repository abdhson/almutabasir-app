package com.openminis.app.live

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveConnectionTesterTest {
    @Test fun websocketRequestUsesTlsHttpUrlSchemeAndGoogleEndpoint() {
        val request = liveWebSocketRequest(
            "https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
                .toHttpUrl(),
            "dummy-test-key",
        )

        assertEquals("https", request.url.scheme)
        assertTrue(request.url.isHttps)
        assertEquals(
            "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent",
            request.url.encodedPath,
        )
        assertEquals("dummy-test-key", request.url.queryParameter("key"))
        assertNull(request.header("x-goog-api-key"))
    }

    @Test fun websocketRequestRejectsNonTlsEndpoint() {
        val error = runCatching {
            liveWebSocketRequest("http://example.test/live".toHttpUrl(), "dummy-test-key")
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
    }
}
