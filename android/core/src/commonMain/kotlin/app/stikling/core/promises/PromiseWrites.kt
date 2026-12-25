package app.stikling.core.promises

import app.stikling.core.plantform.updatedPast
import app.stikling.core.sync.updatedToPass
import app.stikling.core.model.*
import app.stikling.core.plantform.*
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.core.crosses.seedFieldName
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.*

/** Complete snapshots from the current collection. */
data class PromiseRecords(
    val promises: List<RawRecord>,
    val subjects: List<RawRecord>,
)

/**
 * A write the rules refuse, with the reason the C# service gives it, so a caller can say it in words.
 * Every one is an [IllegalArgumentException], as the golden vectors expect.
 */
sealed class PromiseRefused(message: String) : IllegalArgumentException(message) {
    /** The promise was changed somewhere else since the caller read it. */
    class Stale : PromiseRefused("The promise was changed somewhere else.")
    /** The promise is already handed over, sold or dropped. */
    class Settled : PromiseRefused("The promise is already settled.")
    /** Only an open promise can be handed over. */
    class NotOpen : PromiseRefused("The promise is not open.")
    /** What the promise is of is not stored any more. */
    class SubjectGone : PromiseRefused("What was promised is gone.")
    /** What the promise is of is used up or has left the collection. */
    class UsedUp : PromiseRefused("There is nothing left of it.")
    /** A reservation or handover asks for more than is left. [left] is what is left for others. */
    class TooMany(val left: Int) : PromiseRefused("Only $left is left.")
    /** The day it was promised is after today. */
    class Future : PromiseRefused("The day can't be in the future.")
}

/**
 * The caller supplies its original copy as well as a fresh snapshot. Apply a successful result in order
 * in one transaction. A refused operation makes no writes. A partially successful handover explicitly
 * returns writes already made by Core so a caller cannot accidentally hand over the same promise twice.
 * The person's "promises on Today" choice is not among them, since it has rules of its own in the settings.
 * These rules never perform I/O.
 */
class PromiseWrites(private val context: WriteContext, private val role: CollectionRole, private val stored: PromiseRecords) {
    private val reader = RecordReader(context.zone)
    private val today = context.now.toLocalDateTime(context.zone).date
    private val now = formStamp(context.now)
    private val promises = stored.promises.associateBy { it.key.id }
    private val subjects = stored.subjects.associateBy { it.key.kind to it.key.id }
    private val settled = setOf(PromiseState.HandedOver, PromiseState.Sold, PromiseState.Dropped)

    init {
        require(context.space.owner == RecordOwner.Collection)
        require(stored.promises.all { it.key.space == context.space && it.key.kind == "promises" })
        require(stored.subjects.all { it.key.space == context.space && it.key.kind in kinds.values })
        require(promises.size == stored.promises.size && subjects.size == stored.subjects.size)
    }

    private fun permit() {
        require(HelperSync.maySend("promises", "{}", context.createdBy.orEmpty(), role)) { "This role cannot write promises." }
    }

    private fun plant(raw: JsonObject): Plant = requireNotNull(reader.decode<Plant>(plantFieldNames(raw)))
    /** The plant form writes the names it knows, so the stored record's other spellings are changed with them. */
    private fun everySpelling(plant: RawRecord, writes: List<RecordWrite>) = writes.map { write ->
        if (write !is RecordWrite.Edit || write.key != plant.key) write
        else RecordWrite.Edit(write.key, write.edits.flatMap { edit ->
            val field = (edit.path.singleOrNull() as? JsonStep.Field)?.name
            if (field != null && edit is JsonEdit.Set) plant.data.setEdits(field, edit.value) else listOf(edit)
        })
    }
    private fun read(raw: JsonObject): Promise = requireNotNull(reader.decode<Promise>(promiseFieldNames(raw)))
    private fun live(id: String): RawRecord? = promises[requireNotNull(guid(id))]?.takeUnless { deleted(it.data) }
    private fun deleted(data: JsonObject): Boolean = data.stamp(data.seedFieldName("deletedAt"), context) != null
    private fun current(record: RawRecord, copy: JsonObject, matchState: Boolean): Promise {
        val existing = read(record.data)
        val seen = read(copy)
        if (existing.state in settled) throw PromiseRefused.Settled()
        if (existing.updatedAt != seen.updatedAt) throw PromiseRefused.Stale()
        if (matchState && existing.state != seen.state) throw PromiseRefused.Stale()
        return existing
    }

