package app.stikling.core.model

/** Sorts display names in the view language, ignoring case but keeping accents and punctuation. */
internal expect fun displayNameOrder(danish: Boolean): Comparator<String>

internal fun isDanish(language: String) = language.substringBefore('-').equals("da", ignoreCase = true)

fun displayNameOrder(language: String): Comparator<String> = displayNameOrder(isDanish(language))
