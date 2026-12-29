package app.stikling.core.lights

import app.stikling.core.edits.*
import app.stikling.core.model.Place
import app.stikling.core.model.RecordReader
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
            require(!latest.isDeleted() && fields(already.record.data,names) == fields(latest.data,names))
            return emptyList()
        }
        val base = EditBase.of(latest, opened, answers, ctx)
        val old = fields(opened.data,names)
        val modified = JsonObject(old + typed.filterKeys { it in touched })
        // Each side can clear the values the other one kept, which leaves a reading with none. That is asked about.
        val value = EditShape().merge(old,modified,fields(base.row.data,names),answers, errors = { merged ->
            if (kind == "placeReadings" && measured.all { merged[it] == null || merged[it] == JsonNull })
                listOf(RoomReadingProblem.NeedsValue) else emptyList()
        })
        // A conflict resolved to "newer" and an untouched form must not enqueue a new timestamp.
        if (!base.comesBack && value == fields(base.row.data,names)) return emptyList()
        val writes = write(value,base.row).filterNot { it is RecordWrite.Edit && it.edits.isEmpty() }
        return base.writes(writes,ctx)
    }

    /** The same old-room merge resolution used by the web's room panel and shelf uploader. */
    fun places(rows: List<RawRecord>, ctx: WriteContext): Places {
        val reader=RecordReader(ctx.zone)
        return Places(rows.mapNotNull { row ->
            require(row.key.space==ctx.space && row.key.kind=="places")
            reader.decode<Place>(buildJsonObject {
                for (field in listOf("id","name","roomId","mergedIntoId","createdAt","updatedAt","deletedAt","leftOn")) {
                    row.data.webField(field)?.let { put(field,it) }
                }
            },keepMerges=true)
        })
    }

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
