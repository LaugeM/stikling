package app.stikling.today

import app.stikling.ActiveRecords
import app.stikling.core.model.Plant
import app.stikling.core.model.RecordReader
import app.stikling.core.rooms.RoomMapChanged
import app.stikling.core.rooms.RoomMapItem
import app.stikling.core.rooms.RoomMoveReceipt
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKinds
import app.stikling.maps.MapsSession
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.TimeZone

/** What one move into the rooms did. [receipts] is kept so the move can be undone afterwards, as on the map. */
internal class BringInMoved(
    val receipts: List<RoomMoveReceipt>,
    val cameIn: List<String>,
    /** A later plant could not be moved. The ones in [receipts] are saved all the same. */
    val stopped: Boolean = false,
    /** How many had been moved somewhere else since their rows were read. They stay where they are. */
    val elsewhere: Int = 0,
) {
    val moved get() = receipts.size
}

/**
 * One plant to bring in, and the place it was in in the row the person saw. The move is refused when the plant
 * is somewhere else by then, since another device has made a newer choice.
 */
internal data class BringInPlant(val id: String, val placeId: String?)

/**
 * The writes behind the plants to bring in. Each move goes through the room map's own move, so a plant moved
 * from Today is saved as the map saves it, with the same line in the history and the map's receipt for Undo.
 * It holds no Android and no texts.
 */
internal class BringInSession(
    private val store: RecordStore,
    private val active: ActiveRecords,
    private val language: String,
    private val clock: Clock,
    private val zone: TimeZone,
    private val isCurrent: () -> Boolean,
    private val saved: () -> Unit,
) {
    private fun maps() = MapsSession(store, active, language, isCurrent, saved, zone = zone, clock = clock)

    private suspend fun plant(id: String): Plant? {
        val row = store.find(RecordKey(active.space, RecordKinds.plants.name, id)) ?: return null
        return RecordReader(zone).decode<Plant>(row.data)?.takeIf { it.inCollection }
    }

    /**
     * Moves [plants] to [room], as the person picked it, like "Kitchen" or "Kitchen / Windowsill". A room or spot
     * that isn't there yet is made, as a move to a typed name does on the map. A plant already there or gone
     * from the collection is left alone. Each plant goes from the place its row showed. One that was moved since,
     * as on another device, stays where it was put and is counted, and the rest of the list still goes. Each
     * move is saved by itself. When one fails after others were saved, those are still
     * returned, so they can be undone and checked for pests. Throws when nothing was moved.
     */
    suspend fun move(plants: List<BringInPlant>, room: String): BringInMoved {
        require(room.isNotBlank()) { "A room is needed." }
        val map = maps()
        val receipts = mutableListOf<RoomMoveReceipt>()
        var elsewhere = 0
        fun moved(stopped: Boolean = false) =
            BringInMoved(receipts, receipts.filter { it.cameIn }.map { it.id }, stopped, elsewhere)
        for (wanted in plants) try {
            val plant = plant(wanted.id) ?: continue
            val receipt = map.move(RoomMapItem(plant.id, plant.nickname.orEmpty(), wanted.placeId, cutting = false, shape = "Plant"), null, room)
            if (receipt != null) receipts += receipt
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is RoomMapChanged) {
                // The map refuses for other reasons too, like a room that was left, and those still stop the list
                val now = plant(wanted.id) ?: continue
                if (now.placeId != wanted.placeId) {
                    elsewhere++
                    continue
                }
            }
            if (receipts.isEmpty()) throw e
            return moved(stopped = true)
        }
        return moved()
    }

    /**
     * Puts every moved plant back where it came from, as Undo on the room map does, last move first, so a room
     * made for the moves is empty by the time the move that made it is undone. The count is how many went back.
     */
    suspend fun undo(receipts: List<RoomMoveReceipt>): Int {
        val map = maps()
        var back = 0
        for (receipt in receipts.asReversed()) if (map.undo(receipt)) back++
        return back
    }

    /**
     * Quarantine or a check for pests on the plants that came in from outside, as the web offers under its list.
     * A plant already in quarantine is left as it is, and a deleted one is skipped. The answers are saved
     * together, so a failure leaves none of them answered and trying again answers each plant once. The count
     * is how many were answered.
     */
    suspend fun inspect(ids: List<String>, quarantine: Boolean): Int {
        val map = maps()
        val eligible = ids.distinct().filter { id -> plant(id)?.let { !quarantine || it.quarantinedSince == null } == true }
        if (eligible.isEmpty()) return 0
        map.inspect(eligible, quarantine)
        return eligible.size
    }
}
