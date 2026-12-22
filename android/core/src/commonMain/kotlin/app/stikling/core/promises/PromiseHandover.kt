package app.stikling.core.promises

import app.stikling.core.model.*
import app.stikling.core.plantform.FullPlantFormWrites
import app.stikling.core.plantform.PlantLine
import app.stikling.core.plantform.formStamp
import app.stikling.core.plantform.formText
import app.stikling.core.plantform.formUpdated
import app.stikling.core.propagations.validateBatch
import app.stikling.core.storage.RawRecord
import app.stikling.core.today.PlantLogMoment
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.offsetAt
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

/** Defaults and field order come from UserSettings, not the current person's collection. */
internal fun newPromiseSettings(stamp: String) = buildJsonObject {
    put("theme", "System"); put("language", JsonNull); put("easyDay", JsonNull)
    for (field in listOf("photoReminder", "goodMonthsLine", "stocktakeReminder")) put(field, false)
    put("promisesOnToday", true); put("firstFrost", JsonNull); put("lastFrost", JsonNull)
    for (field in listOf("googlePhotos", "errorReportsOff", "dailyRound", "wateringReminder")) put(field, false)
    for (field in listOf("everydayNames", "recentChangesDays", "yearHiddenFor", "backListLength", "waterCheck",
        "roundDays", "cleanWeeks", "latitude", "quarantineDays", "potUpWarnCm", "emptyOuterPotMinutes")) put(field, JsonNull)
    put("quarantineNewPlants", false); put("calendarFeed", false); put("calendarLeaveOut", JsonNull)
    put("notifyAt", JsonNull); put("notifyOn", "EveryDay")
    for (field in listOf("notifyWeekdays", "ghostOpacity", "lengths", "temperatures", "dates", "clock", "textSize")) put(field, JsonNull)
    put("highContrast", false); put("reduceMotion", false); put("largeButtons", false); put("keepScreenOn", JsonNull)
    put("id", SETTINGS_ID); put("createdAt", stamp); put("updatedAt", stamp); put("deletedAt", JsonNull)
}

internal object PromiseHandover {
    /** CapacityAsync must be able to read the subject before the promise is written. */
    fun requireReadableBatch(data: JsonObject) {
        // These fields affect the later save but are not part of the list projection.
        for (field in listOf("rootedOn", "firstRootOn", "firstLeafOn", "firstGerminatedOn")) {
            data.text(field)?.let { day ->
                require(day.length == 10 && LocalDate.parse(day).year in 1..9999) { "Unreadable field: $field" }
            }
        }
        for (field in listOf("seedsGerminated", "spareCount")) {
            data[field]?.takeUnless { it == JsonNull }?.let {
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
        val batch = requireNotNull(RecordReader(ctx.zone).decode<Propagation>(data))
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
        validateBatch(JsonObject(data - "cormSizeMm"), batch, done, today)
        val total = batch.givenAwayCount + count
        val edits = mutableListOf(set("givenAwayCount", JsonPrimitive(total)))
        data["spareCount"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.int?.takeIf { it > 0 }?.let {
            edits += set("spareCount", JsonPrimitive(maxOf(0, it - count)))
        }
        if (done) {
            edits += set("stage", JsonPrimitive("Done"))
            if (batch.finishedOn == null) edits += set("finishedOn", JsonPrimitive(today.toString()))
            for (field in listOf("dormantSince", "attention", "attentionLater"))
                if (data[field]?.let { it != JsonNull } == true) edits += set(field, JsonNull)
        }
        if (data.stamp("createdAt", ctx) in listOf(null, MIN_INSTANT)) edits += set("createdAt", JsonPrimitive(formStamp(ctx.now)))
        data.stamp("updatedAt", ctx)
        edits += set("updatedAt", JsonPrimitive(formUpdated(data.text("updatedAt"), ctx)))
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
