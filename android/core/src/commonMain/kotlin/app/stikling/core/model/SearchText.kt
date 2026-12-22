package app.stikling.core.model

/**
 * The text as a search compares it: lower case, with a letter and its accent as one character. A
 * keyboard, or a name copied from elsewhere, can write å as an a followed by a ring, and the web app
 * counts the two as the same.
 *
 * Lower case comes first, since some letters, like ǰ, only have the one character in lower case.
 */
internal fun String.searchText() = composed(lowercase())

/** The text in Unicode normalization form C. */
internal expect fun composed(text: String): String
