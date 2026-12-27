package app.stikling.ownkinds

import app.stikling.core.storage.webField
import app.stikling.ActiveRecords
import app.stikling.core.care.CareKind
import app.stikling.core.care.OwnCareKindWrites
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.edits.EditShape
import app.stikling.core.fields.FieldNames
import app.stikling.core.measurements.OwnMeasureKinds
import app.stikling.core.measurements.isBuiltInMeasureName
import app.stikling.core.measurements.sameMeasureName
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/** A kind the screen was going to change is not stored any more. */
internal class KindGoneException : Exception()

/** A kind with the same name is already there. [existingName] is its name as stored. */
internal class KindAlreadyExistsException(val existingName: String) : Exception()

/** A rename to a name another live kind has. [existingName] is its name as stored. */
internal class KindNameTakenException(val existingName: String) : Exception()

/** A measurement kind may not take a name that is always there. [name] is the name as typed, trimmed. */
internal class KindBuiltInException(val name: String) : Exception()

/** The kind was made in a newer version of the app, which this one must not change. */
internal class KindNewerVersionException : Exception()

/** One of your own kinds of care, as the list shows it. */
data class OwnCareKindRow(
    val id: String,
    val name: String,
    val countsAs: CareKind?,
    val countsAsCode: Int?,
    val onHistory: Boolean,
    val entryCount: Int,
    /** The kind as it is stored, which a form keeps while it is open. */
    val record: RawRecord? = null,
)

/** One of your own kinds of measurement, as the list shows it. */
data class OwnMeasureKindRow(
    val id: String,
    val name: String,
    val isLength: Boolean,
    val useCount: Int,
    /** The kind as it is stored, which a form keeps while it is open. */
    val record: RawRecord? = null,
)

/** Both lists of own kinds, in the order the services give them. */
data class OwnKindsData(
    val careKinds: List<OwnCareKindRow>,
    val measureKinds: List<OwnMeasureKindRow>,
)

/** What a save of a kind of care changed on the entries already logged. */
data class SaveCareResult(
    val changedEntries: Int,
    val entryCount: Int,
    val countsAsChanged: Boolean,
    val alsoChange: Boolean,
)

private fun JsonObject.textOrNull(name: String): String? {
    val value = webField(name) ?: return null
    if (value == JsonNull) return null
    return (value as? JsonPrimitive)?.takeIf { it.isString }?.content
}

