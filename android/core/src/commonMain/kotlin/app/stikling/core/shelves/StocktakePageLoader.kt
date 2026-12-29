package app.stikling.core.shelves

import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.model.displayNameOrder
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.webField
import app.stikling.core.storage.isDeleted
import app.stikling.core.sync.guid
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.Places
import app.stikling.core.today.displayName
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.minus
import kotlinx.serialization.json.*


/** The card keeps the original row for the existing departure writer. */
data class StocktakeCard(val raw: RawRecord, val plant: Plant, val name: String, val number: String?,
    val coverId: String?, val spot: String?, val location: String?, val mark: StocktakeEntry?,
    /** Other plants in this pot as the walk saw them, from the same read. */
    val companions: List<RawRecord> = emptyList(),
    /** Clear today affects every live matching row, including tied or superseded answers. */
    val todayRows: List<RawRecord> = emptyList())
data class WalkRoom(val id: String?, val name: String?, val cards: List<StocktakeCard>) {
    val checked get() = cards.count { it.mark?.answer != null }
    val done get() = cards.isNotEmpty() && checked == cards.size
    fun count(answer: StocktakeAnswer) = cards.count { it.mark?.answer == answer }
}
/** The photo list has no marked date, even if the plant was checked today. */
data class StocktakeResultRow(val card: StocktakeCard, val markedOn: LocalDate?) {
    val plant get() = card.plant
    val location get() = card.location
}
data class WalkSummary(val total: Int, val here: Int, val unchecked: Int, val notFound: List<StocktakeResultRow>,
    val labelLost: List<StocktakeResultRow>, val noPhoto: List<StocktakeResultRow>) {
    val checked get() = total - unchecked
    val nothingToFollowUp get() = notFound.isEmpty() && labelLost.isEmpty() && noPhoto.isEmpty()
}
data class StocktakePage(val today: LocalDate, val rooms: List<WalkRoom>, val summary: WalkSummary) {
    fun nextRoom(current: String?) = rooms.firstOrNull { !it.done && it.id != current }
}

/** Reads the four stores once on opening or after an action. Do not refresh the walk on sync. */
class StocktakePageLoader(private val store: RecordStore, private val space: RecordSpace, private val zone: TimeZone) {
    suspend fun load(today: LocalDate, language: String, role: CollectionRole): StocktakePage {
        require(space.owner == RecordOwner.Collection && StocktakePageRules.mayOpen(role))
        return build(today, language, zone, store.list(space,"plants"), store.list(space,"places"),
            store.list(space,"photos"), store.list(space,"stocktakeEntries"))
    }

    companion object {
        private fun JsonObject.fields(vararg names: String) = buildJsonObject {
            for (name in names) webField(name)?.let { put(name,it) }
        }

        /** Builds a snapshot without changing any records. Use the same input order as the store. */
        fun build(today: LocalDate, language: String, zone: TimeZone, plants: List<RawRecord>,
            placeRows: List<RawRecord>, photos: List<RawRecord>, entries: List<RawRecord>): StocktakePage {
            val reader = RecordReader(zone)
            val places = Places(placeRows.mapNotNull { reader.decode<Place>(it.data.fields("id","name","roomId",
                "mergedIntoId","createdAt","updatedAt","deletedAt","leftOn"), keepMerges = true) })
            val from = today.minus(30, DateTimeUnit.DAY)
            val answers = mutableMapOf<String,StocktakeEntry>()
            val marksToday = mutableMapOf<String, MutableList<RawRecord>>()
            val byDate = compareBy<StocktakeEntry>({it.on},{it.updatedAt},{it.id})
            for (row in entries) {
                val e = reader.decode<StocktakeEntry>(row.data.fields("id","plantId","on","answer","updatedAt","deletedAt")) ?: continue
                if (e.on == today) marksToday.getOrPut(e.plantId) { mutableListOf() } += row
                if (e.answer == null || e.on !in from..today) continue
                val old = answers[e.plantId]
                if (old == null || byDate.compare(old,e) < 0) answers[e.plantId] = e
            }
            val notCovers = mutableSetOf<String>()
            val withPhoto = mutableSetOf<String>()
            for (row in photos) {
                val f = row.data
                if (f.text("deletedAt") != null) { notCovers += row.key.id; continue }
                val type = f.subjectType()
                val reference = if (f.webField("isReference") == null) false else requireNotNull(f.bool("isReference"))
                if (reference && (type == SubjectType.Plant || type == SubjectType.Propagation)) notCovers += row.key.id
                if (!reference && type == SubjectType.Plant) f.requiredGuid("subjectId")?.let(withPhoto::add)
            }
            val potted = mutableMapOf<String, MutableList<RawRecord>>()
            for (p in plants) {
                if (p.isDeleted()) continue
                val host = guid((p.data.webField("pottedWithPlantId") as? JsonPrimitive)?.contentOrNull) ?: continue
                potted.getOrPut(host) { mutableListOf() } += p
            }
            val cards = plants.mapNotNull { row ->
                val f = row.data
                if (f.text("deletedAt") != null) return@mapNotNull null
                val token = f.webField("status")
                if (token != null) {
                    require(token is JsonPrimitive && token != JsonNull)
                    val value = DotNetEnum.parse(token.content,PlantStatus.entries,true)
                    require(value != null || token.content.trim().toIntOrNull() != null) { "Unreadable plant status." }
                    if (value != PlantStatus.Active) return@mapNotNull null
                }
                val p = requireNotNull(reader.decode<Plant>(f.fields("id","nickname","genus","species","cultivar",
                    "nameQualifier","nameNote","placeId","pottedWithPlantId","livesElsewhere")))
                if (!p.inCollection) return@mapNotNull null
                val place = places.find(p.placeId)
                val display = p.copy(nickname=p.nickname?.let(DotNetText::trim)).displayName(language)
                StocktakeCard(row, p, display, f.text("collectionNumber"), f.idAt("coverPhotoId")?.takeUnless(notCovers::contains),
                    place?.name?.takeIf { place.roomId != null }, places.nameOf(p.placeId), answers[p.id], potted[row.key.id].orEmpty(), marksToday[row.key.id].orEmpty())
            }
            val names = displayNameOrder(language.substringBefore('-').equals("da",true))
            val nullable = nullsFirst(names)
            val walkOrder = compareBy<StocktakeCard,String?>(nullable) { it.spot }.thenBy(names) { it.name }
            val grouped = cards.groupBy { places.roomOf(it.plant.placeId)?.id }
            val rooms = buildList {
                for (r in places.currentRooms + places.rooms.filter { it.leftOn != null })
                    grouped[r.id]?.let { add(WalkRoom(r.id,r.name,it.sortedWith(walkOrder))) }
                grouped[null]?.let { add(WalkRoom(null,null,it.sortedWith(walkOrder))) }
            }
            val resultOrder = compareBy<StocktakeCard,String?>(nullable) { it.location }.thenBy(names) { it.name }
            val summary = WalkSummary(cards.size, cards.count { it.mark?.answer == StocktakeAnswer.Here },
                cards.count { it.mark == null }, cards.filter { it.mark?.answer == StocktakeAnswer.NotFound }.sortedWith(resultOrder).map { StocktakeResultRow(it,it.mark?.on) },
                cards.filter { it.mark?.answer == StocktakeAnswer.LabelLost }.sortedWith(resultOrder).map { StocktakeResultRow(it,it.mark?.on) },
                cards.filterNot { it.plant.id in withPhoto }.sortedWith(resultOrder).map { StocktakeResultRow(it,null) })
            return StocktakePage(today,rooms,summary)
        }
    }
}
