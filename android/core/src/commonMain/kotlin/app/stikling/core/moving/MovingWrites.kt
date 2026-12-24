package app.stikling.core.moving

import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetText
import app.stikling.core.model.Place
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.timestamp
import app.stikling.core.today.Places
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

/** Reopens a former room, including spots that belonged to rooms merged into it. */
class MovingWrites(private val c: WriteContext, private val role: CollectionRole) {
    fun useAgain(rows: List<RawRecord>, roomOrSpotId: String): List<RecordWrite> {
        authorize(c,role,"places")
        val stored = rows.scoped(c,"places").associateBy { it.key.id }
        val places = roomDirectory(c,stored.values)
        val room = requireNotNull(places.roomOf(id(roomOrSpotId))) { "The room no longer exists." }
        return (places.spotsIn(room.id) + room).filter { it.leftOn != null }.map { p ->
            require(DotNetText.trim(p.name).isNotEmpty() && (p.roomId != null || '/' !in p.name)) { "Invalid place name." }
            edit(stored.getValue(p.id), buildJsonObject { put("leftOn",JsonNull) }, c)
        }
    }
}

internal fun roomDirectory(c: WriteContext, rows: Collection<RawRecord>) = Places(rows.map { row ->
    val d = row.data
    // The web reads the entire Place before using its room links. An absent flag defaults to
    // false, but an explicitly null or non-boolean flag makes the row unreadable.
    for (flag in listOf("outdoors", "frostFree")) {
        if (d.webField(flag) != null) requireNotNull(d.bool(flag)) { "Invalid room flag: $flag." }
    }
    Place(row.key.id, name = d.text("name").orEmpty(), roomId = d.idAt("roomId"),
        mergedIntoId = d.idAt("mergedIntoId"), leftOn = d.text("leftOn")?.let(LocalDate::parse),
        createdAt = d.instant("createdAt",c), updatedAt = d.instant("updatedAt",c),
        deletedAt = d.text("deletedAt")?.let { requireNotNull(timestamp(it,c.zone)) })
})
