package app.stikling.core.today

import app.stikling.core.care.*
import app.stikling.core.model.*
import kotlinx.datetime.*

data class PassRoom(val id: String, val name: String)
data class PassRow(
    val plant: Plant, val form: WateringForm, val reading: RoundReading?, val waterAt: Int,
    val doneTodayId: String?, val dry: Boolean, val stillDamp: Boolean, val defaultFeed: Feed?,
)
data class PassCutting(
    val propagation: Propagation, val reading: RoundReading?, val waterAt: Int, val doneTodayId: String?, val dry: Boolean,
)
data class PassGroup(val roomId: String, val name: String, val rows: List<PassRow>, val cuttings: List<PassCutting>)

class WateringPass(private val data: TodayData, private val day: LocalDate, private val language: String = "en") {
    private val cuttings = data.activeCuttings.filter { it.medium == GrowingMedium.Soil || it.medium == GrowingMedium.OrchidBark }
    private val care = data.propagationCareLogs.filterNot { it.isDeleted }.groupBy { it.propagationId }
    private val feeds = data.feeds.filterNot { it.isDeleted }.associateBy { it.id }
    private val noRoom = TodayStrings.format(language, "NoRoomName")

    // The list is made again after every tap, so each plant's room is only looked up once
    private val plantsByRoom by lazy { data.activePlants.groupBy { data.places.roomOf(it.placeId)?.id } }
    private val cuttingsByRoom by lazy { cuttings.groupBy { data.places.roomOf(it.placeId)?.id } }

    fun rooms(): List<PassRoom> {
        val used = plantsByRoom.keys + cuttingsByRoom.keys
        val rooms = data.places.rooms.filter { it.id in used }.map { PassRoom(it.id, it.name) }
        return if (null in used) rooms + PassRoom(EMPTY_ID, noRoom) else rooms
    }

    private fun <T : Subject> inRoom(items: Map<String?, List<T>>, room: Place?): List<T> {
        val here = items[room?.id].orEmpty()
        if (room == null) return here.sortedBy { it.sortName(language) }
        return GoingRound.ordered(here, room, data.places, language).map { it.first }
    }

    fun rows(roomIds: List<String>) = roomIds.distinct().mapNotNull { id ->
        val room = if (id == EMPTY_ID) null else data.places.rooms.find { it.id == id } ?: return@mapNotNull null
        PassGroup(id, room?.name ?: noRoom, inRoom(plantsByRoom, room).map(::row), inRoom(cuttingsByRoom, room).map(::cutting))
    }

    fun byPlantIds(ids: List<String>): List<PassGroup> {
        val plants = data.activePlants.associateBy { it.id }
        return listOf(PassGroup(EMPTY_ID, TodayStrings.format(language, "PassDueNow"),
            ids.mapNotNull { plants[it]?.let(::row) }, emptyList()))
    }

    internal fun row(plant: Plant): PassRow {
        val logs = data.index.careLogsByPlant[plant.id].orEmpty().filterNot { it.isDeleted }
        val today = logs.filter { it.occurredOn == day }
        val reading = today.sortedWith(compareBy({ it.updatedAt }, { it.createdAt }))
            .lastOrNull { it.kind == CareKind.MoistureReading && it.moisture != null }?.let { RoundReading(it.id, it.moisture!!) }
        val done = today.sortedBy { it.createdAt }.lastOrNull { it.kind == CareKind.Watered || it.kind == CareKind.ToppedUp }
        val form = WateringForms.of(plant, data.potsById)
        val top = form == WateringForm.TopWatered
        val at = plant.waterAt ?: PlantCareSubject.DEFAULT_WATER_AT
        val feed = feeds[plant.wateringFeedId]?.takeIf {
            done == null && it.products.isNotEmpty() && FeedWithWatering.isDue(logs, day, plant.wateringFeedEvery)
        }
        val last = WateringGuess.waterings(plant.care(), logs).lastOrNull()
        val damp = top && done == null && data.putOffs.isPutOff(PutOffs.water(plant.id, last), day)
        return PassRow(plant, form, reading, at, done?.id, top && reading != null && reading.value <= at, damp, feed)
    }

    internal fun cutting(p: Propagation): PassCutting {
        val today = care[p.id].orEmpty().filter { it.occurredOn == day }
        val reading = today.sortedWith(compareBy({ it.updatedAt }, { it.createdAt }))
            .lastOrNull { it.kind == PropagationCareKind.MoistureReading && it.moisture != null }
            ?.let { RoundReading(it.id, it.moisture!!) }
        val done = today.sortedBy { it.createdAt }.lastOrNull { it.kind == PropagationCareKind.Watered }
        val at = PlantCareSubject.DEFAULT_WATER_AT
        return PassCutting(p, reading, at, done?.id, reading != null && reading.value <= at)
    }
}
