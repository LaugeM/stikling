package app.stikling.core.text

/**
 * A plain number, or a text with plain numbers in it, with the decimal sign of the app's language: "7,5" in Danish and
 * "7.5" in English. For showing only, never for a value that is stored, saved in a history line or read again.
 */
fun shownNumber(plain: String, language: String): String =
    if (language.substringBefore('-').equals("da", true)) plain.replace('.', ',') else plain

private val savedDose = Regex(", [0-9]+(?:\\.[0-9]+)? (?:ml|g|drops?)(?:/L| per [0-9]+(?:\\.[0-9]+)? (?:L|ml))(?= \\+ | · |$)")

/**
 * The doses of a saved history line, like "Silica, 0.5 ml/L + Bloom 7.5, 5 ml per 1.5 L". Only the amounts change.
 * The names, and a note an old line has after them, stay as they were typed.
 */
fun shownDoses(saved: String, language: String): String = savedDose.replace(saved) { shownNumber(it.value, language) }
