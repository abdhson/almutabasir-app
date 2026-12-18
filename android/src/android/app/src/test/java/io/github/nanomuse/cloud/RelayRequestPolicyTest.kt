package io.github.nanomuse.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayRequestPolicyTest {
    @Test fun `all first party relay routes use the VPS domain`() {
        listOf(
            "/v1/auth/login", "/v1/auth/code", "/v1/auth/verify", "/v1/me/sessions",
            "/v1/models", "/v1/chat/completions", "/v1/images/generations",
            "/v1/videos/synthesis", "/v1/estimate?images=1", "/v1/hub", "/v1/unknown/route",
        ).forEach { path ->
            assertEquals(path, RelayRequestPolicy.VPS_AUTH_BASE,
                RelayRequestPolicy.baseFor(path, true, "https://legacy.example"))
        }
    }

    @Test fun `chat sync recording and attachment endpoints are blocked`() {
        listOf("/v1/sync", "/v1/sync/push", "/v1/sync/state", "/v1/turns", "/v1/turns/abc", "/v1/blobs/abc")
            .forEach { path -> assertNull(path, RelayRequestPolicy.baseFor(path, true, "https://legacy.example")) }
    }

    @Test fun `independent providers keep their own endpoints and old cloud migrates`() {
        assertEquals(
            "https://custom-models.example/v1",
            RelayRequestPolicy.inferenceBase("https://custom-models.example/v1", RelayRequestPolicy.VPS_AUTH_BASE),
        )
        assertEquals(
            RelayRequestPolicy.VPS_AUTH_BASE,
            RelayRequestPolicy.inferenceBase("https://cloud.nanomuse.cn", RelayRequestPolicy.VPS_AUTH_BASE),
        )
        assertEquals(
            RelayRequestPolicy.VPS_AUTH_BASE,
            RelayRequestPolicy.inferenceBase("https://cloud.nanomuse.cn/v1", RelayRequestPolicy.VPS_AUTH_BASE),
        )
        assertEquals(
            RelayRequestPolicy.VPS_AUTH_BASE,
            RelayRequestPolicy.inferenceBase(RelayRequestPolicy.VPS_AUTH_BASE, RelayRequestPolicy.VPS_AUTH_BASE),
        )
        assertTrue(RelayRequestPolicy.isModelEndpoint("/v1/chat/completions"))
    }
}
