package app.stikling.core.text

/**
 * A plain number, or a text with plain numbers in it, with the decimal sign of the app's language: "7,5" in Danish and
 * "7.5" in English. For showing only, never for a value that is stored, saved in a history line or read again.
 */
fun shownNumber(plain: String, language: String): String =
    if (language.substringBefore('-').equals("da", true)) plain.replace('.', ',') else plain
