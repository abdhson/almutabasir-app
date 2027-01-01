package app.phonedive

/**
 * 0-LLM instant voice commands executed in 0ms without calling any AI model.
 * Strictly whole-utterance matched so multi-step tasks (e.g. "open WhatsApp and wait for reply") are never hijacked.
 */
sealed interface QuickCommand {
    data object Stop : QuickCommand
    data object Wait : QuickCommand
    data object Resume : QuickCommand
    data object Quiet : QuickCommand
    data object Talk : QuickCommand
    data object Home : QuickCommand
    data object Back : QuickCommand
    data object ScrollDown : QuickCommand
    data object ScrollUp : QuickCommand
    data object CloseApp : QuickCommand
    data object CloseAll : QuickCommand
    data object Status : QuickCommand
    data class SplitApps(val firstApp: String, val secondApp: String) : QuickCommand
}

object QuickCommandMatcher {
    private val exact: Map<QuickCommand, Set<String>> = mapOf(
        QuickCommand.Stop to setOf(
            "stop", "stop it", "stop stop", "cancel", "never mind", "nevermind", "abort",
            "وقف", "اوقف", "الغي", "كنسل", "خلاص", "ستوب",
        ),
        QuickCommand.Wait to setOf(
            "wait", "wait a sec", "wait a second", "wait a minute", "wait a moment",
            "hold on", "hold on a sec", "hold on a second", "one second", "one sec",
            "hang on", "pause", "pause it", "give me a second",
            "استنى", "انتظر", "استني", "لحظه", "ثواني", "ثانيه", "توقف مؤقت",
        ),
        QuickCommand.Resume to setOf(
            "go on", "carry on", "continue", "keep going", "go ahead", "resume",
            "كمل", "كملي", "استمر", "يلا كمل", "تابع",
        ),
        QuickCommand.Quiet to setOf(
            "be quiet", "stop talking", "dont talk", "don t talk", "quiet", "silence",
            "mute", "shut up", "stop speaking", "no voice", "talk less", "silent mode",
            "اسكت", "صامت", "بدون صوت", "لا تحكي", "اكتمل", "كتم الصوت", "كتم",
        ),
        QuickCommand.Talk to setOf(
            "talk to me", "speak", "speak up", "unmute", "talk back", "speak to me", "voice on",
            "احكي", "تحدث", "تكلم", "شغل الصوت", "الغاء الكتم",
        ),
        QuickCommand.Home to setOf(
            "home", "go home", "home screen", "go to home", "go to home screen",
            "الرئيسيه", "الشاشه الرئيسيه", "ارجع للرئيسيه", "روح للرئيسيه",
        ),
        QuickCommand.Back to setOf(
            "back", "go back", "previous", "return",
            "رجوع", "ارجع", "للخلف",
        ),
        QuickCommand.ScrollDown to setOf(
            "scroll down", "swipe down", "page down", "down",
            "انزل", "انزل لتحت", "مرر لتحت", "لتحت",
        ),
        QuickCommand.ScrollUp to setOf(
            "scroll up", "swipe up", "page up", "up",
            "اطلع", "اطلع لفوق", "مرر لفوق", "لفوق",
        ),
        QuickCommand.CloseApp to setOf(
            "close it", "close this", "close this app", "close the app", "close app",
            "close that", "close that app", "exit", "exit the app", "exit this app",
            "quit", "quit the app", "quit this app",
            "سكر التطبيق", "سكره", "سكر هذا التطبيق", "اغلق التطبيق", "اقفل التطبيق",
        ),
        QuickCommand.CloseAll to setOf(
            "close everything", "close all", "close all apps", "close all the apps",
            "clear everything", "clear all", "clear all apps", "clear all the apps",
            "close all windows",
            "سكر كل التطبيقات", "سكر كلشي", "اغلق كل التطبيقات", "مسح الكل",
        ),
        QuickCommand.Status to setOf(
            "what are you doing", "what did you do", "what did you search for",
            "whats happening", "what is happening", "status", "where are you",
            "شو بتعمل", "شو عملت", "ماذا تفعل", "وين وصلت",
        ),
    )

