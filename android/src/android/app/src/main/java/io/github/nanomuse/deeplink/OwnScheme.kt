package io.github.nanomuse.deeplink

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Names accepted for the app's own links.
 *
 * Inside the app a link is `minis://…`: that is upstream's vocabulary, shared with the sandbox
 * and with the model (`minis://attachments/x.png`, `minis://settings/soul`, the system prompt,
 * every saved conversation), and it stays. What the app registers with Android is `nanomuse`
 * (`AndroidManifest.xml`), so a phone that also has OpenMinis installed never sees a chooser
 * for the other app's links, and ours never land there. Legacy `almutabasir://` links are also
 * accepted for compatibility with the previous app identity. System-facing links normalize to
 * the in-app `minis://` vocabulary; a link the app opens on itself goes to its own activity by
 * name, never through the system's resolution of a scheme.
 */
object OwnScheme {
    /** What the manifest registers for the current product identity. */
    const val SYSTEM = "nanomuse"

    /** Previous product identity's public scheme, retained for existing links. */
    const val LEGACY = "almutabasir"

    /** Upstream's in-app vocabulary; never registered with the system. */
    const val INTERNAL = "minis"

    /** The activity that takes every deep link, named so no scheme resolution is involved. */
    const val ACTIVITY = "com.openminis.app.MainActivity"

    /** Whether [scheme] is one of the app's internal or registered names. */
    fun isOwn(scheme: String?): Boolean {
        val s = scheme?.lowercase() ?: return false
        return s == INTERNAL || s == SYSTEM || s == LEGACY
    }

    /** System-facing app links read as `minis://`; any other scheme is left as written. */
    fun internal(scheme: String?): String? =
        if (scheme?.lowercase() == SYSTEM || scheme?.lowercase() == LEGACY) INTERNAL else scheme

    /** The `minis://…` form of a system-facing app link; otherwise [url] itself. */
    fun internalUrl(url: String): String {
        val prefix = listOf(SYSTEM, LEGACY).firstOrNull { scheme ->
            val candidate = "$scheme://"
            url.regionMatches(0, candidate, 0, candidate.length, ignoreCase = true)
        } ?: return url
        return "$INTERNAL://" + url.substring(prefix.length + 3)
    }

    /** A VIEW intent for [uri] addressed to the app's own activity; [flags] as the caller needs. */
    fun intent(context: Context, uri: Uri, flags: Int = Intent.FLAG_ACTIVITY_NEW_TASK): Intent =
        Intent(Intent.ACTION_VIEW, uri).apply {
            setClassName(context.packageName, ACTIVITY)
            addFlags(flags)
        }
}
