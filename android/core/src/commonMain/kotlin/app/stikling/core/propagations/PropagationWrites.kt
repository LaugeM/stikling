package app.stikling.core.propagations

import app.stikling.core.storage.webField
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.NameQualifier
import app.stikling.core.model.PropagationStage
import app.stikling.core.model.PropagationType
import app.stikling.core.stock.compareDecimal
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.hasValue
import app.stikling.core.sync.string
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.timestamp
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.daysUntil
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*
import kotlin.time.Instant

enum class PropagationMilestone { FirstRoot, FirstLeaf }

/** The dates of the stage sheet that are saved as they are, with the field each one is stored in. */
enum class PropagationDate(val field: String) {
    FirstRoot("firstRootOn"), FirstLeaf("firstLeafOn"), FirstGerminated("firstGerminatedOn")
}

/** Changes to the stored batch and its history, without replacing fields a newer client wrote. */
object PropagationWrites {
    fun setStage(record: RawRecord, stage: PropagationStage, seenToday: Boolean, role: CollectionRole,
                 context: WriteContext): List<RecordWrite> {
        val batch = Batch(record, role, context)
        batch.requireLive()
        if (batch.stage == stage) return emptyList()
        batch.requireActive()
        require(stage != PropagationStage.Done && stage != PropagationStage.Failed) { "Counts determine the final stage." }
        val stepForward = stage > batch.stage
        batch.stage = stage
        if (stepForward && seenToday && stage == PropagationStage.Rooting) {
            val sign = if (batch.type() == PropagationType.Seed) "firstGerminatedOn" else "firstRootOn"
            batch.first(sign, batch.today)
        }
        return batch.updated()
    }

    fun recordMilestone(record: RawRecord, milestone: PropagationMilestone, on: LocalDate?, role: CollectionRole,
                        context: WriteContext): List<RecordWrite> {
        val batch = Batch(record, role, context)
        batch.requireLive()
        batch.requireActive()
        val day = on ?: batch.today
        require(day in batch.started..batch.today) { "A milestone must be between the start day and today." }
        batch.set(if (milestone == PropagationMilestone.FirstRoot) "firstRootOn" else "firstLeafOn", JsonPrimitive(day.toString()))
        if (batch.day("firstRootOn") != null && batch.stage == PropagationStage.Started) batch.stage = PropagationStage.Rooting
        return batch.updated()
    }

    /**
     * The stage sheet's Remove, and its first seedling date. The web saves the batch as it is here,
     * with no history line, and a removed date doesn't step the stage back.
     */
    fun saveDate(record: RawRecord, date: PropagationDate, day: LocalDate?, role: CollectionRole,
                 context: WriteContext): List<RecordWrite> {
        val batch = Batch(record, role, context)
        batch.requireLive()
        batch.set(date.field, day?.let { JsonPrimitive(it.toString()) } ?: JsonNull)
        return listOf(batch.edit())
    }

    /** This adds a carried name note, not a timeline observation. */
    fun setNameNote(record: RawRecord, note: String, role: CollectionRole, context: WriteContext): List<RecordWrite> {
        val batch = Batch(record, role, context)
        val cleaned = DotNetText.trim(note)
        if (cleaned.isEmpty() || batch.deleted || !blank(batch.text("nameNote"))) return emptyList()
        batch.set("nameNote", JsonPrimitive(cleaned))
        return listOf(batch.edit())
    }

    private fun blank(value: String?) = value == null || value.all(DotNetText::isWhiteSpace)
    private val defaultStamp = Instant.parse("0001-01-01T00:00:00Z")
    private val savedOffset = Regex("([+-][0-9]{2}:[0-9]{2})$")
    // System.Text.Json omits zero fractional digits, but retains the original offset.
    private fun wireStamp(at: Instant, offset: UtcOffset = UtcOffset.ZERO): String {
        val full = RecordStamp.text(at, offset)
        return full.dropLast(6).trimEnd('0').trimEnd('.') + full.takeLast(6)
    }

