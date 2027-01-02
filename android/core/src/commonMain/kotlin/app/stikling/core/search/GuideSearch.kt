package app.stikling.core.search

import app.stikling.core.model.SearchText

/** A guide as a search sees it: the id it opens by, its name and the line under it in the list. */
data class GuideHit(val id: String, val title: String, val row: String)

/**
 * GuideLinks.Matching in the web app: the guides whose name or line in the list holds the typed text,
 * ignoring case and accents. The order of the shelf is kept, so the guides stay where the list puts them.
 */
fun matchGuides(query: String?, guides: List<GuideHit>): List<GuideHit> {
    val typed = SearchText.fold(query?.trim())
    if (typed.isEmpty()) return emptyList()
    return guides.filter { guide ->
        SearchText.fold(guide.title).contains(typed) || SearchText.fold(guide.row).contains(typed)
    }
}
