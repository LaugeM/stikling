package app.stikling.core.lights

import app.stikling.core.measurements.idAt
import app.stikling.core.measurements.scoped
import app.stikling.core.model.Place
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.*
import app.stikling.core.today.Places
import app.stikling.core.today.WriteContext
import kotlinx.serialization.json.*

private val linkFields = listOf("roomId","mergedIntoId","createdAt","deletedAt")
private val displayFields = linkFields + listOf("name","leftOn","updatedAt")

/** Room buttons and light history must follow the very same merges. History needs no labels or move dates. */
internal fun roomPlaces(rows: List<RawRecord>, ctx: WriteContext, labels: Boolean): Places {
    val reader = RecordReader(ctx.zone)
    val fields = if (labels) displayFields else linkFields
    return Places(rows.scoped(ctx,"places").mapNotNull { row ->
        val data = row.data
        reader.decode<Place>(buildJsonObject {
            put("id",row.key.id)
            for (field in fields) data.webField(field)?.let { put(field,it) }
            // Keep the link even if only sync sees its tombstone. This is a view, not a restore.
            if (data.isDeletedByNameOnly()) put("deletedAt",data.getValue("deletedAt"))
        },keepMerges=true)?.also {
            data.idAt("roomId"); data.idAt("mergedIntoId")
        }
    })
}