    /** Create accepts the form values (not entity metadata) and allocates its id through the context. */
    fun create(fields: JsonObject): List<RecordWrite> {
        permit()
        require(fields.keys.none { it in stamps })
        // A temporary valid key permits all validation before the caller needs to allocate an id.
        val synthetic = JsonObject(fields + ("id" to JsonPrimitive("00000000-0000-0000-0000-000000000001")))
        val form = read(synthetic)
        require(form.state !in handed)
        checkSubject(form, handover = false, excluded = null)
        val values = normalized(synthetic, form, trim = true)
        val id = requireNotNull(guid(context.newId()))
        require(id != EMPTY_ID && id !in promises) { "An existing promise id cannot be reused." }
        val fresh = buildJsonObject {
            values.forEach { (key, value) -> put(key, value) }
            put("id", id); put("createdAt", now); put("updatedAt", now); put("deletedAt", JsonNull)
            fields.filterKeys { it !in values }.forEach { (key, value) -> put(key, value) }
        }
        return listOf(RecordWrite.New(RawRecord.read(context.space, "promises", fresh.toString())))
    }

    /**
     * A new promise's form saved a second time, when the first save stored [id]. The same content is saved
     * already. Anything else is an edit of the promise as it was made, so one changed or settled since is refused.
     */
    fun createAgain(id: String, fields: JsonObject): List<RecordWrite> {
        permit()
        require(fields.keys.none { it in stamps })
        val record = requireNotNull(promises[requireNotNull(guid(id))])
        val stored = promiseFieldNames(record.data)
        val made = read(record.data)
        val draft = JsonObject(stored + fields + mapOf(
            "madeOn" to JsonPrimitive(made.madeOn.toString()),
            "updatedAt" to (stored["createdAt"] ?: JsonNull),
            "deletedAt" to JsonNull))
        if (!deleted(record.data)) {
            val was = normalized(stored, made, trim = false, validate = false)
            val next = normalized(draft, read(draft), trim = true, validate = false)
            if (was.all { (key, value) -> sameValue(key, value, next.getValue(key)) }) return emptyList()
        }
        return edit(draft)
    }

    /** Saving an open form restores a remotely deleted row; a wholly absent original cannot be edited. */
    fun edit(draft: JsonObject): List<RecordWrite> {
        permit()
        val id = requireNotNull(guid(draft.text("id")))
        val record = requireNotNull(promises[id]) { "Missing promise." }
        val restoring = deleted(record.data)
        val before = if (restoring) read(JsonObject(record.data.filterKeys { !it.isWebField("deletedAt") }))
            else current(record, draft, false)
        val form = read(draft)
        require(form.state !in handed)
        if (!restoring) require(before.of == form.of && before.subjectId == form.subjectId)
        if (restoring || before.state != form.state || before.count != form.count) checkSubject(form, false, id)
        val next = normalized(draft, form, trim = true).toMutableMap()
        val previous: MutableMap<String, JsonElement?> = normalized(record.data, before, trim = false, validate = false).toMutableMap()
        if (restoring) {
            require(!deleted(draft)) { "Only a live form can restore a deleted promise." }
            val key = record.data.seedFieldName("deletedAt")
            next[key] = JsonNull
            previous[key] = record.data.getValue(key)
            val draftCreated = draft.stamp("createdAt", context)
            if (draftCreated != null && draftCreated != MIN_INSTANT && draftCreated != record.data.stamp("createdAt", context)) {
                next["createdAt"] = draft.getValue("createdAt")
                previous["createdAt"] = record.data.webField("createdAt") ?: JsonNull
            }
            // The deletion may have been stripped of what a newer version wrote, so the form's copy brings that back too.
            val known = next.keys + stamps
            for ((name, value) in draft) if (known.none { it.isWebField(name) }) {
                next[name] = value
                previous[name] = record.data[name]
            }
        } else if (before.state != form.state) next["stateSince"] = JsonPrimitive(today.toString())
        return listOf(saved(record, next, previous, if (restoring) draft else record.data))
    }

    fun setState(copy: JsonObject, state: PromiseState): List<RecordWrite> {
        permit()
        require(state !in handed)
        val record = live(requireNotNull(copy.text("id"))) ?: throw PromiseRefused.Stale()
        val before = current(record, copy, true)
        if (state == before.state) return emptyList()
        val changed = before.copy(state = state)
        if (state == PromiseState.Asked || state == PromiseState.Reserved) checkSubject(changed, false, record.key.id)
        return listOf(stateWrite(record, changed))
    }

