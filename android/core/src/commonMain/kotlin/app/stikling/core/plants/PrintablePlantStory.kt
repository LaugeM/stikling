package app.stikling.core.plants

import app.stikling.core.care.SubjectType
import app.stikling.core.care.TimelineKind
import app.stikling.core.model.*
import app.stikling.core.plantform.looseStart
import app.stikling.core.sync.guid
import app.stikling.core.today.day
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*
import kotlin.math.round

data class StoryPhoto(val id: String,val day: LocalDate)
data class StoryNote(val pickId: String,val day: LocalDate,val text: String)
data class StoryGeneration(val number: Int,val oldest: String)
data class StoryOrigin(val how: String,val raised: String?,val acquired: String?,val source: String?,
                       val parent: String?,val cuttingType: String?,val generation: StoryGeneration?) {
    val showsHow get() = how != "Unknown" || raised != null || acquired != null || source != null
    val isEmpty get() = !showsHow && parent == null && cuttingType == null && generation == null
}
data class StoryGiven(val taken: List<Pair<String,Int>>,val rooted: Int,val givenAway: Int,
                      val sold: Int,val further: Int) {
    val showsTaken get() = taken.sumOf { it.second } > 0
    val hasParts get() = showsTaken || givenAway + sold > 0 || further > 0
}
data class PrintablePlantStory(val plant: StoryIdentity,val about: String?,val origin: StoryOrigin,
                              val given: StoryGiven,val children: List<StoryIdentity>,val photos: List<StoryPhoto>,
                              val notes: List<StoryNote>,val cuttingUntil: LocalDate?) {
    val showsNothingYet get() = photos.isEmpty() && notes.isEmpty()
    val hasOffspringSection get() = given.hasParts || children.isNotEmpty()
    val hasLegend get() = !showsNothingYet || about != null || !origin.isEmpty || hasOffspringSection
    fun firstChoice() = StorySelection(photos=storySpread(photos,6).mapTo(linkedSetOf()) { it.id },
        notes=storySpread(notes,5).mapTo(linkedSetOf()) { it.pickId })
    /** Keep the words and choices the owner reviewed when a changed print asks for another look.
     * A received note's key is its list position; it can now refer to different text. */
    fun keepReviewedChoices(choice: StorySelection, current: PrintablePlantStory): StorySelection {
        val oldNotes = notes.associateBy { it.pickId }
        return choice.copy(
            photos = current.photos.mapNotNullTo(mutableSetOf()) { it.id.takeIf(choice.photos::contains) },
            notes = current.notes.mapNotNullTo(mutableSetOf()) {
                it.pickId.takeIf { key -> key in choice.notes && oldNotes[key] == it }
            },
        )
    }

    fun choosePhotos(selection: StorySelection, all: Boolean) =
        selection.copy(photos=if (all) photos.mapTo(linkedSetOf()) { it.id } else emptySet())
    fun chooseNotes(selection: StorySelection, all: Boolean) =
        selection.copy(notes=if (all) notes.mapTo(linkedSetOf()) { it.pickId } else emptySet())
    fun paper(selection: StorySelection) = StoryPaper(plant,selection.words.storyClean(),
        origin.takeIf { selection.showOrigin && !it.isEmpty },about.takeIf { selection.showAbout },
        photos.filter { selection.showPhotos && it.id in selection.photos },
        notes.filter { selection.showNotes && it.pickId in selection.notes },
        given.takeIf { selection.showOffspring && it.hasParts },
        children.takeIf { selection.showOffspring }.orEmpty())
}
data class StorySelection(val photos: Set<String>,val notes: Set<String>,val words: String = "",
                          val showPhotos: Boolean = true,val showNotes: Boolean = true,val showAbout: Boolean = true,
                          val showOrigin: Boolean = true,val showOffspring: Boolean = true) {
    fun togglePhoto(id: String) = copy(photos=if (id in photos) photos-id else photos+id)
    fun toggleNote(id: String) = copy(notes=if (id in notes) notes-id else notes+id)
}
data class StoryPaper(val plant: StoryIdentity,val words: String?,val origin: StoryOrigin?,val about: String?,
                      val photos: List<StoryPhoto>,val notes: List<StoryNote>,val given: StoryGiven?,val children: List<StoryIdentity>) {
    val photoColumns get() = when (photos.size) { 0 -> 0; 1 -> 1; 2,4 -> 2; else -> 3 }
    val photoBlocks: List<List<StoryPhoto>> get() = if (photos.isEmpty()) emptyList() else photos.chunked(photoColumns)
}

internal fun <T> storySpread(items: List<T>, count: Int): List<T> = when {
    count <= 0 -> emptyList()
    items.size <= count -> items.toList()
    count == 1 -> listOf(items.last())
    else -> List(count) { i -> items[round(i.toDouble()*(items.size-1)/(count-1)).toInt()] }
}

