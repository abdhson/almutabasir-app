package io.github.nanomuse.cloud

import io.github.nanomuse.hub.Device
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CloudDevicePolicyTest {
    private fun session(
        prefix: String,
        device: String,
        deviceId: String = "",
        current: Boolean = false,
        lastUsedAt: Long = 0,
    ) = NanoMuseCloud.Session(prefix, device, deviceId, "code", 1, lastUsedAt, current)

    @Test
    fun `sessions collapse only by non-empty stable installation id and keep current first`() {
        val grouped = CloudDevicePolicy.groupedSessions(
            listOf(
                session("legacy-1", "Same model name"),
                session("other-install", "Same model name", deviceId = "install-b"),
                session("old-key", "Pixel", deviceId = "install-a", lastUsedAt = 30),
                session("current", "Pixel", deviceId = "install-a", current = true, lastUsedAt = 10),
                session("legacy-2", "Same model name"),
            ),
        )

        assertEquals(listOf("current", "other-install", "legacy-1", "legacy-2"), grouped.map { it.prefix })
        val otherPrefixes = CloudDevicePolicy.otherSessionPrefixes(grouped)
        assertFalse(otherPrefixes.contains("current"))
        assertEquals(listOf("other-install", "legacy-1", "legacy-2"), otherPrefixes)
    }

    @Test
    fun `signing out one installation includes duplicate credentials but never the current session`() {
        val current = session("current", "Pixel", deviceId = "install-a", current = true)
        val oldKey = session("old-key", "Pixel", deviceId = "install-a", lastUsedAt = 10)
        val recentKey = session("recent-key", "Pixel", deviceId = "install-a", lastUsedAt = 20)
        val other = session("other-install", "Pixel", deviceId = "install-b")
        val sessions = listOf(current, oldKey, recentKey, other)

        assertEquals(listOf("old-key", "recent-key"), CloudDevicePolicy.prefixesForSession(sessions, oldKey))
        assertEquals(emptyList<String>(), CloudDevicePolicy.prefixesForSession(sessions, current))
    }

    @Test
    fun `offline cleanup excludes current online and web devices without comparing names`() {
        val devices = listOf(
            Device("phone", "Phone", "phone", "Android", "1", false, emptyList(), 0),
            Device("online", "Old name", "computer", "Linux", "1", true, emptyList(), 0),
            Device("offline-a", "Repeated name", "computer", "Linux", "1", false, emptyList(), 0),
            Device("offline-b", "Repeated name", "phone", "Android", "1", false, emptyList(), 0),
            Device("web", "Browser", "web", "Web", "1", false, emptyList(), 0),
        )

        assertEquals(listOf("offline-a", "offline-b"), CloudDevicePolicy.offlineDevices(devices, "phone").map { it.id })
    }
}