    data class HandOver(val writes: List<RecordWrite>, val subjectFailed: Boolean)

    fun handOver(copy: JsonObject, sold: Boolean): HandOver {
        permit()
        val record = live(requireNotNull(copy.text("id"))) ?: throw PromiseRefused.Stale()
        // Asked in the C# service's order, so a settled one is told as not open here
        if (!read(record.data).isOpen) throw PromiseRefused.NotOpen()
        val entry = current(record, copy, true)
        require(entry.of != null)
        val subject = requireNotNull(checkSubject(entry, true, record.key.id))
        val writes = mutableListOf<RecordWrite>(stateWrite(record, entry.copy(state = if (sold) PromiseState.Sold else PromiseState.HandedOver)))
        // Before determining any partial result, refuse unreadable links which might affect it.
        val followers = if (entry.of == PromiseOf.Plant) stored.subjects.filter { other ->
            if (other.key.kind != "plants" || other.key == subject.key || deleted(other.data)) false
            else {
                val host = other.data.text("pottedWithPlantId")?.let { requireNotNull(guid(it)) }
                host == subject.key.id && !PlantRow(plantAsRead(other).data).gone
            }
        }.sortedBy { it.key.id } else emptyList()
        if (entry.of == PromiseOf.Plant) require((followers + subject).all { PlantRecordRules.readable(plantAsRead(it).data) })
        try {
            when (entry.of) {
            PromiseOf.Plant -> {
                val changes = buildJsonObject {
                    put("status", if (sold) "Sold" else "GivenAway")
                    put("leftTo", JsonPrimitive(entry.to))
                    put("soldPrice", if (sold) record.data.number("price") ?: JsonNull else JsonNull)
                }
                val hostWrites = FullPlantFormWrites.setStatus(subject, changes, emptyList(), role, context)
                writes.addAll(everySpelling(subject, hostWrites))
                val edit = hostWrites.filterIsInstance<RecordWrite.Edit>().single()
                val saved = PlantRow(plantAsRead(subject.editToSave(edit.edits)).data)
                for (other in followers) {
                    // The rules read the plant as the web does. What is saved goes on the record as it is stored.
                    val read = plantAsRead(other)
                    val follow = LinkedHashMap(read.data)
                    follow["status"] = JsonPrimitive(saved.status.name)
                    follow["potsTaken"] = JsonPrimitive("None")
                    for (key in listOf("leftTo", "leftFor", "causeOfDeath", "getAgainWhy"))
                        follow[key] = JsonPrimitive(saved.text(key))
                    follow["leftBecause"] = JsonPrimitive(saved.tolerant("leftBecause", LeftBecauseName.entries)?.name)
                    follow["getAgain"] = JsonPrimitive(saved.tolerant("getAgain", GetAgainName.entries)?.name)
                    writes.addAll(everySpelling(other, FullPlantFormWrites.update(read, follow, PlantLookups(), context)))
                }
            }
            PromiseOf.Propagation -> writes.addAll(PromiseHandover.cuttings(subject, entry, if (sold) record.data.number("price") else null, context))
            else -> Unit
            }
        } catch (_: IllegalArgumentException) {
            return HandOver(writes.toList(), subjectFailed = true)
        }
        return HandOver(writes.toList(), subjectFailed = false)
    }

    fun delete(id: String): List<RecordWrite> {
        permit()
        val record = live(id) ?: return emptyList()
        val time = stamp(record)
        return listOf(RecordWrite.Edit(record.key,
            record.data.setEdits("updatedAt", time) + record.data.setEdits("deletedAt", time)))
    }

    private fun stateWrite(record: RawRecord, changed: Promise): RecordWrite.Edit {
        normalized(record.data, changed, trim = false)
        return saved(record, mapOf("state" to JsonPrimitive(changed.state?.name), "stateSince" to JsonPrimitive(today.toString())),
            mapOf("state" to JsonPrimitive(read(record.data).state?.name), "stateSince" to record.data.webField("stateSince")))
    }