private enum class ReceivedKind { Photos, Note, Milestone }
internal fun PlantHistorySnapshot.story(id: String): PrintablePlantStory? {
    val p = plantById[guid(id)] ?: return null
    val cutting = batchById[p.storyId("fromPropagationId")]
    val entries = live("timeline").sortedWith(compareByDescending<JsonObject> { it.storyTime("occurredAt",zone) }.thenByDescending { it.storyTime("createdAt",zone) }).groupBy { it.storyId("subjectId") }
    val own = entries[p.storyId].orEmpty()
    val until = cutting?.let {
        (own.filter { e -> e.storyEnum<TimelineKind>("kind","Created") == "Created" &&
            e.storyEnum<SubjectType>("relatedType") == "Propagation" }
            .minOfOrNull { e -> e.storyTime("occurredAt",zone) } ?: p.storyTime("createdAt",zone)).day(zone)
    }
    val earlier = entries[cutting?.storyId].orEmpty().filter { until != null && it.storyTime("occurredAt",zone).day(zone) <= until }
    val pictures = live("photos").filterNot { it.storyBool("isReference") }.groupBy { it.storyId("subjectId") }
    val carried = pictures[cutting?.storyId].orEmpty().filter { until != null && it.storyTime("takenAt",zone).day(zone) <= until }
    val photos = (pictures[p.storyId].orEmpty()+carried).distinctBy { it.storyId }
        .sortedWith(compareBy<JsonObject> { it.storyTime("takenAt",zone) }.thenBy { it.storyId })
        .map { StoryPhoto(it.storyId,it.storyTime("takenAt",zone).day(zone)) }
    val notes = (own+earlier).filter { it.storyEnum<TimelineKind>("kind","Created") in setOf("Note","Photo") }
        .mapNotNull { e -> e.storyString("text").storyClean()?.let {
            val moment=e.storyTime("occurredAt",zone)
            moment to StoryNote(e.storyId,moment.day(zone),it)
        } }
    val received = live("receivedHistories").filter { it.storyId("subjectId") == p.storyId }.maxByOrNull { it.storyTime("updatedAt",zone) }
    // StoredJson.WithoutNulls removes null list items before PlantStory indexes the notes.
    val receivedNotes = (received?.get("items") as? JsonArray).orEmpty().filterNot { it == JsonNull }.mapIndexedNotNull { i,item ->
        val n=historyFields(item.jsonObject)
        if (n.storyEnum<ReceivedKind>("kind","Photos") != "Note") null else n.storyString("text").storyClean()?.let {
            MIN_INSTANT to StoryNote(received!!.storyId+":"+i,n.storyDay("day") ?: MIN_DAY,it)
        }
    }
    val ordered = (receivedNotes+notes).sortedWith(compareBy({ it.second.day },{ it.first })).map { it.second }
    val origin = storyOrigin(p, cutting)
    val children = offspring(p)
    val batchesTaken = batches.filter { it.storyId("parentPlantId") == p.storyId }
    val byType = batchesTaken.groupBy { it.batchType() }.map { (type,bs) ->
        type to bs.sumOf { it.storyCount("initialCount",1) - it.storyCount("splitOffCount") }
    }.sortedWith(compareByDescending<Pair<String,Int>> { it.second }.thenBy {
        DotNetEnum.parse(it.first,PropagationType.entries)?.ordinal ?: it.first.toIntOrNull() ?: Int.MAX_VALUE })
    val given = StoryGiven(byType,batchesTaken.sumOf {
        it.storyCount("pottedUpCount") + if (it.stage()=="Rooted") maxOf(0,it.remaining()) else 0
    },children.count { it.storyEnum<PlantStatus>("status","Active")=="GivenAway" },
        children.count { it.storyEnum<PlantStatus>("status","Active")=="Sold" },descendants(children,p.storyId))
    // The title and offspring on paper have no cover; only the owner's selected photos go on it.
    return PrintablePlantStory(identity(p, withCover=false),p.storyString("notes").storyClean(),origin,given,
        children.map { identity(it, withCover=false) },photos,ordered,until)
}

/** Shared by the paper story and the optional origin section in Describe my plant. Never includes a price. */
internal fun PlantHistorySnapshot.storyOrigin(p: JsonObject, cutting: JsonObject?): StoryOrigin {
    val anc = ancestry(p)
    val how = origin(p)
    return StoryOrigin(how,raised(p).takeIf { how in setOf("Purchased","Gift","Swap","Unknown") },
        p.storyString("acquiredOn")?.let(DotNetText::trim)?.also { requireNotNull(looseStart(it)) },breeding.lotSource(reference(p)).storyClean(),anc.firstOrNull()?.let(::name),
        cutting?.batchType(),anc.takeIf { it.size>=2 }?.let { StoryGeneration(it.size,name(it.last())) })
}
