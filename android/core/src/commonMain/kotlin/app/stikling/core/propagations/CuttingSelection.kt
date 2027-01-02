package app.stikling.core.propagations

/** SelectionRange.Apply: the anchor follows the most recent click, not a row number in an old filter. */
fun pickCuttings(displayed: List<String>, selected: List<String>, anchor: String?, clicked: String, shift: Boolean): List<String> {
    val to = displayed.indexOf(clicked)
    if (to < 0) return selected
    val from = if (shift && anchor != null) displayed.indexOf(anchor) else -1
    val range = if (from < 0) listOf(clicked) else displayed.subList(minOf(from, to), maxOf(from, to) + 1)
    val result = selected.toMutableSet()
    if (clicked in result) result.removeAll(range.toSet()) else result.addAll(range)
    return result.toList()
}

/** OpenLabels uses the visible filter, in chronological list order, not the order of taps or section headings. */
fun PropagationList.cuttingLabels(displayed: List<String>, selected: List<String>): List<String> {
    val chosen = selected.toHashSet()
    chosen.retainAll(displayed.toHashSet())
    return all.mapNotNull { it.id.takeIf(chosen::contains) }
}
