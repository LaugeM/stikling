package app.stikling.supplies

import androidx.compose.runtime.saveable.Saver
import app.stikling.core.stock.PurchaseNumbers
import app.stikling.core.stock.BoughtStart
import app.stikling.core.stock.PurchaseDetails
import app.stikling.core.stock.ShelfLevel
import app.stikling.core.stock.ShelfRow
import app.stikling.core.stock.ShoppingLine
import app.stikling.core.stock.StockKind
import app.stikling.core.stock.StockUnit
import app.stikling.core.stock.SupplyForm
import app.stikling.core.stock.SupplyScreenRules
import app.stikling.core.stock.stockNumber
import app.stikling.core.storage.RawRecord
import kotlin.uuid.Uuid
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A sheet that is open on the stock or the shopping list, with what is typed in it, so it survives a turn of the phone
 * and a stop by Android. [key] is new each time one is opened. It is also the id of the record the sheet adds, so a save
 * that went through right before a stop isn't done twice.
 */
@Serializable
internal sealed interface StockSheet {
    val key: String
    val changed: Boolean
}

internal val stockSheetSaver = Saver<StockSheet?, String>(
    { it?.let { sheet -> Json.encodeToString<StockSheet>(sheet) } }, { Json.decodeFromString<StockSheet>(it) },
)

private fun newKey() = Uuid.random().toString()

@Serializable
internal data class SupplyFields(
    val name: String = "", val kind: StockKind? = null, val unit: StockUnit? = null, val productId: String? = null,
    val notes: String = "", val openedOn: LocalDate? = null, val keeps: String = "",
) {
    constructor(form: SupplyForm) : this(form.name.orEmpty(), form.kind, form.unit, form.productId, form.notes.orEmpty(),
        form.openedOn, form.keepsMonths?.toString().orEmpty())

    /** Something that isn't a whole number is refused in the same way as one out of range. */
    val form get() = SupplyForm(name.ifEmpty { null }, kind, unit, productId, notes.ifEmpty { null }, openedOn,
        if (keeps.isBlank()) null else keeps.trim().toIntOrNull() ?: 0)

    private fun with(form: SupplyForm) =
        copy(name = form.name.orEmpty(), kind = form.kind, unit = form.unit, productId = form.productId)

    fun pick(kind: StockKind) = with(SupplyScreenRules.pickKind(form, kind))
    fun pick(product: RawRecord) = with(SupplyScreenRules.pickProduct(form, product, editing = false))
    fun toggle(unit: StockUnit) = with(SupplyScreenRules.toggleUnit(form, unit))
}

/** Adding a supply, or editing the one with [id]. */
@Serializable
internal data class SupplySheet(
    override val key: String, val id: String?, val opened: SupplyFields, val fields: SupplyFields = opened,
    val level: ShelfLevel = ShelfLevel.Have,
    /** The supply as it was when the sheet opened, which is what comes back when it was deleted meanwhile. */
    val row: JsonObject? = null,
    /** It had been bought or counted, which doesn't come back with it. */
    val hadMarks: Boolean = false,
) : StockSheet {
    val isNew get() = id == null
    override val changed get() = fields != opened || level != ShelfLevel.Have

    companion object {
        fun new() = SupplySheet(newKey(), null, SupplyFields(SupplyScreenRules.newForm))
        fun edit(row: ShelfRow) = SupplySheet(newKey(), row.raw.key.id, SupplyFields(row.form), row = row.raw.data,
            hadMarks = row.hasMarks)
    }
}

@Serializable
internal data class BoughtFields(
    /** Null is today, also when midnight passes while the sheet is open. */
    val day: LocalDate? = null, val amount: String = "", val price: String = "", val seller: String = "",
    val raisePot: Boolean = true,
)

/**
 * A purchase: a new one of the supply with [supplyId], or the details of one that was ticked off, which is an entry of a
 * supply or a loose line on the shopping list.
 */
