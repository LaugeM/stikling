package app.stikling.core.measurements

import app.stikling.core.care.SubjectType
import app.stikling.core.care.TimelineKind
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.model.TimelineEvent
import app.stikling.core.plantform.formStamp
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.core.today.compareNames
import kotlinx.datetime.*
import kotlinx.serialization.json.*

enum class MeasureKind { Height, Width, Leaves, RootLength }

/** Supply an exact JSON number in cm for a length or in units for a count. */
data class MeasureValue(val kind: MeasureKind?, val ownKindId: String?, val value: JsonPrimitive)

/** A complete, pure write plan for each entry action. Apply the result only after validation succeeds. */
class MeasurementWrites(private val c: WriteContext, private val role: CollectionRole, private val danish: Boolean = false) {
    private val store = "measurements"
    private val own = "ownMeasureKinds"
    private data class Entry(val key: String?, val type: SubjectType, val subject: String, val date: String, val measured: Boolean)
    private data class Draft(val kind: MeasureKind?, val own: String?, val name: String?, val lengthFlag: Boolean?,
        val amount: MeasurementAmount, val row: RawRecord?, val changed: Boolean) {
        val length: Boolean get() = kind?.let { it != MeasureKind.Leaves } ?: (lengthFlag ?: false)
    }
    private data class Plan(val rows: List<Draft>, val deleted: List<RawRecord>)

    private fun subject(data: JsonObject): SubjectType {
        val value = data.webField("subjectType") ?: return SubjectType.Plant
        val s = value as? JsonPrimitive ?: throw IllegalArgumentException("Invalid subject type.")
        return requireNotNull(DotNetEnum.parse(s.content, SubjectType.entries, ignoreCase = true))
    }
    private fun entry(row: RawRecord): Entry {
        listOf(row).scoped(c, "timeline")
        val data = row.data
        val kind = data.webField("kind")?.let { requireNotNull(DotNetEnum.parse((it as? JsonPrimitive)?.content.orEmpty(), TimelineKind.entries, ignoreCase = true)) }
            ?: TimelineKind.Created
        val event = data.webField("event").string?.let { DotNetEnum.parse(it, TimelineEvent.entries) }
        val date = data.text("occurredAt") ?: "0001-01-01T00:00:00+00:00"
        requireNotNull(timestamp(date, c.zone))
        return Entry(row.key.id, subject(data), data.idAt("subjectId") ?: EMPTY, date,
            kind == TimelineKind.Change && event == TimelineEvent.Measured)
    }
    private fun key(row: RawRecord): String? = row.data.webField("kind").string?.let { DotNetEnum.parse(it, MeasureKind.entries)?.name }
        ?: row.data.idAt("ownKindId")