    private val code = Regex("[0-9]{1,6}(?:[a-z]+[0-9]*)?(?:-[a-z]+[0-9]*)*")
    private class Batch(val record: RawRecord, role: CollectionRole, val context: WriteContext) {
        val original = record.data
        private val changed = mutableMapOf<String, JsonElement>()
        val today = context.now.toLocalDateTime(context.zone).date
        val started get() = day("startedOn") ?: LocalDate.parse("0001-01-01")
        init {
            require(context.space.owner == RecordOwner.Collection && record.key.space == context.space && record.key.kind == "propagations")
            require(role == CollectionRole.Editor) { "Only an editor may change a propagation." }
        }
        private fun value(key: String) = changed[key] ?: original.webField(key)
        fun set(key: String, value: JsonElement) {
            if (value == (original.webField(key) ?: JsonNull)) changed.remove(key) else changed[key] = value
        }
        fun text(key: String) = (value(key) as? JsonPrimitive)?.contentOrNull
        fun day(key: String) = text(key)?.let(LocalDate::parse)
        fun first(key: String, day: LocalDate) { if (text(key) == null) set(key, JsonPrimitive(day.toString())) }
        private fun count(key: String, default: Int = 0) = text(key)?.toInt() ?: default
        private val used get() = listOf("pottedUpCount", "failedCount", "givenAwayCount", "splitOffCount").sumOf { count(it).toLong() }

        // Core reads these enums with its strict converter, which ignores case and takes numbers.
        // A name it can't read refuses the write here, where Core would fail to read the record.
        fun type() = text("type")?.let { DotNetEnum.parse(it, PropagationType.entries, ignoreCase = true) }

        // A missing medium reads as Water, the model's default. An unreadable one reads as null, so it
        // never clears the soil mix and never asks for a water-change day.
        fun medium(): GrowingMedium? {
            val stored = text("medium") ?: return GrowingMedium.Water
            return DotNetEnum.parse(stored, GrowingMedium.entries, ignoreCase = true)
        }

