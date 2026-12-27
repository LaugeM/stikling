package app.stikling.core.stock

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditShape
import app.stikling.core.edits.changedSinceMade
import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetText
import app.stikling.core.photos.PhotoDates
import app.stikling.core.plantform.madeFrom
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

enum class SupplyError { NeedsName, KeepsMonthsRange, OpenedInFuture }
data class BoughtStart(val unit: StockUnit?, val day: LocalDate, val amount: String?, val price: String?, val sellerId: String?, val showRaisePot: Boolean,
    /** False for a line on the shopping list that isn't ticked off, where [day] is only what the form suggests. */
    val isBought: Boolean = true)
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
            line.item?.data?.idAt("potId") != null && value("amount") == null,
            isBought = line.entry != null || line.item?.data?.text("boughtAt") != null)
    }
    fun raisePot(show: Boolean, checked: Boolean, amount: JsonPrimitive?) = show && checked &&
        decimalParts(amount)?.let { it != "0" && !it.startsWith('-') } == true
    fun mark(level: ShelfLevel) = when(level) {
        ShelfLevel.Have -> StockMark.Counted
        ShelfLevel.Low -> StockMark.RunningLow
        ShelfLevel.Out -> StockMark.Out
    }
}

/** How the forms for a supply and a purchase go together with what was stored while they were open, as in the web's `RecordGroups`. */
private val supplyShape = EditShape(groups = listOf(listOf("kind", "productId", "name")))
private val purchaseShape = EditShape()

private fun SupplyForm.parts() = JsonObject(mapOf(
    "kind" to JsonPrimitive(kind?.name), "productId" to JsonPrimitive(productId), "name" to JsonPrimitive(name), "unit" to JsonPrimitive(unit?.name),
    "openedOn" to JsonPrimitive(openedOn?.toString()), "keepsMonths" to JsonPrimitive(keepsMonths), "notes" to JsonPrimitive(notes),
))

/**
 * What the person changed on a form since it was [opened], on top of what is stored [now]. A field left as it was keeps
 * what another device wrote in the meantime. Throws AskFirst when both changed one and [answers] don't settle it.
 */
fun SupplyForm.onto(opened: SupplyForm, now: SupplyForm, answers: EditAnswers, today: LocalDate) =
    ontoParts(opened.parts(), now, answers, today)

/**
 * The same for a new supply that was [stored] by an earlier save of this form, which the form didn't hear about. What it was
 * saved with isn't known any more, so whatever differs is asked about once somebody has changed the supply.
 */
fun SupplyForm.again(stored: RawRecord, now: SupplyForm, answers: EditAnswers, today: LocalDate) =
    if (!stored.data.changedSinceMade()) this else ontoParts(supplyShape.madeFrom(now.parts(), parts(), null), now, answers, today)

private fun SupplyForm.ontoParts(opened: JsonObject, now: SupplyForm, answers: EditAnswers, today: LocalDate): SupplyForm {
    val newer = now.parts()
    if (opened == newer) return this
    fun form(of: JsonObject): SupplyForm {
        // What is as it is stored keeps the exact way it is written there
        fun from(field: String) = if (of[field] == newer[field]) now else this
        return SupplyForm(from("name").name, from("kind").kind, from("unit").unit, from("productId").productId, from("notes").notes,
            from("openedOn").openedOn, from("keepsMonths").keepsMonths)
    }
    return form(supplyShape.merge(opened, parts(), newer, answers) { SupplyScreenRules.errors(form(it), today) })
}

/** The same for a purchase. A day stays away when the purchase was taken back [now], unless the person keeps theirs. */
fun PurchaseDetails.onto(opened: BoughtStart, now: BoughtStart, answers: EditAnswers): PurchaseDetails {
    fun parts(day: LocalDate?, amount: JsonPrimitive?, price: JsonPrimitive?, sellerId: String?) = JsonObject(mapOf(
        "day" to JsonPrimitive(day?.toString()), "amount" to (amount ?: JsonNull), "price" to (price ?: JsonNull), "sellerId" to JsonPrimitive(sellerId),
    ))
    fun of(start: BoughtStart) =
        parts(start.day.takeIf { start.isBought }, stockNumber(start.amount), stockNumber(start.price), start.sellerId)
    val newer = of(now)
    val merged = purchaseShape.merge(of(opened), parts(day, amount, price, sellerId), newer, answers)
    fun isNewer(field: String) = merged[field] == newer[field]
    return copy(
        day = if (isNewer("day")) now.day.takeIf { now.isBought } else day,
        amount = if (isNewer("amount")) stockNumber(now.amount) else amount,
        price = if (isNewer("price")) stockNumber(now.price) else price,
        sellerId = if (isNewer("sellerId")) now.sellerId else sellerId,
    )
}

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
        val day = requireNotNull(details.day)
        require(day <= today)
        return writes.mark(row.raw.key.id, StockMark.Bought, details.amount, details.price, details.sellerId,
            PhotoDates.momentOn(day,context.now,context.zone))
    }
    fun delete(row: ShelfRow, entries: List<RawRecord>) = writes.deleteSupply(row.raw.key.id,row.raw,entries)
    fun addLine(text: String?) = writes.addLine(text)
    fun tick(line: ShoppingLine): RecordWrite = line.supply?.let { writes.mark(it.raw.key.id, StockMark.Bought) } ?: writes.tick(requireNotNull(line.item))
    fun undo(line: ShoppingLine): List<RecordWrite> = line.entry?.let(writes::undoEntry) ?: listOf(writes.untick(requireNotNull(line.item)))
    fun remove(line: ShoppingLine) = writes.deleteLine(requireNotNull(line.item))
    fun details(line: ShoppingLine, details: PurchaseDetails, pot: RawRecord?): List<RecordWrite> {
        require(details.day == null || details.day <= today)
        return if (line.entry != null) writes.updateEntryBought(line.entry,details)
            else writes.updateItemBought(requireNotNull(line.item),details,pot)
    }
}