    private fun plan(e: Entry, values: List<MeasureValue>, measurements: List<RawRecord>, kinds: List<RawRecord>): Plan {
        authorize(c, role, store)
        require(e.type == SubjectType.Plant || e.type == SubjectType.Propagation)
        val wanted = linkedMapOf<String?, MeasureValue>()
        for (v in values) wanted[v.kind?.name ?: v.ownKindId?.let { id(it) }] = v
        require(!e.measured || wanted.isNotEmpty())
        val stored = measurements.scoped(c, store).filter { row ->
            row.live(c) && e.key != null && row.data.idAt("entryId") == e.key && key(row) != null
        }
        val ownKinds = kinds.scoped(c, own).associateBy { it.key.id }
        val deleted = mutableListOf<RawRecord>()
        val planned = wanted.map { (key, v) ->
            val same = stored.filter { key(it) == key }.sortedByDescending { it.data.instant("updatedAt", c) }
            val row = same.firstOrNull()
            deleted.addAll(same.drop(1))
            require((v.kind == null) != (v.ownKindId == null))
            var name: String? = null
            var lengthFlag: Boolean? = null
            val ownId = v.ownKindId?.let(::id)
            if (ownId != null) {
                val kind = ownKinds[ownId]?.takeIf { it.live(c) }
                if (kind == null) requireNotNull(row) { "A removed kind cannot be added to an entry." }
                name = if (kind != null) kind.data.text("name") else row?.data?.text("ownKindName")
                require(name != null && DotNetText.trim(name).isNotEmpty())
                lengthFlag = if (kind != null) kind.data.bool("isLength") ?: false else row?.data?.bool("ownKindIsLength")
            }
            if (row == null) require(e.subject != EMPTY) else {
                val data = row.data
                require(subject(data) in setOf(SubjectType.Plant, SubjectType.Propagation))
                require(data.idAt("subjectId") !in listOf(null, EMPTY))
            }
            val length = v.kind?.let { it != MeasureKind.Leaves } ?: (lengthFlag ?: false)
            val given = MeasurementAmount.read(v.value)
            val checked = given.forUnit(length)
            val oldAmount = row?.let {
                MeasurementAmount.readStored(requireNotNull((it.data.webField("value") ?: JsonPrimitive(0)) as? JsonPrimitive))
            }
            // A value that was not changed keeps the decimals it has
            val amount = if (given.display == oldAmount?.display) given else checked
            val changed = if (row == null || oldAmount == null) true else {
                val old = row.data
                val oldAt = old.instant("measuredAt", c)
                oldAmount.display != amount.display || oldAt != timestamp(e.date,c.zone) ||
                    old.text("ownKindName") != name || old.bool("ownKindIsLength") != lengthFlag
            }
            Draft(v.kind, ownId, name, lengthFlag, amount, row, changed)
        }
        deleted += stored.filter { key(it) !in wanted }
        return Plan(planned, deleted)
    }

    /** Validate without allocating ids or changing records, including for a note not yet saved. */
    fun check(entry: RawRecord, values: List<MeasureValue>, measurements: List<RawRecord>, kinds: List<RawRecord>) {
        plan(entry(entry), values, measurements, kinds)
    }
    fun check(subject: SubjectType, subjectId: String, values: List<MeasureValue>, kinds: List<RawRecord>) {
        plan(Entry(null, subject, id(subjectId), formStamp(c.now, c.zone.offsetAt(c.now)), false), values, emptyList(), kinds)
    }

    fun set(entry: RawRecord, values: List<MeasureValue>, measurements: List<RawRecord>, kinds: List<RawRecord>): List<RecordWrite> {
        val e = entry(entry)
        val plan = plan(e, values, measurements, kinds)
        val history = if (e.measured) {
            val (text, lines) = line(plan.rows)
            listOf(edit(entry, buildJsonObject { put("text", text); put("lines", lines) }, c, firstSave = false).keepingSyncNames())
        } else emptyList()
        return history + save(e, plan)
    }

    fun add(subject: SubjectType, subjectId: String, values: List<MeasureValue>, kinds: List<RawRecord>,
            day: LocalDate? = null): MeasurementResult {
        val at = if (day == null || day == c.now.toLocalDateTime(c.zone).date) c.now else day.atTime(12, 0).toInstant(c.zone)
        val e = Entry(null, subject, id(subjectId), formStamp(at, c.zone.offsetAt(at)), true)
        val plan = plan(e, values, emptyList(), kinds)
        val (text, lines) = line(plan.rows)
        val key = id(c.newId())
        val history = makeRecord("timeline", {
            put("createdBy", JsonPrimitive(c.createdBy?.let(::id)))
            put("subjectType", e.type.name); put("subjectId", e.subject); put("occurredAt", e.date)
            put("kind", "Change"); put("text", text); put("lines", lines); put("event", "Measured")
            for (name in listOf("failReason", "count", "price")) put(name, JsonNull)
            put("photoIds", JsonArray(emptyList()))
            for (name in listOf("relatedType","relatedId","pestCaseId","pestTreatmentId","comesBackOn","cameBackDoneOn","mentions"))
                put(name, JsonNull)
            put("edits", JsonArray(emptyList()))
        }, key, c)
        return MeasurementResult(key, listOf(history) + save(e.copy(key = key), plan))
    }