    private fun normalized(data: JsonObject, form: Promise, trim: Boolean, validate: Boolean = true): JsonObject {
        val to = if (trim) formText(form.to) else form.to
        val note = data.text("note").let { if (trim) formText(it) else it }
        val price = data.number("price")
        val since = data.text("stateSince")?.let(LocalDate::parse)
        if (validate) {
            require(form.of != null && guid(form.subjectId) !in listOf(null, EMPTY_ID))
            require(formText(to)?.length in 1..120 && (form.count ?: 1) >= 1)
            require(price?.content?.let { !decimalPlain(it).startsWith('-') } != false)
            require(form.madeOn > MIN_DAY)
            if (form.madeOn > today) throw PromiseRefused.Future()
        }
        return buildJsonObject {
            put("of", JsonPrimitive(form.of?.name)); put("subjectId", requireNotNull(guid(form.subjectId)))
            put("to", JsonPrimitive(to)); put("count", JsonPrimitive(form.count)); put("price", price ?: JsonNull)
            put("state", JsonPrimitive(form.state?.name)); put("madeOn", form.madeOn.toString())
            put("stateSince", JsonPrimitive(since?.toString())); put("note", JsonPrimitive(note))
        }
    }

    private fun checkSubject(form: Promise, handover: Boolean, excluded: String?): RawRecord? {
        val of = form.of ?: return null
        if (form.state == null || form.state == PromiseState.Dropped) return null
        val raw = subjects[kinds.getValue(of) to form.subjectId]?.takeUnless { deleted(it.data) }
            ?: throw PromiseRefused.SubjectGone()
        val mustBeLeft = handover || form.state != PromiseState.OwedBack
        val row = raw.data
        val capacity: Int? = when (of) {
            PromiseOf.Plant -> {
                val plant = plant(row)
                if (mustBeLeft && (plant.status != PlantStatus.Active || PlantRow(plantAsRead(raw).data).gone)) throw PromiseRefused.UsedUp()
                1
            }
            PromiseOf.Propagation -> {
                PromiseHandover.requireReadableBatch(row)
                val batch = requireNotNull(reader.decode<Propagation>(PromiseHandover.batchFieldNames(row)))
                if (mustBeLeft && (!batch.isActive || batch.remainingCount < 1)) throw PromiseRefused.UsedUp()
                maxOf(0, batch.remainingCount)
            }
            PromiseOf.Pollen, PromiseOf.SeedLot -> {
                val used = row.text("usedUpOn")?.let(LocalDate::parse)
                if (mustBeLeft && used != null) throw PromiseRefused.UsedUp()
                if (of == PromiseOf.Pollen) null else seedCount(row)
            }
        }
        if (capacity != null && (handover || form.state == PromiseState.Reserved)) {
            val taken = promises.values.asSequence().filter { it.key.id != excluded && !deleted(it.data) }
                .map { read(it.data) }.filter { it.isReserved && it.of == of && it.subjectId == form.subjectId }
                .sumOf { (it.count ?: 1).toLong() }
            val left = maxOf(0L, capacity.toLong() - taken)
            if ((form.count ?: 1) > left) throw PromiseRefused.TooMany(left.toInt())
        }
        return raw
    }

    private fun seedCount(row: JsonObject): Int? {
        val about = row.webField("amountIsAbout")?.let { require(it is JsonPrimitive && !it.isString); it.boolean } ?: false
        if (about || (row.webField("amountUnit") as? JsonPrimitive)?.takeIf { it.isString }
                ?.let { DotNetEnum.parse(it.content, SeedUnit.entries) } == SeedUnit.Grams) return null
        val amount = row.number("amount")?.let { decimalPlain(it.content) } ?: return null
        if (amount.startsWith('-')) return null
        val n = amount.substringBefore('.').toIntOrNull() ?: return null
        val fraction = amount.substringAfter('.', "")
        if (n < 1 || (n == Int.MAX_VALUE && fraction.any { it != '0' })) return null
        val mid = fraction.trimEnd('0').compareTo("5")
        return if (mid > 0 || mid == 0 && n % 2 == 1) n + 1 else n
    }

    private fun stamp(record: RawRecord): JsonPrimitive {
        record.data.stamp("updatedAt", context)
        return JsonPrimitive(updatedPast(record.data, context))
    }

    private fun saved(record: RawRecord, next: Map<String, JsonElement>, previous: Map<String, JsonElement?>,
                      stampSource: JsonObject = record.data): RecordWrite.Edit {
        val edits = next.flatMap { (key, value) ->
            if (sameValue(key, previous[key] ?: JsonNull, value)) emptyList() else record.data.setEdits(key, value)
        }.toMutableList()
        if (stampSource.stamp("createdAt", context) in listOf(null, MIN_INSTANT))
            edits.addAll(record.data.setEdits("createdAt", JsonPrimitive(now)))
        // A restored row has to win over its deletion, also when that came from a clock that is ahead.
        stampSource.stamp("updatedAt", context)
        record.data.stamp("updatedAt", context)
        val latest = updatedToPass(stampSource, record.data, now = context.now, zone = context.zone)
        edits.addAll(record.data.setEdits("updatedAt", JsonPrimitive(formUpdated(latest, context))))
        return RecordWrite.Edit(record.key, edits)
    }

