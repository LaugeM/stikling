package app.stikling.core.dictionary

import app.stikling.core.names.NameSuggester

/**
 * SearchPanel's dictionary part of a search: the groups whose name matched and the names that have a page.
 * The search shows them behind one folded row, the groups first and the names filling up to [Rows] together.
 */
data class DictionarySearch(val groups: List<GroupSummary>, val names: List<DictionaryHit>) {
    /** How many matched together, which the folded row says in words. */
    val count: Int get() = groups.size + names.size

    val isEmpty: Boolean get() = count == 0

    /** The rows shown when the folded row is opened. */
    val shownGroups: List<GroupSummary> get() = groups.take(Rows)

    val shownNames: List<DictionaryHit> get() = names.take(maxOf(0, Rows - shownGroups.size))

    /** So many names matched that the folded row says there are many instead of counting them. */
    val many: Boolean get() = names.size > Max

    companion object {
        /** The most rows shown when the dictionary hits are unfolded. */
        const val Rows = 8

        /** The most names the folded row counts. One more is looked for, so it can say there are more. */
        const val Max = 100

        val Empty = DictionarySearch(emptyList(), emptyList())
    }
}

/**
 * What the dictionary finds for [text]: the groups whose name matches one of the names [labels] gives them,
 * in either language, and the names that have a page. Nothing when nothing is typed or there is no name search.
 */
fun DictionaryBrowser.search(text: String, suggester: NameSuggester?, labels: (DictionaryGroup) -> List<String>): DictionarySearch {
    val typed = text.trim()
    if (typed.isEmpty() || suggester == null || isEmpty) return DictionarySearch.Empty
    return DictionarySearch(groupsMatching(typed, labels), namesMatching(suggester, typed, DictionarySearch.Max + 1))
}
