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

    fun rooms(): List<PassRoom> {
        val used = (data.activePlants + cuttings).map { data.places.roomOf(it.placeId)?.id }.toSet()
        val rooms = data.places.rooms.filter { it.id in used }.map { PassRoom(it.id, it.name) }
        return if (null in used) rooms + PassRoom(EMPTY_ID, noRoom) else rooms
    }

    private fun <T : Subject> inRoom(items: List<T>, room: Place?): List<T> {
        val here = items.filter { data.places.roomOf(it.placeId)?.id == room?.id }
        if (room == null) return here.sortedBy { it.sortName(language) }
        return GoingRound.ordered(here, room, data.places, language).map { it.first }
    }

    fun rows(roomIds: List<String>) = roomIds.distinct().mapNotNull { id ->
        val room = if (id == EMPTY_ID) null else data.places.rooms.find { it.id == id } ?: return@mapNotNull null
        PassGroup(id, room?.name ?: noRoom, inRoom(data.activePlants, room).map(::row), inRoom(cuttings, room).map(::cutting))
    }

    fun byPlantIds(ids: List<String>): List<PassGroup> {
        val plants = data.activePlants.associateBy { it.id }
        return listOf(PassGroup(EMPTY_ID, TodayStrings.format(language, "PassDueNow"),
            ids.mapNotNull { plants[it]?.let(::row) }, emptyList()))
    }

    private fun row(plant: Plant): PassRow {
        val logs = data.index.careLogsByPlant[plant.id].orEmpty().filterNot { it.isDeleted }
        val today = logs.filter { it.occurredOn == day }
        val reading = today.sortedWith(compareBy({ it.updatedAt }, { it.createdAt }))
            .lastOrNull { it.kind == CareKind.MoistureReading && it.moisture != null }?.let { RoundReading(it.id, it.moisture!!) }
        val done = today.sortedBy { it.createdAt }.lastOrNull { it.kind == CareKind.Watered || it.kind == CareKind.ToppedUp }
        val form = WateringForms.of(plant, data.potsById)
        val top = form == WateringForm.TopWatered
        val at = plant.waterAt ?: PlantCareSubject.DEFAULT_WATER_AT
        val feed = feeds[plant.wateringFeedId]?.takeIf {
            done == null && it.products.isNotEmpty() && feedDue(logs, plant.wateringFeedEvery)
        }
        val last = WateringGuess.waterings(plant.care(), logs).lastOrNull()
        val damp = top && done == null && data.putOffs.isPutOff(PutOffs.water(plant.id, last), day)
        return PassRow(plant, form, reading, at, done?.id, top && reading != null && reading.value <= at, damp, feed)
    }

    private fun feedDue(logs: List<CareLog>, every: Int?): Boolean {
        val last = logs.filter {
            it.kind == CareKind.Fertilised || it.kind == CareKind.ToppedUp && it.products.isNotEmpty()
        }.maxOfOrNull { it.occurredOn } ?: return true
        val since = logs.count {
            (it.kind == CareKind.Watered || it.kind == CareKind.ToppedUp) && it.occurredOn > last
        }
        return since + (if (day > last) 1 else 0) >= maxOf(1, every ?: 1)
    }

    private fun cutting(p: Propagation): PassCutting {
        val today = care[p.id].orEmpty().filter { it.occurredOn == day }
        val reading = today.sortedWith(compareBy({ it.updatedAt }, { it.createdAt }))
            .lastOrNull { it.kind == PropagationCareKind.MoistureReading && it.moisture != null }
            ?.let { RoundReading(it.id, it.moisture!!) }
        val done = today.sortedBy { it.createdAt }.lastOrNull { it.kind == PropagationCareKind.Watered }
        val at = PlantCareSubject.DEFAULT_WATER_AT
        return PassCutting(p, reading, at, done?.id, reading != null && reading.value <= at)
    }
}
