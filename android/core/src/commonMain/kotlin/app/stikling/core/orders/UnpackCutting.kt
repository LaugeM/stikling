package app.stikling.core.orders

import app.stikling.core.measurements.makeRecord
import app.stikling.core.model.Propagation
import app.stikling.core.model.RecordReader
import app.stikling.core.plantform.FullPlantFormWrites
import app.stikling.core.plantform.PlantLine
import app.stikling.core.propagations.validateBatch
import app.stikling.core.storage.RawRecord
import app.stikling.core.today.*
import kotlinx.datetime.*
import kotlinx.serialization.json.*

/** An order delivers one cutting in water. All the other fields keep Propagation's creation defaults. */
internal fun unpackCutting(id: String, on: LocalDate, fields: JsonObject, ctx: WriteContext): List<RecordWrite> {
    val result = makeRecord("propagations", {
        for (key in cuttingKeys) put(key, fields[key] ?: when (key) {
            "initialCount" -> JsonPrimitive(1)
            "pottedUpCount", "failedCount", "givenAwayCount", "splitOffCount" -> JsonPrimitive(0)
            "parentIsGuess", "hiddenFromPublicPage", "inPlantMedium" -> JsonPrimitive(false)
            "rootingAids", "traits" -> JsonArray(emptyList())
            "type" -> JsonPrimitive("Cutting"); "medium" -> JsonPrimitive("Water"); "stage" -> JsonPrimitive("Started")
            else -> JsonNull
        })
    }, id, ctx)
    val d = result.record.data
    val batch = requireNotNull(RecordReader(ctx.zone).decode<Propagation>(d))
    val today = ctx.now.toLocalDateTime(ctx.zone).date
    validateBatch(d, batch, false, today)
    val at = if (on == today) ctx.now else on.atTime(12, 0).toInstant(ctx.zone, TransitionHandler.USE_OFFSET_BEFORE)
    fun arg(key: String, v: JsonPrimitive) = buildJsonObject {
        for (k in listOf("text", "enum", "enums", "number", "day")) put(k, if (k == key) v else JsonNull)
    }
    val start = PlantLine("Started", "Started 1× cutting in Water", arg("number", JsonPrimitive(1)),
        arg("enum", JsonPrimitive("PropagationType.Cutting")), arg("enum", JsonPrimitive("GrowingMedium.Water")))
    val entry = FullPlantFormWrites.entry(id, PlantLogMoment(at, ctx.zone.offsetAt(at)), "Created", listOf(start), ctx).record
    val history = JsonObject(entry.data + ("subjectType" to JsonPrimitive("Propagation")))
    return listOf(result, RecordWrite.New(RawRecord.read(ctx.space, "timeline", history.toString())))
}

// Keep the wire order of the web model; an unpacked cutting has no parents, pots, photos or earlier history.
internal val cuttingKeys = """
    nickname collectionNumber genus species cultivar nameQualifier nameNote parentPlantId seedLotId parentIsGuess
    source sellerId arrivedIn verdict verdictReason verdictRating arrivalProblems arrivalNote type medium soilMixId
    soilBatchId container containerPotId placeId experiment startedOn rootedOn finishedOn firstRootOn firstLeafOn
    seedsGerminated firstGerminatedOn cormSizeMm rootingAids driedForHours waterChangeDays initialCount pottedUpCount
    failedCount givenAwayCount splitOffCount splitFromId stage notes traits sitterNote coverPhotoId hiddenFromPublicPage
    dormantSince attention attentionLater spareCount inPlantMedium
""".trim().split(Regex("""\s+"""))
