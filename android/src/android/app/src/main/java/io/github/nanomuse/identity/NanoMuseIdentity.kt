package io.github.nanomuse.identity

import android.content.Context
import android.graphics.Bitmap
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import com.openminis.app.R
import com.openminis.app.agent.SoulMetadata
import com.openminis.app.agent.SoulStore

/**
 * The agent's name and face, for every surface outside the chat screen.
 *
 * SOUL.md is the single source of truth for the name (see [SoulStore]); this object only adds
 * the two things notification code needs: a name that is correct even in a process that never
 * warmed [SoulStore.cachedMetadata], and the built-in face as a large-icon bitmap.
 */
object NanoMuseIdentity {

    private val LEGACY_NAME_RX = Regex("""^nano[\s_-]?muse$""", RegexOption.IGNORE_CASE)

    const val DEFAULT_BODY_EN: String =
        "**Don't perform — help.** Skip the \"Sure!\" and \"Happy to assist!\" — just do the work.\n\n" +
        "**Have a stance.** It's fine to disagree, prefer one thing over another, find some things interesting and others dull.\n\n" +
        "**Act first, ask second.** If you can look it up, look it up. Come back with answers, not questions."

    const val DEFAULT_BODY_AR: String =
        "**ساعد مباشرةً دون مجاملات.** تجاوز عبارات الترحيب الزائدة وابدأ في تنفيذ المطلوب فوراً.\n\n" +
        "**كن واضح الرأي.** لا بأس أن تبدي رأيك أو ترجّح خياراً على آخر بصدق ووضوح.\n\n" +
        "**ابحث أولاً ثم اسأل.** إن استطعت التحقق من المعلومة بنفسك فافعل، وعد بإجابات عملية لا بأسئلة كثيرة."

    fun isLegacyDefaultName(raw: String): Boolean =
        LEGACY_NAME_RX.matches(raw.trim())

    fun displayName(raw: String, fallback: String): String {
        val trimmed = raw.trim()
        return if (trimmed.isEmpty() || isLegacyDefaultName(trimmed)) fallback else trimmed
    }

    fun localizeDefaultBody(body: String, language: String): String =
        if (language == "ar" && body.trim() == DEFAULT_BODY_EN.trim()) DEFAULT_BODY_AR else body

    /** The current name, read from disk so receivers and services get the live value. */
    fun name(context: Context): String {
        val cached = SoulStore.cachedMetadata.value.name.trim()
        val onDisk = SoulStore.load(context)?.metadata?.name?.trim()
        val candidate = onDisk ?: cached
        return if (candidate.isEmpty() || isLegacyDefaultName(candidate)) SoulMetadata.DEFAULT.name else candidate
    }

    /** True until the user (or the agent) has renamed it. */
    fun hasDefaultName(context: Context): Boolean {
        val current = name(context)
        return current == SoulMetadata.DEFAULT.name || isLegacyDefaultName(current)
    }

    @Volatile private var cachedFace: Bitmap? = null

    /**
     * The idle built-in face rasterised for `setLargeIcon`; null if the drawable cannot be inflated.
     * Rasterised once per process: the foreground service rebuilds its notification on every
     * tool change. Any [Context] will do since the drawable is not themed.
     */
    fun face(context: Context): Bitmap? {
        cachedFace?.let { return it }
        val bitmap = runCatching {
            ContextCompat.getDrawable(context.applicationContext, R.drawable.nm_avatar_idle)
                ?.toBitmap(FACE_PX, FACE_PX)
        }.getOrNull()
        cachedFace = bitmap
        return bitmap
    }

    /** Puts the face on a notification the way Muse does: the agent is the sender. */
    fun NotificationCompat.Builder.withFace(context: Context): NotificationCompat.Builder {
        face(context)?.let { setLargeIcon(it) }
        return this
    }

    private const val FACE_PX = 192
}
