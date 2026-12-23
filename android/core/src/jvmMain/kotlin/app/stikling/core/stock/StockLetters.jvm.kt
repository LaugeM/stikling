package app.stikling.core.stock

import java.text.Collator
import java.util.Locale

private fun stockLetters(locale: Locale) = ThreadLocal.withInitial {
    Collator.getInstance(locale).apply { strength = Collator.PRIMARY }
}

private val enLetters = stockLetters(Locale.ENGLISH)
private val daLetters = stockLetters(Locale.forLanguageTag("da"))

// ICU groups English ø with o. The JDK English collator would place ø after z.
internal actual fun compareStockLetters(a: String, b: String, danish: Boolean): Int =
    if (danish) daLetters.get().compare(a, b)
    else enLetters.get().compare(a.replace('ø', 'o'), b.replace('ø', 'o'))
