package io.github.nanomuse.hands

/** Pure matcher for visible accessibility labels used by the voice zero-AI tap path. */
internal object HandsLocalTargetMatcher {
    data class Candidate(val label: String, val contentDescription: String = "")

    fun targetFromCommand(command: String): String? {
        val normalized = normalize(command)
        val match = Regex("^(?:فوت على|فوت علي|فوت ع|ادخل على|ادخل علي|ادخل ع|اضغط على|اضغط علي|اضغط ع|اضغط|افتح)\\s+(.+)$")
            .find(normalized) ?: return null
        val target = match.groupValues[1].trim()
        return target.takeIf { it.isNotBlank() && it.length >= 2 }
    }

    fun bestMatch(command: String, candidates: List<Candidate>): Candidate? {
        val target = targetFromCommand(command) ?: return null
        val query = tokens(target)
        if (query.isEmpty()) return null
        val scored = candidates.mapNotNull { candidate ->
            if (isSearchLike(candidate)) return@mapNotNull null
            val haystack = tokens(candidate.label + " " + candidate.contentDescription)
            if (haystack.isEmpty() || !query.all { q -> haystack.any { h -> closeToken(q, h) } }) return@mapNotNull null
            val exact = normalize(candidate.label) == normalize(target)
            val distance = query.sumOf { q -> haystack.minOf { h -> editDistance(q, h) } }
            Triple(candidate, if (exact) 0 else 1, distance)
        }.sortedWith(compareBy<Triple<Candidate, Int, Int>> { it.second }.thenBy { it.third })
        if (scored.isEmpty()) return null
        val best = scored.first()
        val tied = scored.count { it.second == best.second && it.third == best.third }
        return best.first.takeIf { tied == 1 }
    }

    internal fun normalize(value: String): String = value.lowercase()
        .replace(Regex("[\\p{Mn}\\p{Cf}]"), "")
        .replace(Regex("[أإآ]"), "ا")
        .replace('ة', 'ه')
        .replace('ى', 'ي')
        .replace(Regex("[\\p{So}\\p{Cn}]"), " ")
        .replace(Regex("[^\\p{L}\\p{N} ]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .removePrefix("ال")
        .trim()

    private fun tokens(value: String): List<String> = normalize(value).split(' ').filter { it.length >= 2 }

    private fun isSearchLike(candidate: Candidate): Boolean {
        val text = normalize(candidate.label + " " + candidate.contentDescription)
        return listOf("بحث", "البحث", "search", "find", "meta ai", "اسال ميتا").any { text.contains(normalize(it)) }
    }

    private fun closeToken(query: String, actual: String): Boolean =
        query == actual || query.contains(actual) || actual.contains(query) || editDistance(query, actual) <= 1

    private fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var previous = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val current = IntArray(b.length + 1)
            current[0] = i + 1
            for (j in b.indices) {
                current[j + 1] = minOf(
                    current[j] + 1,
                    previous[j + 1] + 1,
                    previous[j] + if (a[i] == b[j]) 0 else 1,
                )
            }
            previous = current
        }
        return previous[b.length]
    }
}
