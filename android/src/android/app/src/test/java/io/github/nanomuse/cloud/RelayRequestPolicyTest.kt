package io.github.nanomuse.cloud

import com.openminis.app.data.model.ModelGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayRequestPolicyTest {
    @Test fun `first party auth and model routes always use original nanoMuse Cloud`() {
        listOf(
            "/v1/auth/login", "/v1/auth/code", "/v1/auth/verify", "/v1/me/sessions",
            "/v1/models", "/v1/chat/completions", "/v1/images/generations",
            "/v1/videos/synthesis", "/v1/estimate?images=1", "/v1/hub", "/v1/unknown/route",
        ).forEach { path ->
            assertEquals(path, NanoMuseCloud.DEFAULT_BASE, RelayRequestPolicy.baseFor(path))
        }
        assertEquals("https://cloud.nanomuse.cn", NanoMuseCloud.DEFAULT_BASE)
    }

    @Test fun `chat sync recording and attachment endpoints remain local only`() {
        listOf("/v1/sync", "/v1/sync/push", "/v1/sync/state", "/v1/turns", "/v1/turns/abc", "/v1/blobs/abc")
            .forEach { path -> assertNull(path, RelayRequestPolicy.baseFor(path)) }
    }

    @Test fun `model routes are recognized independently of local-only routes`() {
        assertTrue(RelayRequestPolicy.isModelEndpoint("/v1/chat/completions"))
        assertTrue(RelayRequestPolicy.isModelEndpoint("/v1/models"))
    }

    @Test fun `legacy cloud group is renamed and stale membership removed`() {
        val group = ModelGroup(name = "ALMUTABASIR Cloud").apply {
            memberEntryIds.addAll(listOf("legacy-qwen", "kept-model"))
        }

        val migrated = NanoMuseCloud.migrateLegacyCloudGroup(group, setOf("legacy-qwen"))!!

        assertEquals("nanoMuse Cloud", migrated.name)
        assertEquals(listOf("kept-model"), migrated.memberEntryIds)
    }
}
