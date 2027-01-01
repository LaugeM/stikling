package app.stikling.core.plants

import app.stikling.core.model.DotNetText

internal val PlantQuery.hasSearchText: Boolean get() = search.orEmpty().any { !DotNetText.isWhiteSpace(it) }

/** The destination of Clear filters, or null if only the status buttons are narrowing the list. */
fun PlantQuery.clearFiltersTarget(hasCollectorCode: Boolean = false): PlantQuery? {
    val cleared = PlantQuery(status = status, goneAs = goneAs)
    // An empty search field (even one containing only web whitespace) is not a filter.
    if (!hasCollectorCode && !hasSearchText && this == cleared.copy(search = search)) return null
    return cleared
}
