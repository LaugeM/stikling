package app.stikling.today

import app.stikling.ActiveRecords
import app.stikling.core.model.Place
import app.stikling.core.model.Plant
import app.stikling.core.model.RecordReader
import app.stikling.core.rooms.RoomMapItem
import app.stikling.core.rooms.RoomMoveReceipt
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.Places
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
) {
    val moved get() = receipts.size
}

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
     * Moves [ids] to [room], as the person picked it, like "Kitchen" or "Kitchen / Windowsill". A room or spot
     * that isn't there yet is made, as a move to a typed name does on the map. A plant already there or gone
     * from the collection is left alone. Each move is saved by itself. When one fails after others were saved,
     * those are still returned, so they can be undone and checked for pests. Throws when nothing was moved.
     */
    suspend fun move(ids: List<String>, room: String): BringInMoved {
        require(room.isNotBlank()) { "A room is needed." }
        val places = Places(
            store.list(active.space, RecordKinds.places.name).mapNotNull {
                RecordReader(zone).decode<Place>(it.data, keepMerges = true)
            },
        )
        val map = maps()
        val receipts = mutableListOf<RoomMoveReceipt>()
        fun moved(stopped: Boolean = false) = BringInMoved(receipts, receipts.filter { it.cameIn }.map { it.id }, stopped)
        for (id in ids) try {
            val plant = plant(id) ?: continue
            val at = places.find(plant.placeId)?.id
            val receipt = map.move(RoomMapItem(plant.id, plant.nickname.orEmpty(), at, cutting = false, shape = "Plant"), null, room)
            if (receipt != null) receipts += receipt
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (receipts.isEmpty()) throw e
            return moved(stopped = true)
        }
        return moved()
    }

    /** Puts every moved plant back where it came from, as Undo on the room map does. The count is how many went back. */
    suspend fun undo(receipts: List<RoomMoveReceipt>): Int {
        val map = maps()
        var back = 0
        for (receipt in receipts) if (map.undo(receipt)) back++
        return back
    }

    /**
     * Quarantine or a check for pests on the plants that came in from outside, as the web offers under its list.
     * A plant already in quarantine is left as it is, and a deleted one is skipped. The count is how many were answered.
     */
    suspend fun inspect(ids: List<String>, quarantine: Boolean): Int {
        val map = maps()
        val eligible = ids.filter { id -> plant(id)?.let { !quarantine || it.quarantinedSince == null } == true }
        for (id in eligible) map.inspect(id, quarantine)
        return eligible.size
    }
}
