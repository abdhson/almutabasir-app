package io.github.nanomuse.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayRequestPolicyTest {
    @Test fun `login entry points always use the VPS`() {
        assertEquals(
            RelayRequestPolicy.VPS_AUTH_BASE,
            RelayRequestPolicy.baseFor("/v1/auth/login", false, "https://legacy.example"),
        )
        assertEquals(
            RelayRequestPolicy.VPS_AUTH_BASE,
            RelayRequestPolicy.baseFor("/v1/auth/code", false, "https://legacy.example"),
        )
        assertEquals(
            RelayRequestPolicy.VPS_AUTH_BASE,
            RelayRequestPolicy.baseFor("/v1/auth/verify", false, "https://legacy.example"),
        )
    }

    @Test fun `VPS auth sessions use relay routes but reject model endpoints`() {
        assertEquals(
            RelayRequestPolicy.VPS_AUTH_BASE,
            RelayRequestPolicy.baseFor("/v1/me/sessions", true, "https://legacy.example"),
        )
        assertEquals(
            RelayRequestPolicy.VPS_AUTH_BASE,
            RelayRequestPolicy.baseFor("/v1/auth/password", true, "https://legacy.example"),
        )
        listOf(
            "/v1/models",
            "/v1/chat/completions",
            "/v1/images/generations",
            "/v1/videos/synthesis",
            "/v1/turns",
            "/v1/estimate?images=1",
            "/v1/hub",
            "/v1/unknown/model-route",
        ).forEach { path ->
            assertNull(RelayRequestPolicy.baseFor(path, true, "https://legacy.example"))
        }
        assertTrue(RelayRequestPolicy.isModelEndpoint("/v1/chat/completions"))
    }

    @Test fun `legacy relay and direct inference bases remain unchanged`() {
        assertEquals(
            "https://legacy.example",
            RelayRequestPolicy.baseFor("/v1/me", false, "https://legacy.example"),
        )
        assertEquals(
            "https://custom-models.example/v1",
            RelayRequestPolicy.inferenceBase("https://custom-models.example/v1", "https://cloud.nanomuse.cn"),
        )
        assertEquals(
            "https://cloud.nanomuse.cn",
            RelayRequestPolicy.inferenceBase(RelayRequestPolicy.VPS_AUTH_BASE, "https://cloud.nanomuse.cn"),
        )
    }
}
