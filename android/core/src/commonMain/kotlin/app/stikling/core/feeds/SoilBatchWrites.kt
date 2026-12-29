package app.stikling.core.feeds

import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetText
import app.stikling.core.stock.StockWrites
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.isDeletedByNameOnly
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

/** SoilBatchService writes. The caller persists the results in order and supplies fresh stored rows. */
class SoilBatchWrites(private val context: WriteContext, private val role: CollectionRole) {
    private val batches = "soilBatches"
    private val mixings = "batchMixings"

    private fun allowed(kind: String) = authorize(context, role, kind)

    private fun check(row: RawRecord, kind: String, expectedId: String = row.key.id) {
        require(row.key.space == context.space && row.key.kind == kind && row.key.id == expectedId)
        row.checkSoilInput(context.zone)
    }

    private fun volume(amount: JsonPrimitive, day: LocalDate): JsonElement {
        val n = number(amount)
        require(positive(n) && day.year in 1..9999)
        return n
    }

    private fun newMixing(batchId: String, n: JsonElement, day: LocalDate) = makeRecord(mixings, {
        put("batchId", batchId)
        put("mixedOn", day.toString())
        put("litres", n)
    }, context.newId(), context)

    /** Start a batch and its first mixing. The saved name is a snapshot, not a live mix lookup. */
    fun mix(mix: RawRecord, litres: JsonPrimitive, day: LocalDate): List<RecordWrite> {
        allowed(batches)
        allowed(mixings)
        check(mix, "soilMixes")
        val n = volume(litres, day)
        val batch = makeRecord(batches, {
            put("soilMixId", id(mix.key.id))
            put("mixName", mix.data.text("name")?.let(DotNetText::trim).j())
            put("mixedOn", day.toString())
            put("usedUpOn", JsonNull)
            put("notes", JsonNull)
        }, context.newId(), context)
        return listOf(batch, newMixing(batch.record.key.id, n, day))
    }

    /** The mixing is independent of the batch. Reopen a used-up batch only if it still exists. */
    fun topUp(batchId: String, litres: JsonPrimitive, day: LocalDate, batch: RawRecord?): List<RecordWrite> {
        allowed(mixings)
        val target = requireNotNull(guid(batchId))
        batch?.let { check(it, batches, target) }
        val n = volume(litres, day)
        val usedUp = batch != null && batch.live(context) && batch.data.text("usedUpOn") != null
        return buildList {
            add(newMixing(target, n, day))
            if (usedUp) setUsedUp(requireNotNull(batch), false)?.let(::add)
        }
    }

    /** Null when it is so already, which keeps the day it was first used up, or when the batch is deleted. */
    fun setUsedUp(batch: RawRecord, usedUp: Boolean): RecordWrite.Edit? {
        allowed(batches)
        check(batch, batches)
        if (!batch.live(context) || (batch.data.text("usedUpOn") != null) == usedUp) return null
        val day = context.now.toLocalDateTime(context.zone).date
        return edit(batch, buildJsonObject { put("usedUpOn", if (usedUp) JsonPrimitive(day.toString()) else JsonNull) }, context)
    }

    /** Stock returns come first, even if the mixing is already missing. */
    fun deleteMixing(mixingId: String, mixing: RawRecord?, entries: List<RawRecord>): List<RecordWrite> {
        allowed(mixings)
        val target = requireNotNull(guid(mixingId))
        mixing?.let { check(it, mixings, target) }
        val stock = StockWrites(context, role)
        val rows = checkedEntries(entries)
        return buildList {
            addAll(stockReturns(target, rows, stock))
            if (mixing != null && mixing.live(context)) add(remove(mixing, context))
        }
    }

    private fun checkedEntries(entries: List<RawRecord>): Map<String?, List<RawRecord>> =
        entries.scoped(context, "supplyEntries").onEach { it.checkSoilInput(context.zone) }
            .groupBy { it.data.idAt("usedForId") }

    private fun stockReturns(id: String, entries: Map<String?, List<RawRecord>>, stock: StockWrites): List<RecordWrite> {
        val related = entries[id].orEmpty()
        val byKey = related.associateBy { it.key }
        return stock.returnTakeoff(id, related).map { write ->
            require(write is RecordWrite.Edit)
            remove(byKey.getValue(write.key), context)
        }
    }

    /** Return stock and delete live mixings in repository order; delete the batch last. */
    fun deleteBatch(batchId: String, batch: RawRecord?, mixingRows: List<RawRecord>, entries: List<RawRecord>): List<RecordWrite> {
        allowed(batches)
        val target = requireNotNull(guid(batchId))
        batch?.let { check(it, batches, target) }
        // GetAllAsync reads the typed list before filtering out tombstones or other batches.
        val selected = mixingRows.scoped(context, mixings).onEach { it.checkSoilInput(context.zone) }
            .filter { it.live(context) && !it.data.isDeletedByNameOnly() && (it.data.idAt("batchId") ?: EMPTY) == target }
        val stock = if (selected.isNotEmpty()) StockWrites(context, role) else null
        // Without matching mixings the C# service never reads the stock repository.
        val rows = if (stock == null) emptyMap() else checkedEntries(entries)
        return buildList {
            for (row in selected) {
                addAll(stockReturns(row.key.id, rows, requireNotNull(stock)))
                add(remove(row, context))
            }
            if (batch != null && batch.live(context) && !batch.data.isDeletedByNameOnly()) add(remove(batch, context))
        }
    }
}
