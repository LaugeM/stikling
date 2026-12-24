package app.stikling.core.stock

import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetText
import app.stikling.core.photos.PhotoDates
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

enum class SupplyError { NeedsName, KeepsMonthsRange, OpenedInFuture }
data class BoughtStart(val unit: StockUnit?, val day: LocalDate, val amount: String?, val price: String?, val sellerId: String?, val showRaisePot: Boolean)
enum class ShelfSubline { Counted, Purchase, None }

object SupplyScreenRules {
    val kinds = StockKind.entries
    val units = StockUnit.entries
    val levels = ShelfLevel.entries
    val newForm = SupplyForm(null, StockKind.Mixing, StockUnit.Litres)
    fun defaultUnit(kind: StockKind) = when(kind) {
        StockKind.Mixing -> StockUnit.Litres
        StockKind.Water -> StockUnit.Millilitres
        else -> StockUnit.Pieces
    }
    fun pickKind(form: SupplyForm, kind: StockKind): SupplyForm {
        if ((form.kind ?: StockKind.Other) == kind) return form
        val clear = kind != StockKind.Water && form.productId != null
        return form.copy(kind = kind, unit = defaultUnit(kind), name = if (clear) null else form.name, productId = if (clear) null else form.productId)
    }
    fun offersProducts(form: SupplyForm, editing: Boolean) = !editing && form.productId == null && form.kind == StockKind.Water
    fun productName(product: RawRecord) = product.data.text("name").orEmpty()
    fun pickProduct(form: SupplyForm, product: RawRecord, editing: Boolean): SupplyForm {
        require(offersProducts(form, editing) && product.liveOnShelf())
        return form.copy(productId = product.key.id, name = product.data.text("name"))
    }
    fun toggleUnit(form: SupplyForm, unit: StockUnit) = form.copy(unit = unit.takeIf { it != form.unit })
    fun errors(form: SupplyForm, today: LocalDate): List<SupplyError> = buildList {
        if (form.productId == null && DotNetText.trim(form.name.orEmpty()).isEmpty()) add(SupplyError.NeedsName)
        if (form.keepsMonths != null && form.keepsMonths !in 1..120) add(SupplyError.KeepsMonthsRange)
        if (form.openedOn != null && form.openedOn > today) add(SupplyError.OpenedInFuture)
    }
    fun subline(row: ShelfRow) = when {
        row.amount != null && row.countedOn != null && row.level != ShelfLevel.Out -> ShelfSubline.Counted
        row.lastBought != null -> ShelfSubline.Purchase
        else -> ShelfSubline.None
    }
    fun canAdd(mayEdit: Boolean, busy: Boolean, text: String?) = mayEdit && !busy && DotNetText.trim(text.orEmpty()).isNotEmpty()
    fun canCount(amount: JsonPrimitive?) = decimalParts(amount)?.startsWith('-') == false
    fun boughtStart(line: ShoppingLine, context: WriteContext) =
        purchase(line, context.now.toLocalDateTime(context.zone).date, context.zone)
    /** What is written down about the last time a supply was bought. */
    fun lastPurchase(row: ShelfRow, today: LocalDate, zone: TimeZone) =
        row.lastBought?.let { purchase(ShoppingLine(row.name, row, null, it), today, zone) }
    fun purchase(line: ShoppingLine, today: LocalDate, zone: TimeZone): BoughtStart {
        val row = line.entry ?: line.item
        fun value(key: String) = row?.data?.webField(key)?.takeUnless { it == JsonNull }
        return BoughtStart(line.supply?.form?.unit,
            if (line.entry != null) line.entry.time("at",zone).toLocalDateTime(zone).date
            else if (line.item?.data?.text("boughtAt") != null) line.item.time("boughtAt",zone).toLocalDateTime(zone).date else today,
            storedDecimal(value("amount")),storedDecimal(value("price")),row?.data?.idAt("sellerId"),
            line.item?.data?.idAt("potId") != null && value("amount") == null)
    }
    fun raisePot(show: Boolean, checked: Boolean, amount: JsonPrimitive?) = show && checked &&
        decimalParts(amount)?.let { it != "0" && !it.startsWith('-') } == true
    fun mark(level: ShelfLevel) = when(level) {
        ShelfLevel.Have -> StockMark.Counted
        ShelfLevel.Low -> StockMark.RunningLow
        ShelfLevel.Out -> StockMark.Out
    }
}