    private val splitPatterns = listOf(
        // "split screen with YouTube and Calculator" / "split YouTube and Calculator"
        Regex("^(?:please\\s+)?split(?:\\s+the)?(?:\\s+screen)?\\s+(?:with\\s+)?(.+?)\\s+(?:and|with)\\s+(.+?)$"),
        // "open YouTube next to Calculator" / "open YouTube beside Calculator"
        Regex("^(?:please\\s+)?open\\s+(.+?)\\s+(?:next to|beside|alongside)\\s+(.+?)$"),
        // Arabic: "افتح يوتيوب مع الحاسبة" / "قسم الشاشة يوتيوب و الحاسبة"
        Regex("^(?:قسم الشاشه|شاشه مقسومه)\\s+(?:بين\\s+)?(.+?)\\s+و\\s*(.+?)$"),
        Regex("^افتح\\s+(.+?)\\s+(?:بجانب|جنب)\\s+(.+?)$"),
    )

    fun match(raw: String): QuickCommand? {
        val t = Words.norm(raw)
        if (t.isEmpty()) return null
        for ((cmd, phrases) in exact) {
            if (t in phrases) return cmd
        }
        // Only match split patterns for short clean phrases (no multi-step "then"/"after")
        if (t.split(' ').size <= 10 && !t.contains(" then ") && !t.contains(" after ")) {
            for (rx in splitPatterns) {
                val m = rx.matchEntire(t) ?: continue
                val a = m.groupValues[1].removePrefix("the ").removeSuffix(" app").trim()
                val b = m.groupValues[2].removePrefix("the ").removeSuffix(" app").trim()
                if (a.isNotEmpty() && b.isNotEmpty() && a != b) {
                    return QuickCommand.SplitApps(a, b)
                }
            }
        }
        return null
    }
}

/**
 * Decides what a new request does while a task runs: change this task (steer), or wait for its end (queue).
 * The words of the user win over the setting: "after that, ..." always waits, and "no, I mean ..." always steers.
 * [text] is the request without the "after that" words.
 */
data class BusyRequest(val queue: Boolean, val text: String) {
    companion object {
        /** The number of spoken words and the normalized text. "you're" is one word, but its normalized text has two. */
        private fun phrase(p: String) = p.split(" ").size to Words.norm(p)
        private val queueStarts = listOf("and then after that", "and after that", "after that", "after you finish", "when you finish", "once you finish", "when you are done", "when you're done", "once you're done", "once you are done", "when done", "and then", "then", "later", "وبعد ما تخلص", "بعد ما تخلص", "لما تخلص", "بس تخلص", "وبعد هيك", "بعد هيك", "بعد ذلك", "وبعدين", "بعدين", "وبعدها", "بعدها", "ثم").map(::phrase)
        private val queueEnds = listOf("after you finish", "when you finish", "once you finish", "when you are done", "when you're done", "once you're done", "once you are done", "after that", "بعد ما تخلص", "لما تخلص", "بس تخلص").map(::phrase)
        private val steerStarts = listOf("no", "actually", "wait", "sorry", "i mean", "i meant", "not that", "instead", "لا", "قصدي", "اقصد", "بدل", "مش").map(Words::norm)

        fun route(raw: String, queueByDefault: Boolean): BusyRequest {
            val words = raw.trim().split(Regex("\\s+"))
            for ((n, phrase) in queueStarts) {
                if (words.size > n && Words.norm(words.take(n).joinToString(" ")) == phrase) {
                    return BusyRequest(true, words.drop(n).joinToString(" "))
                }
            }
            for ((n, phrase) in queueEnds) {
                if (words.size > n && Words.norm(words.takeLast(n).joinToString(" ")) == phrase) {
                    return BusyRequest(true, words.dropLast(n).joinToString(" "))
                }
            }
            val norm = Words.norm(raw)
            val steers = steerStarts.any { norm == it || norm.startsWith("$it ") }
            return BusyRequest(queueByDefault && !steers, raw)
        }
    }
}