@Serializable
internal data class BoughtSheet(
    override val key: String, val name: String, val unit: StockUnit?,
    val supplyId: String? = null, val entryId: String? = null, val itemId: String? = null,
    val opened: BoughtFields = BoughtFields(), val sellerId: String? = null, val fields: BoughtFields = opened,
    /** A pot with no amount yet, so the number of pots owned can go up by the one typed here. */
    val offersPots: Boolean = false,
    /** The language the numbers are read in, as the sheet opened. */
    val danish: Boolean = false,
    /** The purchase as it was when the sheet opened, which is what comes back when it was deleted meanwhile. */
    val row: JsonObject? = null,
    /** The supply it is a purchase of, which comes back with it when that was deleted too. */
    val supplyRow: JsonObject? = null,
) : StockSheet {
    override val changed get() = fields != opened

    val amountWrong get() = wrong(fields.amount, opened.amount)
    val groupedPrice get() = PurchaseNumbers.groupedChange(fields.price, opened.price)
    val priceWrong get() = groupedPrice || wrong(fields.price, opened.price)
    val showsPots get() = SupplyScreenRules.raisePot(offersPots, true, exact(fields.amount, opened.amount).takeUnless { amountWrong })
    fun ready(today: LocalDate) = !amountWrong && !priceWrong && (fields.day == null || fields.day <= today)

    fun start(today: LocalDate) = BoughtStart(unit, opened.day ?: today, unboxed(opened.amount), unboxed(opened.price),
        sellerId, offersPots)

    fun details(today: LocalDate, sellerId: String?): PurchaseDetails {
        require(!amountWrong && !priceWrong) // An invalid edit is not a request to erase a stored amount or price.
        val amount = exact(fields.amount, opened.amount)
        return PurchaseDetails(fields.day ?: today, amount, exact(fields.price, opened.price), sellerId,
            SupplyScreenRules.raisePot(offersPots, fields.raisePot, amount))
    }

    companion object {
        fun new(row: ShelfRow, danish: Boolean = false) =
            BoughtSheet(newKey(), row.name, row.form.unit, supplyId = row.raw.key.id, danish = danish)

        fun edit(line: ShoppingLine, start: BoughtStart, seller: String?, danish: Boolean = false) = BoughtSheet(newKey(), line.name, start.unit,
            entryId = line.entry?.key?.id, itemId = line.item?.key?.id,
            opened = BoughtFields(start.day, boxed(start.amount, danish), boxed(start.price, danish), seller.orEmpty()),
            sellerId = start.sellerId, offersPots = start.showRaisePot, danish = danish,
            row = (line.entry ?: line.item)?.data, supplyRow = line.entry?.let { line.supply?.raw?.data })
    }
}

@Serializable
internal data class CountSheet(
    override val key: String, val supplyId: String, val name: String, val unit: StockUnit?, val opened: String,
    val amount: String = opened,
    /** The language the number is read in, as the sheet opened. */
    val danish: Boolean = false,
) : StockSheet {
    override val changed get() = amount != opened
    val isWrong get() = wrong(amount, opened)
    val counted get() = if (isWrong) null else exact(amount, opened)

    companion object {
        fun of(row: ShelfRow, danish: Boolean = false) =
            CountSheet(newKey(), row.raw.key.id, row.name, row.form.unit, boxed(row.amount, danish), danish = danish)
    }
}

/** The question before a supply is deleted. */
@Serializable
internal data class DeleteSheet(override val key: String, val supplyId: String, val name: String) : StockSheet {
    override val changed get() = false

    companion object {
        fun of(row: ShelfRow) = DeleteSheet(newKey(), row.raw.key.id, row.name)
    }
}

/** A stored number as its box opens with it, with the sign the language has for decimals. */
internal fun boxed(stored: String?, danish: Boolean) = stored.orEmpty().let { if (danish) it.replace('.', ',') else it }

/** The stored number behind what a box opened with. */
private fun unboxed(opened: String) = opened.replace(',', '.').ifEmpty { null }

/** The web uses plain decimals for quantities. Thus "1.500" and "1,500" are both 1.5, never 1500 pots. */
private fun typedAmount(typed: String) =
    (PurchaseNumbers.read(typed) as? JsonPrimitive)?.takeUnless { it == JsonNull || it.content.startsWith('-') }

private fun wrong(typed: String, opened: String) =
    typed != opened && typed.isNotBlank() && typedAmount(typed) == null

/** Do not reinterpret a stored value when the user has only edited another field. */
private fun exact(typed: String, opened: String): JsonPrimitive? =
    if (typed == opened) stockNumber(unboxed(opened)) else typedAmount(typed)
