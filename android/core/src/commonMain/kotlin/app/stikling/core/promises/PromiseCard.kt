@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package app.stikling.core.promises

import app.stikling.core.model.*
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.today.PromiseRules
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

data class PromiseCardRow(
    val promise: Promise, val price: String?, val note: String?, val opened: JsonObject,
    val canHandOver: Boolean, val canDrop: Boolean, val canEdit: Boolean, val canDelete: Boolean,
) {
    val countUnit get() = if (promise.count == null) null else when (promise.of) {
        PromiseOf.Propagation -> "cuttings"
        PromiseOf.SeedLot -> "seeds"
        PromiseOf.Pollen -> "portions"
        else -> null
    }
    val offersPaid get() = price != null
    val handOverCount get() = maxOf(1, promise.count ?: 1)
    fun draft() = PromiseCardDraft(promise.to, promise.count, price, promise.state, note)
}

data class PromiseCardDraft(
    val to: String? = null, val count: Int? = null, val price: String? = null,
    /** Null for a state that a newer version of the app wrote, which stays as it is stored until another one is picked. */
    val state: PromiseState? = PromiseState.Reserved, val note: String? = null,
)

data class PromiseCard(
    val of: PromiseOf, val subjectId: String, val asksCount: Boolean, val visible: Boolean,
    val mayAdd: Boolean, val rows: List<PromiseCardRow>,
) {
    val choices get() = if (of == PromiseOf.SeedLot || of == PromiseOf.Pollen)
        listOf(PromiseState.Asked, PromiseState.Reserved, PromiseState.OwedBack)
        else listOf(PromiseState.Asked, PromiseState.Reserved)

    /**
     * Use a fresh writer for the same collection. The opening copy supplies the conflict stamp. [again] is the
     * id of a new promise that an earlier save of the same form stored already.
     */
    fun save(writes: PromiseWrites, draft: PromiseCardDraft, today: LocalDate, row: PromiseCardRow? = null,
        again: String? = null): List<app.stikling.core.today.RecordWrite> {
        require(mayAdd && (row == null || row in rows && row.canEdit && row.promise.of == of && row.promise.subjectId == subjectId))
        require(row != null || draft.state != null)
        val fields = buildJsonObject {
            row?.opened?.forEach { (k, v) -> put(k, v) }
            put("of", of.name); put("subjectId", subjectId); put("to", draft.to)
            put("count", if (asksCount) draft.count else null)
            put("price", draft.price?.let { storedDecimal(JsonPrimitive(it)) }?.let(::JsonUnquotedLiteral) ?: JsonNull)
            draft.state?.let { put("state", it.name) }; put("note", draft.note)
            put("madeOn", (row?.promise?.madeOn ?: today).toString())
        }
        return when {
            row != null -> writes.edit(fields)
            again != null -> writes.createAgain(again, fields)
            else -> writes.create(fields)
        }
    }

    fun handOver(writes: PromiseWrites, row: PromiseCardRow, paid: Boolean) =
        writes.handOver(row.also { require(it.canHandOver && rows.contains(it)) }.opened, paid && row.offersPaid)
    fun drop(writes: PromiseWrites, row: PromiseCardRow) =
        writes.setState(row.also { require(it.canDrop && rows.contains(it)) }.opened, PromiseState.Dropped)
    fun remove(writes: PromiseWrites, row: PromiseCardRow, confirmedId: String?) =
        writes.delete(row.also { require(it.canDelete && rows.contains(it) && guid(confirmedId) == it.promise.id) }.promise.id)
}

object PromiseCardLoader {
    suspend fun load(store: RecordStore, space: RecordSpace, zone: TimeZone, role: CollectionRole, of: PromiseOf,
        subjectId: String, asksCount: Boolean = true, showWhenEmpty: Boolean = true) =
        read(store.list(space, "promises").map { it.data }, zone, role, of, subjectId, asksCount, showWhenEmpty)

    fun read(records: List<JsonObject>, zone: TimeZone, role: CollectionRole, of: PromiseOf, subjectId: String,
        asksCount: Boolean = true, showWhenEmpty: Boolean = true): PromiseCard {
        val subject = requireNotNull(guid(subjectId))
        val reader = RecordReader(zone)
        val pairs = records.mapNotNull { raw ->
            val copy = promiseFieldNames(raw)
            reader.decode<Promise>(copy)?.let { it to copy }
        }
        val original = pairs.associate { it.first.id to it.second }
        require(original.size == pairs.size)
        val edit = role == CollectionRole.Editor
        val rows = PromiseRules.forSubject(pairs.map { it.first }, of, subject).map { p ->
            val copy = original.getValue(p.id)
            val note = copy.webField("note")?.takeUnless { it == JsonNull }?.let { require(it is JsonPrimitive && it.isString); it.content }
            PromiseCardRow(p, storedDecimal(copy.webField("price")), note, copy, edit && p.isOpen,
                edit && p.isOpen, edit && p.state !in setOf(PromiseState.HandedOver,PromiseState.Sold,PromiseState.Dropped), edit)
        }
        return PromiseCard(of, subject, asksCount, rows.isNotEmpty() || showWhenEmpty, edit, rows)
    }
}
