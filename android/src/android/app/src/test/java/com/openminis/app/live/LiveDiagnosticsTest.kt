package com.openminis.app.live

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveDiagnosticsTest {
    @Test fun translatesAuthorizationQuotaWebsocketAndPermissionErrors() {
        assertTrue(LiveDiagnostics.httpStatus(401).contains("غير صالح"))
        assertTrue(LiveDiagnostics.httpStatus(403).contains("غير صالح"))
        assertTrue(LiveDiagnostics.httpStatus(429).contains("حصة"))
        assertTrue(LiveDiagnostics.websocketClose(1007).contains("Bidi"))
        assertTrue(LiveDiagnostics.websocketClose(1008).contains("خمول"))
        assertTrue(LiveDiagnostics.securityException().contains("SecurityException"))
    }

    @Test fun diagnosticRedactionNeverReturnsCredentialOrRequestUrl() {
        val key = "dummy-test-credential-12345"
        val source = "failed wss://example.test/connect?key=$key x-goog-api-key: $key Bearer $key"
        val safe = LiveDiagnostics.redact(source, key)
        assertFalse(safe.contains(key))
        assertFalse(safe.contains("example.test"))
        assertTrue(safe.contains("مخفي"))
    }
}
