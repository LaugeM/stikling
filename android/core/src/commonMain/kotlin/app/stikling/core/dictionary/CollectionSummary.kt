package app.stikling.core.dictionary

import app.stikling.core.model.DotNetText
import app.stikling.core.model.LooseDate
import app.stikling.core.model.NameQualifier
import app.stikling.core.model.Place
import app.stikling.core.model.PlantStatus
import app.stikling.core.model.Plant
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.PropagationStage
import app.stikling.core.model.RecordReader
import app.stikling.core.model.displayNameOrder
import app.stikling.core.names.PlantNames
import app.stikling.core.propagations.day
import app.stikling.core.propagations.id
import app.stikling.core.propagations.int
import app.stikling.core.propagations.text
import app.stikling.core.propagations.value
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.select
import app.stikling.core.storage.webField
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.Places
import app.stikling.core.today.day
import app.stikling.core.today.displayName
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** One bar on the page. Without a [name] it is the plants with no genus, or in no room. [id] is a room's. */
data class CountRow(val name: String?, val id: String?, val count: Int)

/** The plant that has been with the person longest, and how exactly the day is known. */
data class LongestHeld(val plantId: String, val name: String, val since: LocalDate, val yearOnly: Boolean, val monthOnly: Boolean) {
    /** Whole months up to [today]. */
    fun months(today: LocalDate) =
        (today.year - since.year) * 12 + today.month.number - since.month.number - if (today.day < since.day) 1 else 0
}

/** `CollectionSummary`: what the collection is made of, for the Your collection page. */
data class CollectionSummary(
    val plants: Int, val species: Int, val genera: Int, val longest: LongestHeld?, val byGenus: List<CountRow>,
    val byRoom: List<CountRow>, val rootingNow: Int, val rootedThisYear: Int, val anyPropagations: Boolean,
) {
    companion object {
        suspend fun load(store: RecordStore, space: RecordSpace, today: LocalDate, zone: TimeZone, language: String): CollectionSummary {
            require(space.owner == RecordOwner.Collection)
            val reader = RecordReader(zone)
            val places = Places(store.select(space, RecordKinds.places.name) {
                try { reader.decode<Place>(it.data, keepMerges = true) } catch (_: IllegalArgumentException) { null }
            })
            return of(store.select(space, RecordKinds.plants.name) { held(it.data, places, zone, language) },
                store.select(space, RecordKinds.propagations.name) { batch(it.data) }, today, language)
        }

        internal fun read(plants: List<JsonObject>, propagations: List<JsonObject>, places: List<Place>, today: LocalDate, zone: TimeZone, language: String) =
            Places(places).let { known ->
                of(plants.mapNotNull { held(it, known, zone, language) }, propagations.mapNotNull(::batch), today, language)
            }

        private class Held(
            val id: String, val name: String, val genus: String?, val species: String?, val room: Place?, val count: Int,
            val since: LocalDate, val yearOnly: Boolean, val monthOnly: Boolean,
        )

        private class Going(val rooting: Boolean, val rooted: LocalDate?)

        private fun held(o: JsonObject, places: Places, zone: TimeZone, language: String): Held? {
            val away = (o.webField("livesElsewhere") as? JsonPrimitive)?.booleanOrNull == true
            if (o.isRemoved() || away || o.id("pottedWithPlantId") != null || o.value("status", PlantStatus.Active) != PlantStatus.Active) return null
            val id = o.id("id") ?: return null
            val qualifier = o.webField("nameQualifier").string?.let { DotNetEnum.parse(it, NameQualifier.entries) }
            val plant = Plant(id, nickname = o.text("nickname"), genus = o.text("genus"), species = o.text("species"),
                cultivar = o.text("cultivar"), nameQualifier = qualifier, nameNote = o.text("nameNote"))
            // When it was got, as exactly as it is known, otherwise the day it was added to the app
            val got = o.text("acquiredOn")
            val start = got?.let { try { LooseDate(it).start } catch (_: IllegalArgumentException) { null } }
            return Held(id, plant.displayName(language), plant.genus, PlantNames.speciesToLookUp(plant.species, qualifier?.name),
                places.roomOf(o.id("placeId")), o.int("count") ?: 1,
                start ?: timestamp(o.text("createdAt"), zone)?.day(zone) ?: LocalDate(1, 1, 1),
                start != null && got.length == 4, start != null && got.length == 7)
        }

        private fun batch(o: JsonObject): Going? {
            if (o.isRemoved()) return null
            val stage = o.value("stage", PropagationStage.Started)
            return Going(stage == PropagationStage.Started || stage == PropagationStage.Rooting, o.day("rootedOn"))
        }

        private fun of(held: List<Held>, batches: List<Going>, today: LocalDate, language: String): CollectionSummary {
            val names = displayNameOrder(language)
            // Biggest first, then by name, with the plants that have none at the end
            fun rows(rows: List<CountRow>) = rows.filter { it.name != null }
                .sortedWith(compareByDescending<CountRow> { it.count }.thenComparator { a, b -> names.compare(a.name!!, b.name!!) }) +
                rows.filter { it.name == null }
            val genera = held.groupBy { plant -> plant.genus?.let(DotNetText::ignoreCaseKey) }
            val rooms = held.groupBy { it.room?.id }
            val longest = held.sortedWith { a, b -> names.compare(a.name, b.name) }.minByOrNull { it.since }
            return CollectionSummary(
                held.sumOf { it.count },
                held.filter { it.genus != null && it.species != null }
                    .distinctBy { DotNetText.ignoreCaseKey(it.genus!!) to DotNetText.ignoreCaseKey(it.species!!) }.size,
                genera.keys.count { it != null },
                longest?.let { LongestHeld(it.id, it.name, it.since, it.yearOnly, it.monthOnly) },
                rows(genera.values.map { of -> CountRow(of[0].genus, null, of.sumOf { it.count }) }),
                rows(rooms.map { (id, of) -> CountRow(of[0].room?.name, id, of.sumOf { it.count }) }),
                batches.count { it.rooting }, batches.count { it.rooted?.year == today.year }, batches.isNotEmpty(),
            )
        }
    }
}
