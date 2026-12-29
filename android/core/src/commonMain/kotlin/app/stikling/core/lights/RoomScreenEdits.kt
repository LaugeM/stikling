package app.stikling.core.lights

import app.stikling.core.edits.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import app.stikling.core.today.*
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

/** Editable web fields only: extensions stay on the original raw record. */
object RoomScreenEdits {
    val reading = listOf("placeId", "day", "time", "lux", "temperatureC", "humidityPercent", "window", "notes")
    val lamp = listOf("name", "placeId", "watts", "hoursPerDay", "notes")

    private val measured = listOf("lux", "temperatureC", "humidityPercent")

    fun fields(data: JsonObject, names: List<String>) = JsonObject(names.associateWith { data.webField(it) ?: JsonNull })

    /** A deletion may still be visible on this device when sync reads a different spelling. */
    fun needsRestore(row: RawRecord?) = row == null || !row.isLiveForLinks()

    /** Merge freshly read raw data under the pull lock. [touched] excludes display-rounding in untouched boxes. */
    fun save(id: String, kind: String, opened: RawRecord?, latest: RawRecord?, typed: JsonObject,
             touched: Set<String>, answers: EditAnswers, ctx: WriteContext,
             write: (JsonObject, RawRecord?) -> List<RecordWrite>): List<RecordWrite> {
        val names = when (kind) { "growLights" -> lamp; "placeReadings" -> reading; else -> error("Unknown form") }
        val key = RecordKey(ctx.space,kind,id)
        require(typed.keys.all { it in names } && touched.all { it in names })
        require(opened == null || opened.key == key)
        require(latest == null || latest.key == key)
        if (opened == null) {
            if (latest == null) return write(typed,null)
            // Reserved form id: a replay must never replace a changed record or revive a deletion.
            val already = write(typed,null).first() as RecordWrite.New
            require(!needsRestore(latest) && fields(already.record.data,names) == fields(latest.data,names))
            return emptyList()
        }
        // Let EditBase ask its normal deletion question and keep unstripped/unknown fields.
        // This is a view for merging only; no tombstone is changed until the owner confirms.
        val forMerge = if (latest != null && latest.data.isDeletedByNameOnly())
            latest.edit(latest.data.setEdits("deletedAt", latest.data.getValue("deletedAt"))) else latest
        val base = EditBase.of(forMerge, opened, answers, ctx)
        val old = fields(opened.data,names)
        val modified = JsonObject(old + typed.filterKeys { it in touched })
        // Each side can clear the values the other one kept, which leaves a reading with none. That is asked about.
        val newest = fields(base.row.data,names)
        val value = EditShape().merge(old,modified,newest,answers, errors = { merged ->
            if (kind == "placeReadings" && measured.all { merged[it] == null || merged[it] == JsonNull })
                listOf(RoomReadingProblem.NeedsValue) else emptyList()
        })
        // A conflict resolved to "newer" and an untouched form must not enqueue a new timestamp.
        if (!base.comesBack && value == newest) return emptyList()
        // The domain writer tidies its input. A note edit is not consent to trim someone else's
        // lamp name, or to round a more precise temperature just received from another device.
        val untouched = names.filter { value[it] == newest[it] }
        val writes = write(value,base.row).mapNotNull { w ->
            if (w !is RecordWrite.Edit || w.key != key) w else {
                val edits = w.edits.filterNot { edit ->
                    val field = (edit.path.first() as JsonStep.Field).name
                    untouched.any { field.isWebField(it) }
                }
                w.copy(edits=edits).takeIf { edits.isNotEmpty() }
            }
        }
        return base.writes(writes,ctx)
    }

    /** The same old-room merge resolution used by the web's room panel and shelf uploader. */
    fun places(rows: List<RawRecord>, ctx: WriteContext): Places = roomPlaces(rows,ctx,labels=true)

    data class Lamp(val raw: RawRecord, val inherited: Boolean)

    fun lamps(placeId: String, places: Places, rows: List<RawRecord>, zone: TimeZone): List<Lamp> {
        val here = places.find(guid(placeId)) ?: return emptyList()
        val parent = places.find(here.roomId)?.id
        return rows.filterNot { it.isDeleted() }.mapNotNull { r ->
            val owner = places.find(guid((r.data.webField("placeId") as? JsonPrimitive)?.content))?.id
            when { owner == here.id -> Lamp(r,false); owner != null && owner == parent -> Lamp(r,true); else -> null }
        }.sortedWith(compareBy<Lamp> { it.inherited }.thenBy {
            timestamp((it.raw.data.webField("createdAt") as? JsonPrimitive)?.content,zone)
        }.thenBy { it.raw.key.id })
    }
}
