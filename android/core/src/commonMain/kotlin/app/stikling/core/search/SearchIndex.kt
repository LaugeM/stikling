package app.stikling.core.search

import app.stikling.core.care.SubjectType
import app.stikling.core.model.DotNetText
import app.stikling.core.model.FoldedText
import app.stikling.core.model.SearchText
import app.stikling.core.text.shownNumber
import app.stikling.core.today.sortName
import kotlin.time.Instant

/**
 * Everything that can be searched, read once. [find] then runs in memory on every keystroke.
 */
class SearchIndex internal constructor(
    private val docs: Map<SearchKind, List<Doc>>,
    private val notes: List<NoteDoc>,
    private val language: String,
) {
    /** Where else than in its name a record can match, like a tag, its number or its notes. */
    internal class Extra(
        val matches: (String) -> Boolean,
        val reason: String,
        val isNotes: Boolean = false,
    )

    /** A record that is found by its names, with the places beyond them that count. */
    internal class Doc(
        val item: SearchItem,
        val names: String,
        val extras: List<Extra>,
    ) {
        val foldedTitle: String = SearchText.fold(item.title)
    }

    /** A note, with its text folded once. */
    internal class NoteDoc(
        val recordId: String,
        val source: NoteSource,
        val date: Instant,
        val ownerType: SubjectType?,
        val ownerId: String,
        val ownerName: String,
        val label: String,
        val text: String,
        val extras: List<Extra> = emptyList(),
        val opens: String = ownerId,
        private val showsNumbers: Boolean = false,
    ) {
        val folded: FoldedText = FoldedText.from(text)

        /**
         * The word as it stands in the text, or null when it isn't there. A line the app wrote shows its numbers
         * with the sign of the language, so "7.5" also finds "7,5" there in Danish.
         */
        fun inText(word: String, language: String): String? {
            if (word in folded.text) return word
            if (!showsNumbers || word.none { it in '0'..'9' }) return null
            return shownNumber(word, language).takeIf { it in folded.text }
        }
    }

    /**
     * Every word has to be found, ignoring case and accents. Notes leave out words of one letter,
     * since one letter would find nearly every note, so "went to a friend" or the Danish "gik i
     * hvile" still finds a note. A search of only one-letter words doesn't look in notes.
     */
    fun find(query: String?): SearchResults {
        val words = SearchText.words(query)
        if (words.isEmpty()) return SearchResults.Empty

        val notesOk = words.all { it.length >= 2 }
        val noteWords = words.filter { it.length >= 2 }
        val groups = mutableMapOf<SearchKind, List<SearchItem>>()
        for ((kind, list) in docs) {
            groups[kind] = order(list.mapNotNull { match(it, words, notesOk) }, words[0])
        }
        groups[SearchKind.Note] = if (noteWords.isNotEmpty()) findNotes(noteWords) else emptyList()
        return SearchResults(groups)
    }

    private class Found(val doc: Doc, val item: SearchItem)

    private fun match(doc: Doc, words: List<String>, notesOk: Boolean): Found? {
        var reason: String? = null
        for (word in words) {
            if (word in doc.names) continue
            val extra = doc.extras.firstOrNull { (notesOk || !it.isNotes) && it.matches(word) }
                ?: return null
            if (reason == null) reason = extra.reason
        }
        return Found(doc, if (reason == null) doc.item else doc.item.copy(meta = reason))
    }

    // Not gone first, then the names that start with what was typed, then A to Z.
    private fun order(found: List<Found>, first: String): List<SearchItem> =
        found.sortedWith(
            compareBy<Found> { it.item.gone }
                .thenBy { !it.doc.foldedTitle.startsWith(first) }
                .thenBy { it.item.title.sortName(language) },
        ).map { it.item }

    private fun findNotes(words: List<String>): List<SearchItem> {
        val found = mutableListOf<SearchItem>()
        for (note in notes) {
            var reason: String? = null
            var all = true
            val inText = mutableListOf<String>()
            for (word in words) {
                val written = note.inText(word, language)
                if (written != null) {
                    inText += written
                    continue
                }
                val extra = note.extras.firstOrNull { it.matches(word) }
                if (extra == null) {
                    all = false
                    break
                }
                if (reason == null) reason = extra.reason
            }
            if (!all) continue

            val snippet = TextSnippet.around(note.text, note.folded, inText)
            found += SearchItem(
                kind = SearchKind.Note,
                id = note.recordId,
                title = note.ownerName,
                subtitle = null,
                meta = reason,
                gone = false,
                note = SearchNote(
                    source = note.source,
                    date = note.date,
                    ownerType = note.ownerType,
                    ownerId = note.ownerId,
                    ownerName = note.ownerName,
                    label = note.label,
                    snippet = snippet.text,
                    ranges = snippet.ranges,
                    opens = note.opens,
                ),
            )
        }
        return found.sortedWith(
            compareByDescending<SearchItem> { it.note!!.date }
                .thenBy { it.title.sortName(language) },
        )
    }

    companion object {
        /** Whitespace of any kind, runs of it included, becomes a single space. */
        internal fun collapse(text: String): String {
            val result = StringBuilder(text.length)
            var space = false
            for (c in text) {
                if (DotNetText.isWhiteSpace(c)) {
                    space = result.isNotEmpty()
                } else {
                    if (space) result.append(' ')
                    space = false
                    result.append(c)
                }
            }
            return result.toString()
        }
    }
}