    private fun sameValue(key: String, old: JsonElement, value: JsonElement) =
        old == value || key == "price" && old is JsonPrimitive && old != JsonNull &&
            value is JsonPrimitive && value != JsonNull && decimalPlain(old.content) == decimalPlain(value.content)

    companion object {
        private val stamps = setOf("id", "createdAt", "updatedAt", "deletedAt")
        private val kinds = mapOf(PromiseOf.Plant to "plants", PromiseOf.Propagation to "propagations",
            PromiseOf.SeedLot to "seedLots", PromiseOf.Pollen to "pollen")
        private val handed = setOf(PromiseState.HandedOver, PromiseState.Sold)
    }

    private enum class SeedUnit { Seeds, Grams }
}

internal fun set(key: String, value: JsonElement) = JsonEdit.Set(listOf(JsonStep.Field(key)), value)
/** A promise's known fields under the names they are decoded by, whatever letter case they were stored in. */
internal fun promiseFieldNames(raw: JsonObject) =
    JsonObject(raw.entries.associate { (key, value) -> (promiseFields.firstOrNull { it.isWebField(key) } ?: key) to value })

private val promiseFields = listOf("id", "of", "subjectId", "to", "count", "state", "madeOn", "createdAt", "updatedAt",
    "deletedAt", "stateSince", "price", "note")

/** A plant's fields under the names they are decoded by, whatever letter case they were stored in. */
private fun plantFieldNames(raw: JsonObject) =
    JsonObject(raw.entries.associate { (key, value) -> (plantFields.firstOrNull { it.isWebField(key) } ?: key) to value })

@OptIn(ExperimentalSerializationApi::class)
private val plantFields = Plant.serializer().descriptor.let { plant -> List(plant.elementsCount, plant::getElementName) }

internal fun JsonObject.text(name: String): String? {
    val value = webField(name) ?: return null
    if (value == JsonNull) return null
    require(value is JsonPrimitive && value.isString) { "Unreadable field: $name" }
    return value.content
}

internal fun JsonObject.stamp(key: String, context: WriteContext) =
    text(key)?.let { requireNotNull(timestamp(it, context.zone)) { "Unreadable timestamp: $key" } }

internal fun JsonObject.number(name: String): JsonPrimitive? {
    val value = webField(name) ?: return null
    if (value == JsonNull) return null
    require(value is JsonPrimitive)
    val plain = if (name == "price" || value.isString) requireNotNull(storedDecimal(value))
        else decimalPlain(value.content)
    // Keep an ordinary numeric token's scale when it was already exact. Quoted and over-precise
    // prices use the same decimal rounding in the read view, never a binary floating point value.
    if (!value.isString && !value.content.contains('e', true)) {
        val raw = value.content
        val trimmed = if ('.' in raw) raw.trimEnd('0').trimEnd('.') else raw
        if (name != "price" || trimmed == plain || trimmed == "-0" && plain == "0") return value
    }
    return wireJson.parseToJsonElement(plain).jsonPrimitive
}

/** Decimal comparisons and seed rounding must not lose digits in a binary floating point conversion. */
internal fun decimalPlain(number: String): String {
    val match = Regex("""(-?)([0-9]+)(?:\.([0-9]+))?(?:[eE]([+-]?[0-9]+))?""").matchEntire(number)
    requireNotNull(match)
    val (_, whole, fraction, exponent) = match.destructured
    val shift = if (exponent.isEmpty()) 0 else exponent.toInt()
    require(shift in -100..100)
    val digits = whole + fraction
    val point = whole.length + shift
    val a = (when { point <= 0 -> "0"; point >= digits.length -> digits.padEnd(point, '0'); else -> digits.take(point) })
        .trimStart('0').ifEmpty { "0" }
    val b = (if (point < 0) "0".repeat(-point) + digits else digits.drop(point.coerceIn(0, digits.length))).trimEnd('0')
    require(b.length <= 28 && (a.trimStart('0') + b).trimStart('0').let {
        it.length < 29 || it.length == 29 && it <= "79228162514264337593543950335"
    }) { "The number cannot be represented precisely as a decimal." }
    return (if (number.startsWith('-') && (a != "0" || b.isNotEmpty())) "-" else "") + a + if (b.isEmpty()) "" else "." + b
}