private fun JsonObject.boolOrNull(name: String): Boolean? {
    val value = webField(name) ?: return null
    if (value == JsonNull) return null
    return (value as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
}

private fun JsonObject.idOrNull(name: String): String? {
    val text = textOrNull(name) ?: return null
    return try {
        Uuid.parse(text).toString()
    } catch (_: IllegalArgumentException) {
        null
    }
}

private fun RawRecord.isLive(): Boolean {
    val deleted = data.webField("deletedAt")
    return deleted == null || deleted == JsonNull
}

/** The raw ordinal of a CareKind field, as the web's enum converter reads it. */
private fun JsonObject.careKindCode(name: String): Int? {
    val value = webField(name) ?: return null
    if (value == JsonNull) return null
    val primitive = value as? JsonPrimitive ?: return null
    val text = primitive.content.trim()
    text.toIntOrNull()?.let { return it }
    if (!primitive.isString) return null
    return CareKind.entries.find { it.name.equals(text, ignoreCase = true) }?.ordinal
}

// Any number that isn't nothing, watering or feed
private const val UNKNOWN_CARE_KIND = 99

/**
 * The kind with a countsAs word this version doesn't know read as an unknown number. Only for
 * planning and showing: edits are saved on the record as stored, so the word is kept.
 */
private fun RawRecord.withReadableCountsAs(): RawRecord {
    val value = data.webField("countsAs") as? JsonPrimitive ?: return this
    if (!value.isString || data.careKindCode("countsAs") != null) return this
    val readable = JsonObject(data - "countsAs" + ("countsAs" to JsonPrimitive(UNKNOWN_CARE_KIND)))
    return RawRecord.read(key.space, key.kind, readable.toString())
}

/**
 * The reads and writes of the own kinds for one collection. Every write reads the records again,
 * builds the web's records with the rules in `:core` and saves them all in one go, under the pull
 * lock, only while the same sign-in and collection are still open. It holds no Android and no
 * texts, so it is tested with the in-memory store.
 */
internal class OwnKindsSession(
    private val store: RecordStore,
    private val active: ActiveRecords,
    private val clock: Clock,
    private val zone: TimeZone,
    private val danish: Boolean,
    private val isCurrent: () -> Boolean,
    private val saved: () -> Unit,
    private val newId: () -> String = { Uuid.random().toString() },
) {
    private val space = active.space
    private val role = if (active.canEdit) CollectionRole.Editor else active.role ?: CollectionRole.Viewer
    private val names = FieldNames(danish)

    private fun context() = WriteContext(space, clock.now(), zone, createdBy = active.personId, newId = newId)

    suspend fun load(): OwnKindsData {
        val ctx = context()
        val careKindRows = careKindRows()
        val measureKindRows = store.list(space, RecordKinds.ownMeasureKinds.name)
        val stored = store.list(space, RecordKinds.ownCareKinds.name).associateBy { it.key }
        val careLogs = store.list(space, RecordKinds.careLogs.name)
        val measurements = store.list(space, RecordKinds.measurements.name)

        val careKinds = careKindRows
            .filter { it.isLive() }
            .map { row ->
                val code = row.data.careKindCode("countsAs")
                OwnCareKindRow(
                    id = row.key.id,
                    name = row.data.textOrNull("name") ?: "",
                    countsAs = when (code) {
                        CareKind.Watered.ordinal -> CareKind.Watered
                        CareKind.Fertilised.ordinal -> CareKind.Fertilised
                        else -> null
                    },
                    countsAsCode = code,
                    onHistory = row.data.boolOrNull("onHistory") ?: false,
                    entryCount = careLogs.count { it.isLive() && it.data.idOrNull("ownKindId") == row.key.id },
                    record = stored[row.key],
                )
            }
            .sortedWith { a, b -> names.compare(a.name, b.name) }

        val measureKinds = measureKindRows
            .filter { it.isLive() }
            .map { row ->
                OwnMeasureKindRow(
                    id = row.key.id,
                    name = row.data.textOrNull("name") ?: "",
                    isLength = row.data.boolOrNull("isLength") ?: false,
                    useCount = measurements.count { it.isLive() && it.data.idOrNull("ownKindId") == row.key.id },
                    record = row,
                )
            }
            .sortedWith { a, b -> names.compare(a.name, b.name) }

        return OwnKindsData(careKinds, measureKinds)
    }

    private suspend fun careKindRows(): List<RawRecord> =
        store.list(space, RecordKinds.ownCareKinds.name).map { it.withReadableCountsAs() }

    suspend fun addCare(name: String, countsAs: CareKind?, onHistory: Boolean): String = write {
        val careKinds = careKindRows()
        val planner = OwnCareKindWrites(context(), role, danish)
        val result = planner.add(careKinds, name, countsAs, onHistory)
        if (result.writes.isEmpty()) {
            val existing = careKinds.find { it.key.id == result.id }
            throw KindAlreadyExistsException(existing?.data?.textOrNull("name") ?: name.trim())
        }
        result.writes to result.id
    }

    /**
     * Saves a kind of care in one go: the name, whether it is on the history, and what it counts
     * as, each planned on the rows as the step before left them. Only what the person changed
     * since the sheet was opened is written, on top of what is stored now. A kind whose countsAs
     * this version doesn't know was made in a newer one and is left alone, as the web's
     * OwnCareKind.Validate refuses it too.
     *
     * Throws AskFirst when another device changed the same thing, or deleted the kind, and [answers]
     * don't settle it. [opened] is the kind as the sheet read it, which is what can come back.
     */
    suspend fun saveCare(
        id: String,
        name: String,
        originalName: String,
        countsAsCode: Int?,
        originalCountsAsCode: Int?,
        onHistory: Boolean,
        originalOnHistory: Boolean,
        alsoChange: Boolean,
        opened: RawRecord? = null,
        answers: EditAnswers = EditAnswers(),
    ): SaveCareResult = write {
        val careKinds = careKindRows().toMutableList()
        val careLogs = store.list(space, RecordKinds.careLogs.name)
        val ctx = context()

        val base = opened?.let { EditBase.of(store.find(it.key), it, answers, ctx) }
        val row = base?.row?.withReadableCountsAs() ?: careKinds.find { it.key.id.equals(id, ignoreCase = true) }
        if (row == null || !row.isLive()) throw KindGoneException()
        if (base?.comesBack == true) {
            careKinds.removeAll { it.key == row.key }
            careKinds.add(row)
        }
        val storedCode = row.data.careKindCode("countsAs")
        if (storedCode != null && storedCode != CareKind.Watered.ordinal && storedCode != CareKind.Fertilised.ordinal)
            throw KindNewerVersionException()

        val planner = OwnCareKindWrites(ctx, role, danish)
        val allWrites = mutableListOf<RecordWrite>()
        var changedEntries = 0
        val entryCount = careLogs.count { it.isLive() && it.data.idOrNull("ownKindId") == row.key.id }

        fun parts(name: String, countsAs: Int?, onHistory: Boolean) = JsonObject(mapOf(
            "name" to JsonPrimitive(name), "countsAs" to JsonPrimitive(countsAs), "onHistory" to JsonPrimitive(onHistory),
        ))
        val storedName = row.data.textOrNull("name") ?: ""
        val storedOnHistory = row.data.boolOrNull("onHistory") ?: false
        val merged = EditShape().merge(
            parts(originalName, originalCountsAsCode, originalOnHistory), parts(name, countsAsCode, onHistory),
            parts(storedName, storedCode, storedOnHistory), answers,
        )
        val newName = merged.textOrNull("name") ?: ""
        val newCode = (merged["countsAs"] as? JsonPrimitive)?.intOrNull
        val newOnHistory = merged.boolOrNull("onHistory") ?: false

        if (newName != storedName) {
            val taken = careKinds.firstOrNull {
                it.key.id != row.key.id && it.isLive() && names.equal(it.data.textOrNull("name") ?: "", newName)
            }
            if (taken != null) throw KindNameTakenException(taken.data.textOrNull("name") ?: newName)
            val writes = planner.rename(careKinds, id, newName)
            allWrites.addAll(writes)
            applyToRows(careKinds, writes)
        }
        if (newOnHistory != storedOnHistory) {
            val writes = planner.setOnHistory(careKinds, id, newOnHistory)
            allWrites.addAll(writes)
            applyToRows(careKinds, writes)
        }
        // Also when it is the other device's that was kept, since the entries are changed to what the kind counts as now
        if (newCode != originalCountsAsCode) {
            val countsAs = when (newCode) {
                CareKind.Watered.ordinal -> CareKind.Watered
                CareKind.Fertilised.ordinal -> CareKind.Fertilised
                else -> null
            }
            val result = planner.setCountsAs(careKinds, id, countsAs, alsoChange, careLogs)
            allWrites.addAll(result.writes)
            changedEntries = result.count
        }

        (base?.writes(allWrites, ctx) ?: allWrites) to SaveCareResult(changedEntries, entryCount, newCode != originalCountsAsCode, alsoChange)
    }

    suspend fun removeCare(id: String) = write {
        val careKinds = careKindRows()
        val planner = OwnCareKindWrites(context(), role, danish)
        planner.remove(careKinds, id) to Unit
    }

    suspend fun addMeasure(name: String, isLength: Boolean): String = write {
        val measureKinds = store.list(space, RecordKinds.ownMeasureKinds.name)
        if (isBuiltInMeasureName(name, danish)) throw KindBuiltInException(name.trim())
        val planner = OwnMeasureKinds(context(), role, danish)
        val result = planner.add(measureKinds, name, isLength)
        if (result.writes.isEmpty()) {
            val existing = measureKinds.find { it.key.id == result.id }
            throw KindAlreadyExistsException(existing?.data?.textOrNull("name") ?: name.trim())
        }
        result.writes to (result.id ?: throw IllegalStateException("No id for a new kind."))
    }

    /** Asks like [saveCare]. */
    suspend fun renameMeasure(
        id: String, name: String, originalName: String, opened: RawRecord? = null, answers: EditAnswers = EditAnswers(),
    ) = write {
        val stored = store.list(space, RecordKinds.ownMeasureKinds.name)
        val ctx = context()
        val base = opened?.let { EditBase.of(store.find(it.key), it, answers, ctx) }
        val row = base?.row ?: stored.find { it.key.id.equals(id, ignoreCase = true) }
        if (row == null || !row.isLive()) throw KindGoneException()
        val measureKinds = stored.filter { it.key != row.key } + row
        val storedName = row.data.textOrNull("name") ?: ""
        fun part(name: String) = JsonObject(mapOf("name" to JsonPrimitive(name)))
        val newName = EditShape().merge(part(originalName), part(name), part(storedName), answers).textOrNull("name") ?: ""
        if (newName == storedName) return@write base?.writes(emptyList(), ctx).orEmpty() to Unit
        if (isBuiltInMeasureName(newName, danish)) throw KindBuiltInException(newName.trim())
        val taken = measureKinds.firstOrNull {
            it.key.id != row.key.id && it.isLive() && sameMeasureName(it.data.textOrNull("name"), newName, danish)
        }
        if (taken != null) throw KindNameTakenException(taken.data.textOrNull("name") ?: newName)
        val writes = OwnMeasureKinds(ctx, role, danish).rename(measureKinds, id, newName)
        (base?.writes(writes, ctx) ?: writes) to Unit
    }

    suspend fun removeMeasure(id: String) = write {
        val measureKinds = store.list(space, RecordKinds.ownMeasureKinds.name)
        val planner = OwnMeasureKinds(context(), role, danish)
        planner.remove(measureKinds, id) to Unit
    }

    /** Applies writes to a mutable list of rows, so the next planning step sees them. */
    private fun applyToRows(rows: MutableList<RawRecord>, writes: List<RecordWrite>) {
        for (write in writes) when (write) {
            is RecordWrite.New -> rows.add(write.record)
            is RecordWrite.Edit -> {
                val index = rows.indexOfFirst { it.key == write.key }
                if (index >= 0) rows[index] = rows[index].edit(write.edits)
            }
        }
    }

    /**
     * Builds the writes from what is stored now and saves them in one transaction, so a failure
     * leaves nothing half done and the screen can simply be tried again.
     */
    private suspend fun <T> write(build: suspend () -> Pair<List<RecordWrite>, T>): T {
        val (writes, value) = store.withPullLock {
            check(isCurrent()) { "The collection was closed." }
            val (writes, value) = build()
            val changed = linkedMapOf<RecordKey, RawRecord>()
            for (write in writes) when (write) {
                is RecordWrite.New -> changed[write.record.key] = write.record
                is RecordWrite.Edit -> {
                    val base = changed[write.key] ?: store.find(write.key) ?: throw KindGoneException()
                    changed[write.key] = base.editToSave(write.edits)
                }
            }
            check(isCurrent()) { "The collection was closed." }
            if (changed.isNotEmpty()) store.saveLocal(changed.values.toList())
            writes to value
        }
        if (writes.isNotEmpty()) saved()
        return value
    }
}
