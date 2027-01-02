package app.stikling.core.flowering

import app.stikling.core.crosses.seedField
import app.stikling.core.crosses.SeedRecordEdits
import app.stikling.core.model.DotNetText
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.atTime
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

enum class FlowerStage(val historyKey: String, val english: String) {
    Buds("FloweringBuds", "Spike or buds"), InFlower("FloweringInFlower", "In flower"), Done("FloweringDone", "Done flowering")
}

/** A flowering mark and the optional history line are separate, ordered records. */
class FloweringWrites(private val context: WriteContext, role: CollectionRole) {
    private val writes = SeedRecordEdits(context, role)
    private val kind = RecordKinds.floweringMarks.name
    private val today = context.now.toLocalDateTime(context.zone).date
    private fun plantId(plant: RawRecord): String {
        writes.check(kind)
        require(plant.key.space == context.space && plant.key.kind == RecordKinds.plants.name)
        return plant.key.id
    }
    private fun newMark(plantId: String, stage: FlowerStage, date: String, entryId: String? = null) =
        writes.new(kind, buildJsonObject {
            put("plantId", plantId); put("stage", stage.name); put("on", date); put("timelineEntryId", entryId?.let(::JsonPrimitive) ?: JsonNull)
        })

    /** Mark a stage and keep the link to the history line written first. */
    fun mark(plant: RawRecord, stage: FlowerStage, day: LocalDate): List<RecordWrite> {
        val id = plantId(plant)
        require(day.year in 1..9999 && day <= today)
        val moment = if (day == today) context.now else day.atTime(12, 0).toInstant(context.zone, TransitionHandler.USE_OFFSET_BEFORE)
        val empty = JsonArray(emptyList())
        val line = buildJsonObject { put("key", stage.historyKey); put("args", empty) }
        val entry = writes.new(RecordKinds.timeline.name, buildJsonObject {
            put("createdBy", context.createdBy?.let { JsonPrimitive(requireNotNull(guid(it))) } ?: JsonNull)
            put("subjectType", "Plant"); put("subjectId", id)
            put("occurredAt", SeedRecordEdits.stamp(moment, context.zone.offsetAt(moment)))
            put("kind", "Change"); put("text", stage.english); put("lines", JsonArray(listOf(line)))
            put("event", "Flowering"); put("failReason", JsonNull); put("count", JsonNull); put("price", JsonNull)
            put("photoIds", empty); put("relatedType", JsonNull); put("relatedId", JsonNull); put("pestCaseId", JsonNull)
            put("pestTreatmentId", JsonNull); put("comesBackOn", JsonNull); put("cameBackDoneOn", JsonNull)
            put("mentions", JsonNull); put("edits", empty)
        })
        return listOf(entry, newMark(id, stage, day.toString(), entry.record.key.id))
    }

    /** Confirm today without adding a history line. */
    fun still(plant: RawRecord, stage: FlowerStage): RecordWrite.New =
        newMark(plantId(plant), stage, today.toString())

    private fun start(text: String): LocalDate {
        val full = when (text.length) {
            4 -> text + "-01-01"
            7 -> text + "-01"
            10 -> text
            else -> throw IllegalArgumentException("Expected a year, month or day.")
        }
        val d = LocalDate.parse(full)
        require(d.year in 1..9999 && d.toString() == full)
        return d
    }

    /** Save past marks at their original precision. Compare the first known day before allocating ids. */
    fun addPast(plant: RawRecord, buds: String?, flower: String, until: String?): List<RecordWrite> {
        val id = plantId(plant)
        val points = listOfNotNull(
            buds?.let { FlowerStage.Buds to DotNetText.trim(it) },
            FlowerStage.InFlower to DotNetText.trim(flower),
            until?.let { FlowerStage.Done to DotNetText.trim(it) }
        )
        val dates = points.map { start(it.second) }
        require(dates.all { it <= today } && dates.zipWithNext().all { (a, b) -> a <= b })
        return points.map { (stage, date) -> newMark(id, stage, date) }
    }

    /** Remove the mark, then its linked history line if that line still exists. */
    fun remove(mark: RawRecord, timeline: List<RawRecord>): List<RecordWrite> {
        writes.check(kind, mark)
        val reference = mark.data.seedField("timelineEntryId")
        val id = reference?.takeUnless { it == JsonNull }?.let { requireNotNull(guid(it.string)) }
        val linked = if (id == null) null else {
            val matches = timeline.filter { it.key.id == id }
            require(matches.size <= 1)
            matches.singleOrNull()
        }
        return writes.delete(kind, mark) +
            if (linked == null) emptyList() else writes.delete(RecordKinds.timeline.name, linked)
    }
}
