package app.stikling.core.propagations

import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.Propagation
import app.stikling.core.plantform.formStamp
import app.stikling.core.storage.RawRecord
import app.stikling.core.today.Mentions
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.atTime
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

/** HistoryText saves English alongside the structured arguments used for translation. */
internal class PotUpHistory(private val context: WriteContext) {
    private val now = formStamp(context.now)

    private fun moment(day: LocalDate): String {
        val at = if (day == context.now.toLocalDateTime(context.zone).date) context.now
            else day.atTime(12, 0).toInstant(context.zone, TransitionHandler.USE_OFFSET_BEFORE)
        return formStamp(at, context.zone.offsetAt(at))
    }

    fun note(id: String, text: String, day: LocalDate?, comesBackOn: LocalDate? = null, picked: List<JsonObject> = emptyList()) =
        entry("Propagation", id, day, note = text, comesBackOn = comesBackOn, picked = picked)

    fun created(id: String, batch: String, day: LocalDate) =
        entry("Plant", id, day, listOf(Line("PottedUpFromPropagation", "Potted up from a propagation")),
            relatedType = "Propagation", relatedId = batch, kind = "Created")

    fun counted(batch: Propagation, request: PotUpRequest, names: List<String>, childId: String?): RecordWrite.New {
        val count = request.count
        val plants = names.joinToString(", ")
        val lines = mutableListOf(Line("PottedUp", "Potted up $count: $plants", number(count), text(plants)))
        if (count == batch.remainingCount) {
            val potted = batch.pottedUpCount + count
            val given = batch.givenAwayCount
            val failed = batch.failedCount
            val key = when {
                given > 0 && failed > 0 -> "FinishedAll"
                given > 0 -> "FinishedPottedGiven"
                failed > 0 -> "FinishedPottedFailed"
                else -> "FinishedPotted"
            }
            val outcome = buildList {
                add("$potted potted up")
                if (given > 0) add("$given given away")
                if (failed > 0) add("$failed failed")
            }
            val args = listOf(potted, given, failed).filter { it > 0 }.map(::number)
            lines += Line(key, "Finished: " + outcome.joinToString(", "), *args.toTypedArray())
        }
        return entry("Propagation", batch.id, request.date, lines, childId?.let { "Plant" }, childId, event = "PottedUp")
    }

    fun together(child: String, target: String, day: LocalDate, targetName: String) =
        entry("Plant", child, day, listOf(Line("PottedTogetherWith", "Potted together with $targetName", text(targetName))),
            "Plant", target)

    fun joined(target: String, child: String, day: LocalDate, name: String, total: Int) =
        entry("Plant", target, day, listOf(Line("PottedInWithIt", "$name potted in with it, $total in the pot now",
            text(name), number(total))), "Plant", child)

    // PotTogetherAsync supplies no names for rooms, pots or mixes. Only removals get lines.
    fun changes(id: String, request: PotUpRequest, target: JsonObject, medium: GrowingMedium): RecordWrite.New? {
        val lines = buildList {
            if (request.placeId != null && target.id("placeId") == null)
                add(Line("RemovedFromRoom", "Removed from its room"))
            if (medium != request.medium)
                add(Line("MediumChanged", "Now grows in ${label(medium)} (was ${label(request.medium)})",
                    mediumArg(medium), mediumArg(request.medium)))
            if (request.potId != null && target.id("innerPotId") == null)
                add(Line("TakenOutOfPot", "Taken out of its pot"))
            if (request.medium == GrowingMedium.Soil && request.soilMixId != null && target.id("soilMixId") == null)
                add(Line("MixRemoved", "No longer in a saved mix"))
            if (target["waterInOuterPot"] == JsonPrimitive(true)) {
                add(Line("WateredInOuterPot", "Now watered in the outer pot"))
                if (target.text("outerPotWatering") == "Wick")
                    add(Line("OuterPotWick", "Now has a wick into the outer pot's water"))
            }
        }
        return if (lines.isEmpty()) null else entry("Plant", id, null, lines)
    }

    private fun label(value: GrowingMedium) = when (value) {
        GrowingMedium.OrchidBark -> "Orchid bark"
        GrowingMedium.Leca -> "LECA"
        GrowingMedium.Pon -> "PON"
        GrowingMedium.Sphagnum -> "Sphagnum moss"
        GrowingMedium.CormRiser -> "Corm riser"
        else -> value.name
    }

    private class Line(val key: String, val english: String, vararg val args: JsonObject)

    private fun text(value: String) = arg("text", JsonPrimitive(value))
    private fun number(value: Int) = arg("number", JsonPrimitive(value))
    private fun mediumArg(value: GrowingMedium) = arg("enum", JsonPrimitive("GrowingMedium.$value"))
    private fun arg(key: String, value: JsonPrimitive) = buildJsonObject {
        for (field in listOf("text", "enum", "enums", "number", "day")) put(field, if (field == key) value else JsonNull)
    }

    private fun entry(
        type: String, id: String, day: LocalDate?, lines: List<Line> = emptyList(),
        relatedType: String? = null, relatedId: String? = null, event: String? = null,
        note: String? = null, kind: String = if (note == null) "Change" else "Note", comesBackOn: LocalDate? = null,
        picked: List<JsonObject> = emptyList(),
    ): RecordWrite.New {
        val data = buildJsonObject {
            put("createdBy", JsonPrimitive(context.createdBy))
            put("subjectType", type)
            put("subjectId", id)
            put("occurredAt", day?.let(::moment) ?: now)
            put("kind", kind)
            put("text", note ?: lines.joinToString("\n") { it.english })
            put("lines", if (note != null) JsonNull else JsonArray(lines.map { line ->
                buildJsonObject {
                    put("key", line.key)
                    put("args", JsonArray(line.args.toList()))
                }
            }))
            put("event", JsonPrimitive(event))
            for (field in listOf("failReason", "count", "price")) put(field, JsonNull)
            put("photoIds", JsonArray(emptyList()))
            put("relatedType", JsonPrimitive(relatedType))
            put("relatedId", JsonPrimitive(relatedId))
            for (field in listOf("pestCaseId", "pestTreatmentId", "comesBackOn", "cameBackDoneOn"))
                put(field, JsonNull)
            put("mentions", Mentions.wire(note, picked))
            if (comesBackOn != null) put("comesBackOn", comesBackOn.toString())
            put("edits", JsonArray(emptyList()))
            put("id", context.newId())
            put("createdAt", now)
            put("updatedAt", now)
            put("deletedAt", JsonNull)
        }
        return RecordWrite.New(RawRecord.read(context.space, "timeline", data.toString()))
    }
}