        // The tolerant converter Core puts on the qualifier reads text tokens only, case sensitively.
        fun qualifier() = (value("nameQualifier") as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?.let { DotNetEnum.parse(it, NameQualifier.entries) }

        var stage: PropagationStage
            get() = text("stage")?.let {
                requireNotNull(DotNetEnum.parse(it, PropagationStage.entries, ignoreCase = true)) {
                    "The stored batch has an unknown stage."
                }
            } ?: PropagationStage.Started
            set(value) { set("stage", JsonPrimitive(value.name)) }
        // The web reads the last spelling, but sync uses the exact wire name for a tombstone.
        val deleted get() = original.hasValue("deletedAt") || original.webField("deletedAt")?.let { it != JsonNull } == true
        fun requireLive() = require(!deleted) { "The propagation is deleted." }
        fun requireActive() = require(stage != PropagationStage.Done && stage != PropagationStage.Failed) { "The propagation is finished." }

        fun updated(): List<RecordWrite> {
            val inMedium = medium()
            if (inMedium != null && inMedium != GrowingMedium.Soil) {
                set("soilMixId", JsonNull)
                set("soilBatchId", JsonNull)
            }
            if (text("parentPlantId") == null && value("parentIsGuess") == JsonPrimitive(true))
                set("parentIsGuess", JsonPrimitive(false))
            if (count("initialCount", 1) <= used) {
                stage = if (count("pottedUpCount").toLong() + count("givenAwayCount") > 0) PropagationStage.Done else PropagationStage.Failed
                first("finishedOn", today)
                listOf("dormantSince", "attention", "attentionLater").forEach { set(it, JsonNull) }
            }
            if (day("firstRootOn") != null && stage == PropagationStage.Started) stage = PropagationStage.Rooting
            if (stage == PropagationStage.Rooted) first("rootedOn", today)
            val write = edit()
            val changes = mutableListOf<Pair<String, JsonObject>>()
            val wasText = original.webField("stage")?.jsonPrimitive?.contentOrNull
            val was = if (wasText == null) PropagationStage.Started
            else requireNotNull(DotNetEnum.parse(wasText, PropagationStage.entries, ignoreCase = true)) {
                "The stored batch has an unknown stage."
            }
            if (was != stage) changes += "Stage: ${word(stage)} (was ${word(was)})" to line("StageChanged",
                arg("enum", JsonPrimitive("PropagationStage.${stage.name}")), arg("enum", JsonPrimitive("PropagationStage.${was.name}")))
            for ((field, sign) in listOf("firstRootOn" to "Root", "firstLeafOn" to "Leaf")) {
                if (original.webField(field) == value(field)) continue
                val elapsed = day(field)?.let { started.daysUntil(it).coerceAtLeast(0) } ?: continue
                changes += "First ${sign.lowercase()} on day $elapsed" to line("First${sign}OnDay", arg("number", JsonPrimitive(elapsed)))
            }
            return if (changes.isEmpty()) listOf(write) else listOf(write, history(changes))
        }

        fun edit(): RecordWrite.Edit {
            validate()
            if (text("createdAt")?.let { timestamp(it, context.zone) } in listOf(null, defaultStamp))
                set("createdAt", JsonPrimitive(wireStamp(context.now)))
            // Each reader may see a different clock. Correct a far-future one without losing a valid newer edit.
            val (next, previousText) = listOfNotNull(text("updatedAt"), original["updatedAt"].string)
                .mapNotNull { raw -> timestamp(raw, context.zone)?.let { SyncRules.nextUpdatedAt(it, context.now) to raw } }
                .maxByOrNull { it.first } ?: (SyncRules.nextUpdatedAt(defaultStamp, context.now) to null)
            // TouchUpdatedAt keeps the previous offset only when adding a tick to the previous clock.
            val offset = if (next > context.now && previousText != null)
                savedOffset.find(previousText)?.value?.let(UtcOffset::parse) ?: UtcOffset.ZERO else UtcOffset.ZERO
            changed["updatedAt"] = JsonPrimitive(wireStamp(next, offset))
            return RecordWrite.Edit(record.key, changed.flatMap { (field, value) -> original.setEdits(field, value) })
        }

        private fun validate() {
            val qualifier = qualifier()
            require(!blank(text("nickname")) || !blank(text("genus")) || qualifier == NameQualifier.Unknown)
            require(qualifier !in setOf(NameQualifier.Cf, NameQualifier.Aff) || !blank(text("species")))
            require(qualifier != NameQualifier.Sp || !blank(text("genus")))
            val number = DotNetText.trim(DotNetText.trim(text("collectionNumber").orEmpty()).lowercase().removePrefix("#"))
            require(number.isEmpty() || (number.length <= 24 && code.matches(number)))
            val initial = count("initialCount", 1)
            require(initial > 0 && used <= initial)
            require(listOf("pottedUpCount", "givenAwayCount", "splitOffCount", "failedCount", "spareCount")
                .all { count(it) >= 0 })
            require(count("seedsGerminated") in 0..initial)
            require(day("rootedOn")?.let { it >= started } != false)
            require(listOf("firstRootOn", "firstLeafOn", "firstGerminatedOn").all { day(it)?.let { d -> d in started..today } != false })
            require(day("dormantSince")?.let { it <= today } != false)
            storedDecimal(value("cormSizeMm"))?.let { size ->
                require(size != "0" && !size.startsWith('-') && compareDecimal(size, "200") <= 0)
            }
            if (medium() in setOf(GrowingMedium.Water, GrowingMedium.CormRiser))
                require(text("waterChangeDays")?.toInt()?.let { it in 1..60 } != false)
        }

        // The English words saved in the text. Seeds have their own, as in the web's Labels.Stage.
        private fun word(stage: PropagationStage) = if (type() != PropagationType.Seed) stage.name else when (stage) {
            PropagationStage.Started -> "Sown"
            PropagationStage.Rooting -> "Germinating"
            PropagationStage.Rooted -> "Sprouted"
            else -> stage.name
        }

        private fun history(changes: List<Pair<String, JsonObject>>): RecordWrite.New {
            val stamp = wireStamp(context.now)
            val entry = buildJsonObject {
                put("createdBy", context.createdBy?.let(::JsonPrimitive) ?: JsonNull)
                put("subjectType", "Propagation"); put("subjectId", record.key.id); put("occurredAt", stamp)
                put("kind", "Change"); put("text", changes.joinToString("\n") { it.first }); put("lines", JsonArray(changes.map { it.second }))
                listOf("event", "failReason", "count", "price").forEach { put(it, JsonNull) }
                put("photoIds", JsonArray(emptyList()))
                listOf("relatedType", "relatedId", "pestCaseId", "pestTreatmentId", "comesBackOn", "cameBackDoneOn", "mentions")
                    .forEach { put(it, JsonNull) }
                put("edits", JsonArray(emptyList())); put("id", context.newId()); put("createdAt", stamp); put("updatedAt", stamp)
                put("deletedAt", JsonNull)
            }
            return RecordWrite.New(RawRecord.read(context.space, "timeline", entry.toString()))
        }
        private fun line(key: String, vararg args: JsonObject) = buildJsonObject {
            put("key", key); put("args", JsonArray(args.toList()))
        }
        private fun arg(key: String, value: JsonPrimitive) = buildJsonObject {
            listOf("text", "enum", "enums", "number", "day").forEach { put(it, if (it == key) value else JsonNull) }
        }
    }
}