    fun removeForEntry(entryId: String, measurements: List<RawRecord>): List<RecordWrite> {
        authorize(c, role, store)
        val entry = id(entryId)
        return measurements.scoped(c, store).filter { it.live(c) && it.data.idAt("entryId") == entry }.map { remove(it, c).keepingSyncNames() }
    }

    private fun save(e: Entry, plan: Plan): List<RecordWrite> {
        val entryId = requireNotNull(e.key)
        val writes = plan.rows.filter { it.changed }.map { d ->
            val row = d.row
            if (row == null) {
                makeRecord(store, {
                    put("subjectType", e.type.name); put("subjectId", e.subject); put("entryId", entryId)
                    put("measuredAt", e.date); put("kind", JsonPrimitive(d.kind?.name)); put("ownKindId", JsonPrimitive(d.own))
                    put("ownKindName", JsonPrimitive(d.name)); put("ownKindIsLength", JsonPrimitive(d.lengthFlag)); put("value", d.amount.json)
                }, id(c.newId()), c)
            } else {
                val changes = buildJsonObject {
                    // A save for another change also copies the entry's UTC offset, not just its instant.
                    if (row.data.text("measuredAt") != e.date) put("measuredAt", e.date)
                    if (row.data.text("ownKindName") != d.name) put("ownKindName", JsonPrimitive(d.name))
                    if (row.data.bool("ownKindIsLength") != d.lengthFlag) put("ownKindIsLength", JsonPrimitive(d.lengthFlag))
                    val old = row.data.webField("value") ?: JsonPrimitive(0)
                    if (MeasurementAmount.readStored(old as JsonPrimitive).display != d.amount.display) put("value", d.amount.json)
                    if (d.kind != null && row.data.idAt("ownKindId") != null) put("ownKindId", JsonNull)
                }
                edit(row, changes, c).keepingSyncNames()
            }
        }
        return writes + plan.deleted.map { remove(it, c).keepingSyncNames() }
    }

    private fun line(rows: List<Draft>): Pair<String, JsonArray> {
        val sorted = rows.sortedWith { a, b ->
            (a.kind?.ordinal ?: Int.MAX_VALUE).compareTo(b.kind?.ordinal ?: Int.MAX_VALUE)
                .takeIf { it != 0 } ?: compareNames(DotNetText.lower(a.name.orEmpty()), DotNetText.lower(b.name.orEmpty()), danish)
        }
        fun argument(text: String? = null, tag: String? = null, number: JsonElement = JsonNull) = buildJsonObject {
            put("text", JsonPrimitive(text)); put("enum", JsonPrimitive(tag)); put("enums", JsonNull); put("number", number); put("day", JsonNull)
        }
        val args = sorted.flatMap { d -> listOf(
            if (d.kind == null) argument(text = d.name) else argument(tag = "MeasureKind." + d.kind.name),
            argument(number = d.amount.json), argument(tag = if (d.length) "MeasureUnit.Length" else "MeasureUnit.Count"),
        ) }
        val fallback = sorted.joinToString(", ", prefix = "Measured: ") { d ->
            val v = d.amount.display + if (d.length) " cm" else ""
            when (d.kind) {
                MeasureKind.Height -> "$v tall"
                MeasureKind.Width -> "$v wide"
                MeasureKind.RootLength -> "$v of roots"
                MeasureKind.Leaves -> if (v == "1") "1 leaf" else "$v leaves"
                null -> "${d.name} $v"
            }
        }
        return fallback to JsonArray(listOf(buildJsonObject { put("key", "Measured"); put("args", JsonArray(args)) }))
    }
}
