package app.stikling.core.care

import java.text.Collator
import java.text.RuleBasedCollator
import java.util.Locale

private val danish = Locale.forLanguageTag("da-DK")
private val danishDoubleA = Regex("aa|Aa|AA")
// The desktop JDK has contractions for *all four* case pairs, including aA. Remove them
// from that table before folding case. Only the original three Danish spellings become å.
private val jdkDoubleAEntries = Regex(",\\s*(?:aa|Aa|AA|aA)(?=\\s*[,;&<]|\\s*\\z)")

private fun sitterCollator(locale: Locale): Comparator<String> {
    val native = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
    // Android supplies ICU. Do not tailor a table that already handles the whole name.
    if (native.compare("Sort z", "Sorta") < 0 && native.compare("a b", "a-b") < 0 &&
        (locale != danish || native.compare("aAl", "Ål") < 0 && native.compare("Aal","Ål") == 0) &&
        (locale == danish || native.compare("Æ", "Ae") > 0)) return Comparator(native::compare)

    val base = native as RuleBasedCollator
    val isDa = locale == danish
    val rules = if (isDa) base.rules.replace(jdkDoubleAEntries, "") else base.rules
    // OpenJDK otherwise postpones spaces and hyphens until after the letters. Give each
    // separator its primary position in the same table as the letters, rather than
    // comparing text fragments or replacing a space with punctuation.
    val punctuation = "&'\u2212' < ' ' = '\u00a0' = '\u2009' < '_' < '-' < '‐' = '‑' < '‒' < '–' < '—'" +
        " < ',' < ';' < ':' < '!' < '?' < '.' < ''' < '\"' < '(' < ')' < '[' < ']' < '{' < '}'" +
        " < '@' < '*' < '/' < '\\' < '&' < '#' < '%' < '`' < '^' < '+' < '<' < '=' < '>' < '|' < '~' < '$'"
    val order = RuleBasedCollator(rules + punctuation + if (isDa) "" else " & AE ; æ , Æ").apply {
        strength = Collator.SECONDARY
        decomposition = Collator.CANONICAL_DECOMPOSITION
    }
    fun folded(value: String): String {
        // Fold only after matching the Danish digraph. Never use these strings as labels.
        val normalized = if (isDa) value.replace(danishDoubleA, "å") else value
        val lower = normalized.lowercase(locale)
        return if (isDa) lower else lower.replace("ø", "o\u0338")
    }
    return Comparator { a, b -> order.compare(folded(a), folded(b)) }
}

// Collator is mutable. Keep one parsed table per language and thread.
private val enSitter = ThreadLocal.withInitial { sitterCollator(Locale.ENGLISH) }
private val daSitter = ThreadLocal.withInitial { sitterCollator(danish) }
internal actual fun compareSitterNames(a: String, b: String, danish: Boolean): Int =
    (if (danish) daSitter else enSitter).get().compare(a, b)
