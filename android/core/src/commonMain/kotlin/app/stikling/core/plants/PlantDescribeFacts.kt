package app.stikling.core.plants

import app.stikling.core.lights.RoomMeterRow
import app.stikling.core.lights.RoomReadingValues
import app.stikling.core.lights.RoomReadingsLoader
import app.stikling.core.model.*
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.plantform.plantAsRead
import app.stikling.core.plantform.PlantRow as FormRow
import app.stikling.core.propagations.PotChoice
import app.stikling.core.propagations.soilMixRecipe
import app.stikling.core.propagations.potChoice
import app.stikling.core.rooms.PlaceDetails
import app.stikling.core.rooms.WindowDirection
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.today.UpdateAction
import app.stikling.core.today.UpdateTrend
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

/** Only what Describe my plant needs beyond the open page. Read when the menu item opens. */
data class PlantDescribeFacts(
    val light: String?, val likesLight: String?, val likesWater: String?, val likesHumidity: String?,
    val lowestC: String?, val season: String?, val rest: String?,
    val conditions: DescribeConditions?, val windows: List<WindowDirection>,
    val inner: PotChoice?, val outer: PotChoice?, val watering: String?, val mix: String?, val recipe: String?,
    val problems: List<DescribeProblem>, val origin: StoryOrigin, val paid: String?,
)

data class DescribeConditions(val values: RoomReadingValues, val day: LocalDate)

/** For each measure a spot's own value wins, even over a newer room value. Never include a room's name or notes. */
private fun conditions(own: List<RoomMeterRow>, room: List<RoomMeterRow>): DescribeConditions? {
    fun newest(has: (RoomReadingValues) -> Boolean) =
        own.firstOrNull { has(it.values) } ?: room.firstOrNull { has(it.values) }
    val light = newest { it.lux != null }
    val temperature = newest { it.temperatureC != null }
    val humidity = newest { it.humidity != null }
    val day = listOfNotNull(light?.day, temperature?.day, humidity?.day).maxOrNull() ?: return null
    return DescribeConditions(RoomReadingValues(light?.values?.lux, temperature?.values?.temperatureC, humidity?.values?.humidity), day)
}

internal suspend fun PlantReader.describePlace(id: String?, loaded: List<RawRecord>? = null): Pair<DescribeConditions?, List<WindowDirection>> {
    if (id == null) return null to emptyList()
    // Reuse the room page's local parser, decimal precision, ordering and merge resolution. No saves.
    val read = WriteContext(space, MIN_INSTANT, zone, null) { error("Read only") }
    val raw = loaded ?: store.list(space, "places")
    val places = RoomReadingsLoader.knownPlaces(raw, read)
    val spot = places.find(id) ?: return null to emptyList()
    val room = places.find(spot.roomId)?.takeIf { it.id != spot.id }
    val targets = setOfNotNull(spot.id, room?.id)
    val windows = raw.filter { it.key.id in targets }.associate { it.key.id to PlaceDetails.of(it.data).windows }
    val measurements = store.select(space, "placeReadings") { row ->
        val at = places.find(guid(row.data.text("placeId")))?.id
        if (at != null && at in targets && !row.data.isDeleted()) at to row else null
    }.groupBy({ it.first }, { it.second })
    fun readings(place: Place) = RoomReadingsLoader.page(places, place, measurements[place.id].orEmpty(),
        read, PlantFormUnits(), CollectionRole.Viewer).rows
    return conditions(readings(spot), room?.let(::readings).orEmpty()) to
        windows[spot.id].orEmpty().ifEmpty { windows[room?.id].orEmpty() }
}

/** From local records in this reader's space, using the same origin as the paper story. No photos or media. */
suspend fun PlantReader.describe(id: String, language: String): PlantDescribeFacts? {
    suspend fun find(kind: String, id: String?) = id?.let { guid(it) }?.let {
        store.find(RecordKey(space, kind, it))?.takeUnless { row -> row.data.isDeleted() }
    }
    val stored = find("plants", id) ?: return null
    val data = plantAsRead(stored).data
    val form = FormRow(data)
    val chain = mutableMapOf(stored.key.id to data)
    var parent = form.id("parentPlantId")
    while (parent != null && parent !in chain) {
        val found = find("plants", parent) ?: break
        chain[found.key.id] = found.data
        parent = guid(found.data.text("parentPlantId"))
    }
    val cutting = find("propagations", form.id("fromPropagationId"))
    val sellers = if (form.id("sellerId") != null || !form.text("source").isNullOrBlank())
        store.list(space, "sellers").map { it.data } else emptyList()
    val family = PlantHistorySnapshot(mapOf("plants" to chain.values.toList(),
        "propagations" to listOfNotNull(cutting?.data), "sellers" to sellers), space, zone, language)
    val origin = family.storyOrigin(family.plantById.getValue(stored.key.id), family.batchById[cutting?.key?.id])
    val (conditions, windows) = describePlace(form.id("placeId"))
    suspend fun pot(field: String) = find("pots", form.id(field))?.let { potChoice(it.key.id, it.data) }
    val mix = find("soilMixes", form.id("soilMixId"))?.data
    val reader = RecordReader(zone)
    val open = store.forSubject(space, "problems", stored.key.id).mapNotNull { row ->
        val fields = row.data
        if (fields.plantId() != stored.key.id || fields.isDeleted()) return@mapNotNull null
        reader.decode<Problem>(fields)?.takeIf { it.closedOn == null }?.let { it to fields.text("note") }
    }
    val ids = open.mapTo(mutableSetOf()) { it.first.id }
    val updates = if (ids.isEmpty()) emptyMap() else store.select(space, "problemUpdates") { row ->
        val fields = row.data
        val owner = guid(fields.text("problemId"))
        if (owner == null || owner !in ids || fields.isDeleted()) return@select null
        val update = reader.decode<ProblemUpdate>(fields) ?: return@select null
        owner to DescribeProblemUpdate(update.occurredOn, (fields.webField("trend") as? JsonPrimitive)?.takeIf { it.isString }?.let { DotNetEnum.parse(it.content, UpdateTrend.entries) },
            (fields.webField("did") as? JsonArray).orEmpty().mapNotNull {
                (it as? JsonPrimitive)?.contentOrNull?.let { name -> DotNetEnum.parse(name, UpdateAction.entries) }
            }, fields.text("note"))
    }.groupBy({ it.first }, { it.second })
    return PlantDescribeFacts(form.text("light"), form.text("likesLight"), form.text("likesWater"),
        form.text("likesHumidity"), storedDecimal(data.webField("lowestTemperature")), form.text("growingSeason"), form.text("restHow"),
        conditions, windows, pot("innerPotId"), pot("outerPotId"), form.outerPotWateringShown, mix?.text("name"), mix?.let { soilMixRecipe(it, language).takeIf(String::isNotEmpty) },
        open.map { (p,note) -> DescribeProblem(p.startedOn, signs = p.knownSigns, note = note, updates = updates[p.id].orEmpty()) },
        origin, if (origin.how == "Purchased") storedDecimal(data.webField("pricePaid")) else null)
}