/**
 * What the person changed on a form, on top of what is stored [now]. A field left as it was [opened] keeps what another
 * device wrote in the meantime.
 */
fun SupplyForm.onto(opened: SupplyForm, now: SupplyForm) = SupplyForm(
    name = if (name == opened.name) now.name else name,
    kind = if (kind == opened.kind) now.kind else kind,
    unit = if (unit == opened.unit) now.unit else unit,
    productId = if (productId == opened.productId) now.productId else productId,
    notes = if (notes == opened.notes) now.notes else notes,
    openedOn = if (openedOn == opened.openedOn) now.openedOn else openedOn,
    keepsMonths = if (keepsMonths == opened.keepsMonths) now.keepsMonths else keepsMonths,
)

/** The same for a purchase. */
fun PurchaseDetails.onto(opened: BoughtStart, now: BoughtStart) = copy(
    day = if (day == opened.day) now.day else day,
    amount = if (decimalParts(amount) == opened.amount) stockNumber(now.amount) else amount,
    price = if (decimalParts(price) == opened.price) stockNumber(now.price) else price,
    sellerId = if (sellerId == opened.sellerId) now.sellerId else sellerId,
)

/** A plain decimal, like "2.5", as the number it is stored as. */
fun stockNumber(plain: String?): JsonPrimitive? = plain?.let { Json.parseToJsonElement(it).jsonPrimitive }

/** Delegate all persistence to StockWrites. Apply results under the collection lock and reload from the store. */
class SupplyScreenActions(private val writes: StockWrites, private val context: WriteContext) {
    private val today get() = context.now.toLocalDateTime(context.zone).date
    fun save(form: SupplyForm, stored: RawRecord?, product: RawRecord?, editing: Boolean, level: ShelfLevel): List<RecordWrite> {
        require(SupplyScreenRules.errors(form,today).isEmpty())
        val saved = writes.saveSupply(form.copy(name = form.name?.let(DotNetText::trim)), stored, product)
        val key = when (saved) { is RecordWrite.New -> saved.record.key; is RecordWrite.Edit -> saved.key }
        return if (!editing && level != ShelfLevel.Have) listOf(saved,writes.mark(key.id, SupplyScreenRules.mark(level))) else listOf(saved)
    }
    fun setLevel(row: ShelfRow, level: ShelfLevel) = writes.mark(row.raw.key.id, SupplyScreenRules.mark(level))
    fun count(row: ShelfRow, amount: JsonPrimitive): RecordWrite {
        require(SupplyScreenRules.canCount(amount))
        return writes.mark(row.raw.key.id, StockMark.Counted, amount)
    }
    fun bought(row: ShelfRow, details: PurchaseDetails): RecordWrite {
        require(details.day <= today)
        return writes.mark(row.raw.key.id, StockMark.Bought, details.amount, details.price, details.sellerId,
            PhotoDates.momentOn(details.day,context.now,context.zone))
    }
    fun delete(row: ShelfRow, entries: List<RawRecord>) = writes.deleteSupply(row.raw.key.id,row.raw,entries)
    fun addLine(text: String?) = writes.addLine(text)
    fun tick(line: ShoppingLine): RecordWrite = line.supply?.let { writes.mark(it.raw.key.id, StockMark.Bought) } ?: writes.tick(requireNotNull(line.item))
    fun undo(line: ShoppingLine): List<RecordWrite> = line.entry?.let(writes::undoEntry) ?: listOf(writes.untick(requireNotNull(line.item)))
    fun remove(line: ShoppingLine) = writes.deleteLine(requireNotNull(line.item))
    fun details(line: ShoppingLine, details: PurchaseDetails, pot: RawRecord?): List<RecordWrite> {
        require(details.day <= today)
        return if (line.entry != null) writes.updateEntryBought(line.entry,details)
            else writes.updateItemBought(requireNotNull(line.item),details,pot)
    }
}
