package io.github.nanomuse.hands

import java.text.Normalizer
import java.util.Locale

/** Selects an image when a chat-list tree cannot ground the requested destination. */
internal object HandsVoiceVisionPolicy {
    private val messagingPackages = setOf(
        "org.telegram.messenger",
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.thoughtcrime.securesms",
        "com.viber.voip",
        "com.facebook.orca",
    )
    private val chatIntentWords = setOf(
        "قناة", "قنوات", "دردشة", "شات", "محادثة", "محادثات", "رسالة", "رسائل",
        "ابعت", "ابعث", "ارسل", "اكتب", "chat", "chats", "channel", "channels",
        "conversation", "message", "messages", "contact", "send",
    )
    private val taskNoise = setOf(
        "افتح", "فوت", "روح", "اذهب", "على", "علي", "الى", "إلى", "في", "عن", "من", "و",
        "قناة", "قنوات", "دردشة", "شات", "محادثة", "محادثات", "رسالة", "رسائل", "ابعت",
        "ابعث", "ارسل", "اكتب", "بحث", "ابحث", "البحث", "واتساب", "whatsapp", "telegram",
        "تليجرام", "تيليجرام", "تلغرام", "youtube", "يوتيوب", "chat", "chats", "channel",
        "channels", "conversation", "message", "messages", "send", "please", "open", "go",
        "to", "the", "in", "on", "for", "and",
    )
    private val searchWords = setOf("بحث", "ابحث", "البحث", "search", "find")

    /**
     * Returns true only for a chat-navigation request whose target is absent from the live tree.
     * A focused editor is already a grounded route for direct typing and needs no image.
     */
    fun shouldAttachScreenshot(packageName: String?, task: String, tree: String): Boolean {
        if (packageName.isNullOrBlank() || tree.isBlank()) return false
        val pkg = packageName.lowercase(Locale.ROOT)
        if (pkg !in messagingPackages) return false

        val taskTokens = tokens(task)
        if (taskTokens.none { it in chatIntentWords }) return false
        val treeTokens = tokens(tree)
        val targetTokens = taskTokens.filter { it !in taskNoise && it.length >= 2 }.distinct()
        val targetMissing = targetTokens.isEmpty() || targetTokens.any { it !in treeTokens }
        if (!targetMissing) return false

        val lines = tree.lineSequence().filter { it.trimStart().startsWith("- ") }.toList()
        val normalizedTree = normalize(tree)
        val searchVisible = searchWords.any { it in treeTokens } || normalizedTree.contains("search chats")
        val focusedEditor = lines.any { line ->
            val flags = normalize(line.substringAfter('[', "").substringBefore(']', ""))
            "editable" in tokens(flags) && "focused" in tokens(flags)
        }
        if (focusedEditor) return false

        val messagingListIsSparse = lines.size <= 8
        return messagingListIsSparse || searchVisible
    }

    private fun tokens(value: String): Set<String> = normalize(value)
        .split(Regex("[^\\p{L}\\p{N}]+"))
        .filter { it.isNotBlank() }
        .toSet()

    private fun normalize(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
        .replace("ـ", "")
        .replace(Regex("[أإآٱ]"), "ا")
        .lowercase(Locale.ROOT)
}
