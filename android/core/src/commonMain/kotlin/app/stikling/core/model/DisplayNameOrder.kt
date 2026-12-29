package app.stikling.core.model

/** Sorts display names in the view language, ignoring case but keeping accents and punctuation. */
internal expect fun displayNameOrder(danish: Boolean): Comparator<String>

fun displayNameOrder(language: String): Comparator<String> =
    displayNameOrder(language.substringBefore('-').equals("da", ignoreCase = true))
