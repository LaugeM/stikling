package app.stikling.today

import android.content.res.Resources
import app.stikling.R
import app.stikling.core.care.SubjectType
import app.stikling.core.model.Plant
import app.stikling.core.rooms.Room
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate

/** Only what these buttons need, kept separate from Today's rows and from widget text. */
data class TodayButtonsBoard(
    val targets: TodayButtonTargets,
    val photos: List<PhotoButtonRow>,
    val lost: LostScopeUi?,
    val heldWater: Map<String, RowUi> = emptyMap(),
    /** The rooms the plants to bring in can move to: indoors or frost free. */
    val bringInRooms: List<Room> = emptyList(),
    val possibleReplies: Map<String, RowUi> = emptyMap(),
    val recentWaterLogs: Map<String, app.stikling.core.care.CareLog> = emptyMap(),
    val waterWaits: PutOffs = PutOffs(),
)
data class PhotoButtonRow(val row: RowUi, val type: SubjectType) {
    val hasEarlierPhoto get() = row.photoId != null
}
data class LostPlaceUi(val id: String, val name: String, val room: String?)
data class LostScopeUi(
    val plants: List<WateringBase>, val rooms: List<LostPlaceUi>,
    val placesByPlant: Map<String, Pair<String?, String?>>,
) {
    fun chosen(id: String?) = if (id == null) plants else plants.filter { plant ->
        placesByPlant[plant.id]?.let { (room, spot) -> room == id || spot == id } == true
    }
}

/** The rooms, spots and watering bases the lost-watering choice is made on, on Today and on a place's page. */
internal fun lostScope(data: TodayData, resources: Resources): LostScopeUi {
    val places = data.places
    val order = java.text.Collator.getInstance(resources.configuration.locales[0])
    val rooms = places.currentRooms.sortedWith(compareBy(order) { it.name }).flatMap { room ->
        listOf(LostPlaceUi(room.id, room.name, null)) + places.spotsIn(room.id).sortedWith(compareBy(order) { it.name }).map {
            LostPlaceUi(it.id, checkNotNull(places.nameOf(it.id)), room.id)
        }
    }
    return LostScopeUi(LostWatering.selection(data, null), rooms, data.plants.associate {
        it.id to (places.roomOf(it.placeId)?.id to places.find(it.placeId)?.id)
    })
}

internal fun todayButtonsBoard(
    data: TodayData, s: TodaySections, resources: Resources, plantRow: (Plant) -> RowUi, displayDate: (LocalDate) -> String,
): TodayButtonsBoard {
    val photos = if (!s.photoRoundShows || s.away) emptyList() else s.photosDue.map { due ->
        val plant = due.subject is Plant
        val type = if (plant) SubjectType.Plant else SubjectType.Propagation
        val earlier = data.newestPhotos[due.subject.id]?.takeIf { it.subjectType == type && !it.isReference && !it.isDeleted }
        val last = due.lastPhoto?.let { resources.getString(R.string.td_button_photo_row_last_photo, displayDate(it)) }
            ?: resources.getString(R.string.td_button_photo_row_no_photos)
        val meta = listOfNotNull(due.location?.takeIf(String::isNotBlank), last).joinToString(" · ")
        PhotoButtonRow(RowUi(due.subject.id, due.name, meta = meta, thumb = Thumb(if (plant) ThumbKind.Plant else ThumbKind.Propagation),
            subjectId = due.subject.id, photoId = earlier?.id, description = "${due.name}, $meta",
            open = (if (plant) "plant:" else "propagation:") + due.subject.id), type)
    }
    val lost = if (!s.holding || s.away) null else lostScope(data, resources)
    val holds = if (s.allowsWaterReplies) data.putOffs.waterEnds(data, s.day) else emptyMap()
    val heldRows: Map<String, RowUi> = if (holds.isEmpty()) emptyMap() else buildMap {
        for (plant in data.plants) {
            val (key, until) = holds[plant.id] ?: continue
            val stamp = data.putOffs.waterReceiptStamp(key, until) ?: continue
            val row = plantRow(plant)
            val text = resources.getString(R.string.td_button_held_until, displayDate(until))
            put(key, row.copy(meta = text, alertMeta = null, description = "${row.name}, $text", waterUndo = BoardAction.UndoWaterDelay(key, until, stamp)))
        }
    }
    // The plants to bring in pick one room for the lot, as on the web: every room that isn't outdoors, and a
    // frost free one outside still counts as indoors
    val rooms = if (s.away || s.bringInNow.isEmpty()) emptyList() else Room.list(
        data.places, data.plants, emptyList(), resources.getString(R.string.today_language),
    ).filter { data.places.canBringInTo(it.id) }.map { room ->
        room.copy(spots = room.spots.filter { data.places.canBringInTo(it.id) })
    }
    // Only rows with evidence of a current-day answer (or an unexpired put-off) can need an Undo row.
    val recentLogs = if (!s.allowsWaterReplies) emptyMap() else data.careLogs.asSequence()
        .filter { !it.isDeleted && it.occurredOn == s.day }.associateBy { it.id }
    val recent = recentLogs.values.mapTo(mutableSetOf()) { it.plantId } + holds.keys
    val candidates = if (recent.isEmpty()) emptyMap() else data.plants.asSequence()
        .filter { !it.isDeleted && it.inCollection && it.wateringReminder && it.id in recent }.associate { it.id to plantRow(it) }
    return TodayButtonsBoard(TodayButtonTargets.of(data, s), photos, lost, heldRows, rooms, candidates, recentLogs, data.putOffs)
}
