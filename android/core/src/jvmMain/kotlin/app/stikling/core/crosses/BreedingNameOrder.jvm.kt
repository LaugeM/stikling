package app.stikling.core.crosses

import java.text.Collator
import java.text.RuleBasedCollator
import java.text.Normalizer
import java.util.Locale

private val da = Locale.forLanguageTag("da-DK")
private val doubleA = Regex("aa|Aa|AA")
// The legacy Danish table makes *all four* pairs contractions (including aA). Remove its
// group of aliases so a valid pair normalized below is not contracted again across a boundary.
private val legacyPairAliases = Regex("""(?:\s*,\s*(?:AA|Aa|aA|aa))+(?=\s*&|\s*$)""")

// Android's ICU already gives spaces and punctuation primary weight. The desktop JDK
// instead treats spaces and hyphens as ignorable/secondary. Tailor its *collator*,
// not individual name fragments: every primary weight must precede any accent tie-break.
private fun breedingOrder(locale: Locale): Comparator<String> {
    val native = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
    if (native.compare("a-b", "ab") < 0 && native.compare("a b", "a-b") < 0)
        return Comparator(native::compare)

    val base = native as RuleBasedCollator
    val punctuation = "&'\u2212' < ' ' = '\u00a0' = '\u2009' < '_' < '-' < '‐' = '‑' < '‒' < '–' < '—'" +
        " < ',' < ';' < ':' < '!' < '?' < '.' < ''' < '\"' < '(' < ')' < '[' < ']' < '{' < '}'" +
        " < '@' < '*' < '/' < '\\' < '&' < '#' < '%' < '`' < '^' < '+' < '<' < '=' < '>' < '|' < '~' < '$'"
    val rules = if (locale == da) base.rules.replace(legacyPairAliases, "") else base.rules
    val tailored = RuleBasedCollator(rules + punctuation).apply {
        strength = Collator.SECONDARY
        decomposition = Collator.CANONICAL_DECOMPOSITION
    }
    fun input(value: String): String {
        // Normalize the old JDK's secondary-equivalent expansions without breaking whole-word
        // primary comparisons. Modern Android's ICU takes the native branch above.
        val text = value.replace('µ', 'μ').replace("ß","ss\u0338").replace("ẞ","SS\u0338")
        return if (locale == da) {
            // ICU recognizes aa, Aa and AA. Preserve the mixed aA as two letters. Compose
            // accents first so a decomposed ring-a isn't mistaken for a second plain a.
            Normalizer.normalize(text, Normalizer.Form.NFC).replace(doubleA, "å")
                .lowercase(locale).replace("œ", "oe\u0338")
        } else text.lowercase(locale).replace("ø", "o\u0338").replace("æ","ae\u0338").replace("œ","oe\u0338")
    }
    return Comparator { a, b -> tailored.compare(input(a), input(b)) }
}

// Collator is mutable and not thread-safe. Reuse its parsed table on this thread only.
private val englishBreedingOrder = ThreadLocal.withInitial { breedingOrder(Locale.US) }
private val danishBreedingOrder = ThreadLocal.withInitial { breedingOrder(da) }
internal actual fun compareBreedingNames(first: String, second: String, danish: Boolean): Int =
    (if (danish) danishBreedingOrder.get() else englishBreedingOrder.get()).compare(first,second)
