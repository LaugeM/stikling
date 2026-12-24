package app.stikling.core.fields

import java.text.Collator
import java.text.RuleBasedCollator
import java.util.Locale

private val da = Locale.forLanguageTag("da-DK")
private val doubleA = Regex("aa|Aa|AA")

// Android's ICU already gives spaces and punctuation primary weight. The desktop JDK
// instead treats spaces and hyphens as ignorable/secondary. Tailor its *collator*,
// not individual name fragments: every primary weight must precede any accent tie-break.
private fun fieldOrder(locale: Locale): Comparator<String> {
    val native = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
    if (native.compare("a-b", "ab") < 0 && native.compare("a b", "a-b") < 0)
        return Comparator(native::compare)

    val base = native as RuleBasedCollator
    val punctuation = "&'\u2212' < ' ' = '\u00a0' = '\u2009' < '_' < '-' < '‐' = '‑' < '‒' < '–' < '—'" +
        " < ',' < ';' < ':' < '!' < '?' < '.' < ''' < '\"' < '(' < ')' < '[' < ']' < '{' < '}'" +
        " < '@' < '*' < '/' < '\\' < '&' < '#' < '%' < '`' < '^' < '+' < '<' < '=' < '>' < '|' < '~' < '$'"
    val tailored = RuleBasedCollator(base.rules + punctuation).apply {
        strength = Collator.SECONDARY
        decomposition = Collator.CANONICAL_DECOMPOSITION
    }
    fun input(value: String): String {
        val text = value.replace('µ', 'μ')
        return if (locale == da) text.replace(doubleA, "å").lowercase(locale)
            else text.lowercase(locale).replace("ø", "o\u0338")
    }
    return Comparator { a, b -> tailored.compare(input(a), input(b)) }
}

// Collator is mutable and not thread-safe. Reuse its parsed table on this thread only.
private val englishFieldOrder = ThreadLocal.withInitial { fieldOrder(Locale.US) }
private val danishFieldOrder = ThreadLocal.withInitial { fieldOrder(da) }
internal actual fun ownFieldNameOrder(danish: Boolean): Comparator<String> =
    if (danish) danishFieldOrder.get() else englishFieldOrder.get()
