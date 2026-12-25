package app.stikling.core.promises

import app.stikling.core.storage.isWebField
import app.stikling.core.plantform.updatedPast
import app.stikling.core.storage.webField
import app.stikling.core.storage.setEdits
import app.stikling.core.model.*
import app.stikling.core.plantform.FullPlantFormWrites
import app.stikling.core.plantform.PlantLine
import app.stikling.core.plantform.formStamp
import app.stikling.core.plantform.formText
import app.stikling.core.propagations.validateBatch
import app.stikling.core.storage.RawRecord
import app.stikling.core.today.PlantLogMoment
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.offsetAt
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

internal object PromiseHandover {
    private val batchFields = listOf("id", "nickname", "genus", "species", "cultivar", "stage", "type", "medium",
        "startedOn", "finishedOn", "rootedOn", "firstRootOn", "firstLeafOn", "firstGerminatedOn", "seedsGerminated",
        "waterChangeDays", "initialCount", "pottedUpCount", "failedCount", "givenAwayCount", "splitOffCount",
        "spareCount", "cormSizeMm", "dormantSince", "attention", "attentionLater", "createdAt", "updatedAt", "deletedAt")

    /**
     * A batch's fields under the names they are read by, whatever letter case they were stored in. Only for
     * reading. A save keeps one spelling of each edited field apart from the sync dates.
     */
    fun batchFieldNames(raw: JsonObject) =
        JsonObject(raw.entries.associate { (key, value) -> (batchFields.firstOrNull { it.isWebField(key) } ?: key) to value })

    /** CapacityAsync must be able to read the subject before the promise is written. */
    fun requireReadableBatch(data: JsonObject) {
        // These fields affect the later save but are not part of the list projection.
        for (field in listOf("rootedOn", "firstRootOn", "firstLeafOn", "firstGerminatedOn")) {
            data.text(field)?.let { day ->
                require(day.length == 10 && LocalDate.parse(day).year in 1..9999) { "Unreadable field: $field" }
            }
        }
        for (field in listOf("seedsGerminated", "spareCount")) {
            data.webField(field)?.takeUnless { it == JsonNull }?.let {
                require(it is JsonPrimitive && it.content.toIntOrNull() != null) { "Unreadable field: $field" }
            }
        }
        data.text("collectionNumber")
        data.number("cormSizeMm")
    }

    /** This is the batch save and history entry that follow the promise in GiveAwayAsync. */
    fun cuttings(raw: RawRecord, promise: Promise, price: JsonPrimitive?, ctx: WriteContext): List<RecordWrite> {
        val today = ctx.now.toLocalDateTime(ctx.zone).date
        val data = raw.data
        val named = batchFieldNames(data)
        val batch = requireNotNull(RecordReader(ctx.zone).decode<Propagation>(named))
        val count = promise.count ?: 1
        require(batch.isActive && count in 1..batch.remainingCount && today >= batch.startedOn)
        require(listOf(batch.pottedUpCount, batch.failedCount, batch.givenAwayCount, batch.splitOffCount).all { it >= 0 })
        val done = count == batch.remainingCount
        // The size limit belongs to the save, after settlement. Never round through Double.
        data.number("cormSizeMm")?.let {
            val plain = decimalPlain(it.content)
            require(!plain.startsWith('-') && plain != "0" &&
                (plain == "200" || plain.substringBefore('.').toIntOrNull() in 0..199))
        }
        validateBatch(JsonObject(named - "cormSizeMm"), batch, done, today)
        val total = batch.givenAwayCount + count
        val edits = data.setEdits("givenAwayCount", JsonPrimitive(total)).toMutableList()
        data.webField("spareCount")?.takeUnless { it == JsonNull }?.jsonPrimitive?.int?.takeIf { it > 0 }?.let {
            edits += data.setEdits("spareCount", JsonPrimitive(maxOf(0, it - count)))
        }
        if (done) {
            edits += data.setEdits("stage", JsonPrimitive("Done"))
            if (batch.finishedOn == null) edits += data.setEdits("finishedOn", JsonPrimitive(today.toString()))
            for (field in listOf("dormantSince", "attention", "attentionLater"))
                if (data.webField(field)?.let { it != JsonNull } == true) edits += data.setEdits(field, JsonNull)
        }
        if (data.stamp("createdAt", ctx) in listOf(null, MIN_INSTANT)) edits += data.setEdits("createdAt", JsonPrimitive(formStamp(ctx.now)))
        data.stamp("updatedAt", ctx)
        edits += data.setEdits("updatedAt", JsonPrimitive(updatedPast(data, ctx)))
        val who = formText(promise.to)
        // The promise repository requires a recipient before the batch can be changed.
        requireNotNull(who)
        val number = arg("number", JsonPrimitive(count))
        val name = arg("text", JsonPrimitive(who))
        val lines = mutableListOf(
            if (price == null) PlantLine("GaveToWho", "Gave $count to $who", number, name)
            else PlantLine("SoldToWho", "Sold $count to $who for " + displayPrice(price.content), number, name, arg("number", price))
        )
        if (done) {
            val potted = batch.pottedUpCount
            val failed = batch.failedCount
            val key = when {
                potted > 0 && failed > 0 -> "FinishedAll"
                potted > 0 -> "FinishedPottedGiven"
                failed > 0 -> "FinishedGivenFailed"
                else -> "FinishedGiven"
            }
            val parts = listOf(potted to "potted up", total to "given away", failed to "failed").filter { it.first > 0 }
            lines += PlantLine(key, "Finished: " + parts.joinToString(", ") { (n, text) -> "$n $text" },
                *parts.map { arg("number", JsonPrimitive(it.first)) }.toTypedArray())
        }
        val template = FullPlantFormWrites.entry(batch.id, PlantLogMoment(ctx.now, ctx.zone.offsetAt(ctx.now)),
            "Change", lines, ctx, event = "GaveAway")
        val history = template.record.edit(listOf(set("subjectType", JsonPrimitive("Propagation")),
            set("count", JsonPrimitive(count)), set("price", price ?: JsonNull)))
        return listOf(RecordWrite.Edit(raw.key, edits), RecordWrite.New(history))
    }

    private fun arg(key: String, value: JsonPrimitive) = buildJsonObject {
        for (field in listOf("text", "enum", "enums", "number", "day")) put(field, if (field == key) value else JsonNull)
    }

    // The English history uses the 0.## decimal format, not a binary floating point price.
    private fun displayPrice(raw: String): String {
        val plain = decimalPlain(raw)
        val halves = plain.split('.')
        if (halves.size == 1 || halves[1].length <= 2) return plain
        val cents = (halves[0] + halves[1].take(2)).toCharArray()
        var carry = halves[1][2] >= '5'
        for (i in cents.indices.reversed()) {
            if (!carry) break
            if (cents[i] == '9') cents[i] = '0' else { cents[i]++; carry = false }
        }
        val rounded = (if (carry) "1" else "") + cents.concatToString()
        return (rounded.dropLast(2) + "." + rounded.takeLast(2)).trimEnd('0').trimEnd('.')
    }
}
