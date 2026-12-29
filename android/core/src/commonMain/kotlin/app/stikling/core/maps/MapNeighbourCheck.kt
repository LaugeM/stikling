package app.stikling.core.maps

import app.stikling.core.rooms.*
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.toLocalDateTime

/** Called under the session's pull/write lock. A second tap or sync can already have dealt with the
 * neighbour. This is separate from checking a plant just brought indoors (which needs no pest case). */
suspend fun checkMapNeighbour(
    store: RecordStore, ctx: WriteContext, role: CollectionRole, language: String, room: String, plant: String,
): List<RecordWrite> {
    require(role == CollectionRole.Editor)
    val book = RoomMapReader(store, ctx.space, ctx.zone).load(language)
    if (book.rooms.none { it.id == room && !it.left }) return emptyList()
    val day = ctx.now.toLocalDateTime(ctx.zone).date
    val current = MapColourReader(store, ctx).load(book, room, day)
    if (current.pests[plant]?.mark != MapPest.ToCheck) return emptyList()
    return RoomMapMoves(store, ctx, role).inspect(plant, false)
}
