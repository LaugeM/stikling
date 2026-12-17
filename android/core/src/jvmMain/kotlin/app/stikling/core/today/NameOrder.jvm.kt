package app.stikling.core.today

import java.text.Collator
import java.util.Locale

private fun names(locale: Locale) = ThreadLocal.withInitial {
    Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
}

private val english = names(Locale.ENGLISH)
private val danish = names(Locale.forLanguageTag("da"))

// The JDK English collator puts O with stroke after Z. ICU groups it with accented O.
private fun String.englishName() = replace("Ø", "O\u0338").replace("ø", "o\u0338")

internal actual fun compareNames(a: String, b: String, da: Boolean): Int =
    if (da) danish.get().compare(a, b) else english.get().compare(a.englishName(), b.englishName())
