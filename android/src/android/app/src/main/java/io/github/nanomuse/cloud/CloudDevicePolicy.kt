package io.github.nanomuse.cloud

import io.github.nanomuse.hub.Device

/** Presentation and cleanup rules that deliberately use identity, never a device's display name. */
internal object CloudDevicePolicy {
    /** Collapse duplicate credentials only when the relay supplied the same non-empty install id. */
    fun groupedSessions(sessions: List<NanoMuseCloud.Session>): List<NanoMuseCloud.Session> {
        val groups = linkedMapOf<String, MutableList<NanoMuseCloud.Session>>()
        sessions.forEach { session ->
            // Legacy sessions without identity stay separate, even when their names look alike.
            val key = session.deviceId.takeIf { it.isNotBlank() }?.let { "install:$it" } ?: "legacy:${session.prefix}"
            groups.getOrPut(key) { mutableListOf() }.add(session)
        }
        return groups.values.map { group ->
            group.firstOrNull { it.current }
                ?: group.maxWithOrNull(compareBy<NanoMuseCloud.Session> { it.lastUsedAt }.thenBy { it.createdAt })!!
        }.sortedWith(
            compareByDescending<NanoMuseCloud.Session> { it.current }
                .thenByDescending { it.lastUsedAt }
                .thenByDescending { it.createdAt },
        )
    }

    /** The current phone and live devices are never candidates; names do not participate. */
    fun offlineDevices(devices: List<Device>, currentDeviceId: String): List<Device> =
        devices.filter { it.id != currentDeviceId && it.kind != "web" && !it.online }

    /** Return only remote credential prefixes; the current credential is never eligible. */
    fun otherSessionPrefixes(sessions: List<NanoMuseCloud.Session>): List<String> =
        sessions.asSequence().filterNot { it.current }.map { it.prefix }.distinct().toList()

    /** Revoke all duplicate credentials for one represented install; a legacy row maps to itself. */
    fun prefixesForSession(sessions: List<NanoMuseCloud.Session>, session: NanoMuseCloud.Session): List<String> {
        if (session.current) return emptyList()
        val sameInstall = session.deviceId.takeIf { it.isNotBlank() }
        return sessions.asSequence()
            .filterNot { it.current }
            .filter { candidate ->
                if (sameInstall == null) candidate.prefix == session.prefix
                else candidate.deviceId == sameInstall
            }
            .map { it.prefix }
            .distinct()
            .toList()
    }
}
