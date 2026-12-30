package app.stikling.core.propagations

/** First unused suffix of each numbered parent. The cursor avoids rescanning a large family from 'a' for every batch. */
internal class CuttingLetters(private val used: MutableSet<String>) {
    private val next = mutableMapOf<String, Int>()

    fun take(parentCode: String): String {
        val prefix = if (parentCode.any { it in 'a'..'z' }) "$parentCode-" else parentCode
        var ordinal = next[prefix] ?: 1
        while (true) {
            var n = ordinal++
            var letters = ""
            while (n > 0) { n--; letters = ('a' + n % 26) + letters; n /= 26 }
            if (used.add(prefix + letters)) {
                next[prefix] = ordinal
                return prefix + letters
            }
        }
    }
}
