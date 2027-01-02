package app.stikling.core.dictionary

/**
 * A page of the dictionary as a path a page stack can carry, like "dictionary:group/aroids". An [ask] is what
 * someone typed in the search, so the front of the dictionary opens with it already in its own box.
 */
fun DictionaryPage.path(ask: String): String = "dictionary:${id}" + if (ask.isEmpty()) "" else "?q=" + encode(ask)

/** The page an id names, and what was typed for it. */
fun dictionaryAt(id: String): Pair<DictionaryPage, String> {
    val cut = id.indexOf('?')
    val page = DictionaryPage.of(if (cut < 0) id else id.substring(0, cut))
    if (cut < 0) return page to ""
    val typed = id.substring(cut + 1).split('&')
        .firstOrNull { it.substringBefore('=') == "q" }?.substringAfter('=', "") ?: ""
    return page to decode(typed)
}

// Signs that would be read as part of the path itself: a "/", "%" or "|" in the page's id, and "&", "?" and "=" that
// separate what was typed from the path
private fun encode(text: String) = text.replace("%", "%25").replace("/", "%2F").replace("|", "%7C")
    .replace("?", "%3F").replace("&", "%26")

private fun decode(text: String) = text.replace("%26", "&").replace("%3F", "?").replace("%7C", "|")
    .replace("%2F", "/").replace("%25", "%")
