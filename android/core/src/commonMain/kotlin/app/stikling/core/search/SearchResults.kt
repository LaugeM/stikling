package app.stikling.core.search

import app.stikling.core.care.SubjectType
import kotlin.time.Instant

/** The kinds of search results that have pages in the Android app. */
enum class SearchKind {
    Place,
    Plant,
    Propagation,
    Note,
    Wish,
    Pot,
    Mix,
    Feed,
    Product,
    TreatmentRecipe,
    Tag,
}

/** Where a note hit came from, which decides the page it opens. */
enum class NoteSource {
    Timeline,
    PlantCare,
    PropagationCare,
    Problem,
    ProblemUpdate,
    PestCase,
    PestTreatment,
}

/** What a note result adds to the item. */
data class SearchNote(
    val source: NoteSource,
    val date: Instant,
    /** Null for a pest case that doesn't have exactly one plant. [ownerId] is then the case. */
    val ownerType: SubjectType?,
    val ownerId: String,
    val ownerName: String,
    val label: String,
    val snippet: String,
    val ranges: List<TextRange>,
    /** The record whose page the note is on: the plant, the propagation, the problem or the pest case. */
    val opens: String = ownerId,
)

/** One row in the search results. */
data class SearchItem(
    val kind: SearchKind,
    /** The record's id. For a tag, which is no record, it is the tag's name. */
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val meta: String? = null,
    val gone: Boolean = false,
    val italicTitle: Boolean = false,
    val note: SearchNote? = null,
)

/** What a search found, one list per group, each in the order to show it. */
data class SearchResults(
    private val groups: Map<SearchKind, List<SearchItem>> = emptyMap(),
) {
    fun of(kind: SearchKind): List<SearchItem> = groups[kind].orEmpty()

    val places: List<SearchItem> get() = of(SearchKind.Place)
    val plants: List<SearchItem> get() = of(SearchKind.Plant)
    val propagations: List<SearchItem> get() = of(SearchKind.Propagation)
    val notes: List<SearchItem> get() = of(SearchKind.Note)
    val wishes: List<SearchItem> get() = of(SearchKind.Wish)
    val pots: List<SearchItem> get() = of(SearchKind.Pot)
    val tags: List<SearchItem> get() = of(SearchKind.Tag)

    /** The non-empty groups in the display order of Search.razor: places, plants, propagations, notes, wishes, pots, catalogues, tags. */
    val nonEmpty: List<Pair<SearchKind, List<SearchItem>>>
        get() = SearchKind.entries.map { it to of(it) }.filter { it.second.isNotEmpty() }

    val isEmpty: Boolean get() = groups.values.all { it.isEmpty() }

    companion object {
        val Empty = SearchResults()
    }
}
