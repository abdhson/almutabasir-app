package io.github.nanomuse.accessibility

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import com.openminis.app.R

/** A framework-backed view of the accessibility grant and live service binding. */
enum class AccessibilityServicePhase { DISABLED, RECONNECTING, CONNECTED }

enum class AccessibilityServiceEndReason { NONE, ON_UNBIND, ON_DESTROY, EXCEPTION }

data class AccessibilityServiceSnapshot(
    val grantEnabled: Boolean,
    val managerEnabled: Boolean,
    val serviceListed: Boolean,
    val bound: Boolean,
    val phase: AccessibilityServicePhase,
    val lastReason: AccessibilityServiceEndReason,
)

/** Pure classification so settings, manager, and binding signals can be tested independently. */
fun classifyAccessibilityService(
    grantEnabled: Boolean,
    managerEnabled: Boolean,
    serviceListed: Boolean,
    bound: Boolean,
): AccessibilityServicePhase = when {
    !grantEnabled || !managerEnabled -> AccessibilityServicePhase.DISABLED
    bound && serviceListed -> AccessibilityServicePhase.CONNECTED
    else -> AccessibilityServicePhase.RECONNECTING
}

/** Reads Android's actual grant and manager state, not just the service's static instance. */
object AccessibilityServiceDiagnostics {
    private const val PREFS = "accessibility_service_diagnostics"
    private const val KEY_REASON = "last_end_reason"
    private const val KEY_EXCEPTION_KIND = "last_exception_kind"
    private const val KEY_AT_MS = "last_event_at_ms"

    fun snapshot(context: Context, bound: Boolean): AccessibilityServiceSnapshot {
        val appContext = context.applicationContext
        val component = "${appContext.packageName}/com.openminis.app.accessibility.MinisAccessibilityService"
        val enabledValue = runCatching {
            Settings.Secure.getString(
                appContext.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            )
        }.getOrNull()
        val grantEnabled = containsComponent(enabledValue, component)
        val manager = appContext.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val managerEnabled = runCatching { manager?.isEnabled == true }.getOrDefault(false)
        val serviceListed = runCatching {
            manager?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                ?.any { info -> sameComponent(info.id, component) } == true
        }.getOrDefault(false)
        val phase = classifyAccessibilityService(grantEnabled, managerEnabled, serviceListed, bound)
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val reason = runCatching {
            AccessibilityServiceEndReason.valueOf(prefs.getString(KEY_REASON, null) ?: "NONE")
        }.getOrDefault(AccessibilityServiceEndReason.NONE)
        return AccessibilityServiceSnapshot(
            grantEnabled = grantEnabled,
            managerEnabled = managerEnabled,
            serviceListed = serviceListed,
            bound = bound,
            phase = phase,
            lastReason = reason,
        )
    }

    /** Persist only a lifecycle category and a class name, never a screen, message, or exception text. */
    fun record(
        context: Context,
        reason: AccessibilityServiceEndReason,
        exceptionKind: String? = null,
    ) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_REASON, reason.name)
                .putString(KEY_EXCEPTION_KIND, exceptionKind?.take(48).orEmpty())
                .putLong(KEY_AT_MS, System.currentTimeMillis())
                .apply()
        }
    }

    /** A short localized explanation for the recovery card, with no exception details exposed. */
    fun userMessage(context: Context, snapshot: AccessibilityServiceSnapshot): String? = when (snapshot.phase) {
        AccessibilityServicePhase.CONNECTED -> null
        AccessibilityServicePhase.DISABLED -> if (!snapshot.grantEnabled) {
            context.getString(R.string.nm_accessibility_diag_grant_off)
        } else {
            context.getString(R.string.nm_accessibility_diag_manager_off)
        }
        AccessibilityServicePhase.RECONNECTING -> when (snapshot.lastReason) {
            AccessibilityServiceEndReason.ON_UNBIND -> context.getString(R.string.nm_accessibility_diag_unbound)
            AccessibilityServiceEndReason.ON_DESTROY -> context.getString(R.string.nm_accessibility_diag_destroyed)
            AccessibilityServiceEndReason.EXCEPTION -> context.getString(R.string.nm_accessibility_diag_exception)
            AccessibilityServiceEndReason.NONE -> context.getString(R.string.nm_accessibility_diag_reconnecting)
        }
    }

    private fun containsComponent(enabled: String?, component: String): Boolean =
        !enabled.isNullOrBlank() && enabled.split(':').any { sameComponent(it, component) }

    private fun sameComponent(candidate: String?, component: String): Boolean {
        if (candidate.isNullOrBlank()) return false
        val normalized = candidate.trim().lowercase()
        val expected = component.lowercase()
        if (normalized == expected) return true
        val (pkg, className) = component.split('/', limit = 2)
        return normalized == "$pkg/.${className.substringAfterLast('.')}" ||
            normalized == "$pkg/${className.substringAfterLast('.')}"
    }
}
