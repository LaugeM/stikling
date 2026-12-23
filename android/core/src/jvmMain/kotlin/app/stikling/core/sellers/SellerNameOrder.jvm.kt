package app.stikling.core.sellers

import app.stikling.core.today.compareNames
import java.text.Collator
import java.text.RuleBasedCollator
import java.util.Locale

// Android's ICU collator already distinguishes these at secondary strength. Some JDK
// collators instead store the distinction at tertiary strength alongside case.
private val needsLigatureWeights by lazy {
    compareNames("ß","ss",false) == 0 || compareNames("æ","ae",false) == 0
}

private val tailored = ThreadLocal.withInitial {
    val base = Collator.getInstance(Locale.ENGLISH) as RuleBasedCollator
    // First letter with a secondary difference, followed by the second letter at its
    // regular weight. A later primary difference still wins over this secondary one.
    RuleBasedCollator(base.rules + "&s;ß/s &a;æ/e").apply { strength = Collator.SECONDARY }
}

// Fold case before consulting the JDK table. Preserve the existing English treatment of ø.
private fun englishKey(name: String) = name.lowercase(Locale.ROOT).replace("ø","o\u0338")

internal actual fun compareEnglishSellerNames(a: String, b: String): Int =
    if (!needsLigatureWeights) compareNames(a,b,false)
    else tailored.get().compare(englishKey(a),englishKey(b))
