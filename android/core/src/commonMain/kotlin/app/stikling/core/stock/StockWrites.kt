package app.stikling.core.stock

import app.stikling.core.storage.isWebField
import app.stikling.core.sync.updatedToPass
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.model.MIN_INSTANT
import app.stikling.core.photos.PhotoDates
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import app.stikling.core.today.PlantLogMoment
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import io.ktor.util.sha1
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.offsetAt
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*
import kotlin.uuid.Uuid

enum class StockKind { Mixing, Water, Pests, Other }
enum class StockUnit { Litres, Kilograms, Grams, Millilitres, Pieces, Packs }
enum class StockMark { Bought, RunningLow, Out, Counted, Used }

data class SupplyForm(val name: String?, val kind: StockKind?, val unit: StockUnit?, val productId: String? = null,
    val notes: String? = null, val openedOn: LocalDate? = null, val keepsMonths: Int? = null)

/** Decimal inputs stay as JSON numbers so prices are never rounded through a Double on the way to storage. */
/** [day] is null for a line on the shopping list that isn't bought any more. */
data class PurchaseDetails(val day: LocalDate?, val amount: JsonPrimitive?, val price: JsonPrimitive?,
    val sellerId: String?, val raisePot: Boolean = false)
data class SupplyTakeoff(val supplyId: String, val amount: JsonPrimitive?)

/**
 * The local writes made by StockService. Pass the rows the action reads, including tombstones, in repository
 * order. Only the generated family name of an unnamed pot needs translated text from the caller.
 */
class StockWrites(private val context: WriteContext, private val role: CollectionRole) {
    companion object {
        private const val SUPPLIES = "supplies"
        private const val ENTRIES = "supplyEntries"
        private const val ITEMS = "shoppingItems"
        private val namespace = Uuid.parse("6f3c1f0e-8a52-4d6b-9b8e-2d4a7c1e5f93")

        /** Core uses a name-based UUID for the supply for a product on every device. */
        fun productSupplyId(productId: String): String {
            val name = "supply-for-product:" + requireNotNull(guid(productId))
            val hash = sha1(namespace.toByteArray() + name.encodeToByteArray()).copyOf(16)
            hash[6] = (hash[6].toInt() and 15 or 0x50).toByte()
            hash[8] = (hash[8].toInt() and 63 or 0x80).toByte()
            return Uuid.fromByteArray(hash).toString()
        }
    }

    init {
        require(context.space.owner == RecordOwner.Collection)
        for (kind in listOf(SUPPLIES, ENTRIES, ITEMS, "pots")) {
            require(HelperSync.maySend(kind, "{}", context.createdBy.orEmpty(), role)) { "This role cannot change stock." }
        }
    }

    private fun clean(value: String?) = value?.let(DotNetText::trim)?.ifEmpty { null }
    private fun id(value: String) = requireNotNull(guid(value)) { "A stored link needs a GUID." }
    private fun String?.j(): JsonElement = this?.let(::JsonPrimitive) ?: JsonNull
    // JsonSerializerOptions.Web reads property names without case and the last assignment wins.
    private fun JsonObject.stored(key: String): JsonElement? =
        entries.lastOrNull { it.key.isWebField(key) }?.value
    private fun JsonObject.nonnull(key: String) = stored(key)?.takeUnless { it == JsonNull }
    private fun JsonObject.text(key: String): String? = nonnull(key)?.let {
        require(it is JsonPrimitive && it.isString) { "Invalid text in " + key }
        it.content
    }
    private fun JsonObject.time(key: String) = text(key)?.let {
        requireNotNull(timestamp(it, context.zone)) { "Invalid timestamp in " + key }
    }
    private fun check(row: RawRecord, kind: String) {
        require(row.key.space == context.space && row.key.kind == kind) { "This record belongs to a different collection or kind." }
    }
    private fun live(row: RawRecord, kind: String): Boolean {
        check(row, kind)
        return row.data.time("deletedAt") == null
    }
    private fun localNow() = PlantLogMoment(context.now, context.zone.offsetAt(context.now))
    private fun utcNow() = PlantLogMoment(context.now).wire()
    private fun offsetOf(raw: String, instant: kotlin.time.Instant): UtcOffset {
        val suffix = raw.drop(10)
        if (suffix.endsWith('Z')) return UtcOffset.ZERO
        val index = suffix.indexOfAny(charArrayOf('+','-'))
        if (index < 0) return context.zone.offsetAt(instant)
        val offset = suffix.substring(index)
        return UtcOffset.parse(if (offset.length == 3) offset + ":00" else offset)
    }
    private fun next(row: RawRecord): String {
        row.data.time("updatedAt") // Refuses a time that can't be read
        val raw = updatedToPass(row.data, now = context.now, zone = context.zone)
        val prev = timestamp(raw, context.zone) ?: MIN_INSTANT
        val next = SyncRules.nextUpdatedAt(prev, context.now)
        val nextClock = PlantLogMoment(context.now).wire()
        if (next == timestamp(nextClock, context.zone)) return nextClock
        val offset = raw?.let { offsetOf(it, prev) } ?: UtcOffset.ZERO
        return PlantLogMoment(next, offset).wire()
    }
    private fun newRow(kind: String, fields: Map<String, JsonElement>, fixedId: String? = null): RecordWrite.New {
        val stamp = utcNow()
        val obj = JsonObject(fields + linkedMapOf("id" to JsonPrimitive(id(fixedId ?: context.newId())),
            "createdAt" to JsonPrimitive(stamp), "updatedAt" to JsonPrimitive(stamp), "deletedAt" to JsonNull))
        return RecordWrite.New(RawRecord.read(context.space, kind, obj.toString()))
    }

    private fun edit(row: RawRecord, fields: Map<String, JsonElement>, deleting: Boolean = false, revive: Boolean = false): RecordWrite.Edit {
        val original = row.data
        val changes = mutableListOf<JsonEdit>()
        fun change(k: String, v: JsonElement) {
            for (alternative in original.keys) {
                if (alternative != k && alternative.isWebField(k))
                    changes += JsonEdit.Remove(listOf(JsonStep.Field(alternative)))
            }
            changes += JsonEdit.Set(listOf(JsonStep.Field(k)), v)
        }
        for ((key, value) in fields) {
            val old = original.stored(key) ?: JsonNull
            val equivalent = when {
                key == "kind" && row.key.kind == SUPPLIES -> typedName<StockKind>(old).j() == value
                key == "unit" && row.key.kind == SUPPLIES -> typedName<StockUnit>(old).j() == value
                key in setOf("productId", "sellerId") -> original.text(key)?.let(::id).j() == value
                key in setOf("owned", "keepsMonths") && old != JsonNull && value != JsonNull ->
                    requireInt(old) == requireInt(value)
                key in setOf("amount", "price") -> storedDecimal(old) == decimalParts(value)
                key in setOf("boughtAt", "at") && old != JsonNull && value != JsonNull ->
                    original.time(key) == requireNotNull(timestamp(value.jsonPrimitive.content, context.zone)) &&
                        offsetOf(old.jsonPrimitive.content, original.time(key)!!) == offsetOf(value.jsonPrimitive.content, original.time(key)!!)
                else -> old == value
            }
            if (!equivalent) change(key, value)
        }
        val stamp = if (revive) utcNow() else next(row)
        if (!deleting && (revive || (original.time("createdAt") ?: MIN_INSTANT) == MIN_INSTANT)) change("createdAt", JsonPrimitive(utcNow()))
        change("updatedAt", JsonPrimitive(stamp))
        if (deleting) change("deletedAt", JsonPrimitive(stamp))
        else if (revive) change("deletedAt", JsonNull)
        return RecordWrite.Edit(row.key, changes)
    }
    private inline fun <reified E: Enum<E>> typedName(value: JsonElement) = (value as? JsonPrimitive)?.takeIf { it.isString }
        ?.let { DotNetEnum.parse(it.content, enumValues<E>().asList())?.name }

    /** Save a new or edited supply. Supply and product inputs are the rows at the destination ids. */
    fun saveSupply(form: SupplyForm, stored: RawRecord? = null, product: RawRecord? = null): RecordWrite {
        val pid = form.productId?.let(::id)
        val fixedId = pid?.let(::productSupplyId)
        if (stored != null) {
            check(stored, SUPPLIES)
            require(fixedId == null || stored.key.id == fixedId)
            require(live(stored, SUPPLIES) || fixedId != null) { "Only a product supply can be restored this way." }
        }
        if (product != null) { check(product, "products"); require(pid == product.key.id) }
        val name = clean(if (product != null && live(product,"products")) product.data.text("name") else form.name)
        require(pid != null || name != null) { "A loose supply needs a name." }
        require(form.keepsMonths == null || form.keepsMonths in 1..120)
        val fields = linkedMapOf("name" to name.j(), "kind" to (if (pid == null) form.kind else StockKind.Water)?.name.j(),
            "unit" to form.unit?.name.j(), "productId" to pid.j(), "notes" to clean(form.notes).j(),
            "openedOn" to form.openedOn?.toString().j(), "keepsMonths" to (form.keepsMonths?.let(::JsonPrimitive) ?: JsonNull))
        return if (stored == null) newRow(SUPPLIES, fields, fixedId) else edit(stored, fields, revive = !live(stored, SUPPLIES))
    }

    private fun remove(row: RawRecord?, kind: String): List<RecordWrite> =
        if (row != null && live(row, kind)) listOf(edit(row, emptyMap(), deleting = true)) else emptyList()

    private fun removals(rows: List<RawRecord>, field: String, selectedId: String): List<RecordWrite> {
        val match = id(selectedId)
        return rows.filter { live(it, ENTRIES) && it.data.text(field)?.let(::id) == match }
            .map { edit(it, emptyMap(), deleting = true) }
    }
    fun deleteSupply(supplyId: String, stored: RawRecord?, entries: List<RawRecord>): List<RecordWrite> {
        val entryWrites = removals(entries, "supplyId", supplyId)
        require(stored == null || stored.key.id == id(supplyId))
        return entryWrites + remove(stored, SUPPLIES)
    }
    fun undoEntry(entry: RawRecord?) = remove(entry, ENTRIES)
    fun deleteLine(item: RawRecord?) = remove(item, ITEMS)
    fun returnTakeoff(sourceId: String, entries: List<RawRecord>) = removals(entries, "usedForId", sourceId)

    private fun entry(supplyId: String, at: PlantLogMoment, kind: StockMark, amount: JsonPrimitive?,
        price: JsonPrimitive?, sellerId: String?, source: String? = null): RecordWrite {
        positiveOrZero(amount); positiveOrZero(price)
        return newRow(ENTRIES, linkedMapOf("supplyId" to JsonPrimitive(id(supplyId)), "at" to JsonPrimitive(at.wire()),
            "kind" to JsonPrimitive(kind.name), "amount" to (amount ?: JsonNull), "price" to (price ?: JsonNull),
            "sellerId" to sellerId?.let(::id).j(), "usedForId" to source?.let(::id).j()))
    }
    fun mark(supplyId: String, kind: StockMark, amount: JsonPrimitive? = null, price: JsonPrimitive? = null,
        sellerId: String? = null, at: PlantLogMoment = localNow()): RecordWrite =
        entry(supplyId, at, kind, amount.takeIf { kind == StockMark.Bought || kind == StockMark.Counted },
            price.takeIf { kind == StockMark.Bought }, sellerId.takeIf { kind == StockMark.Bought })

    fun takeOff(sourceId: String, lines: List<SupplyTakeoff>, entries: List<RawRecord>, day: LocalDate? = null): List<RecordWrite> {
        val previous = returnTakeoff(sourceId, entries)
        val moment = day?.let { PhotoDates.momentOn(it,context.now,context.zone) } ?: localNow()
        return previous + lines.mapNotNull { line ->
            decimalParts(line.amount)?.takeIf { !it.startsWith('-') && it != "0" }?.let {
                entry(line.supplyId, moment, StockMark.Used, line.amount, null, null, sourceId)
            }
        }
    }

    fun runningLowForProduct(product: RawRecord, supply: RawRecord?): List<RecordWrite> {
        require(live(product, "products"))
        val fixed = productSupplyId(product.key.id)
        require(supply == null || supply.key.id == fixed)
        val initial = if (supply == null || !live(supply,SUPPLIES))
            listOf(saveSupply(SupplyForm(null, StockKind.Water, StockUnit.Millilitres, product.key.id), supply, product)) else emptyList()
        return initial + mark(fixed, StockMark.RunningLow)
    }

    private fun newLine(text: String, potId: String?) = newRow(ITEMS, linkedMapOf("text" to JsonPrimitive(text),
        "potId" to potId.j(), "boughtAt" to JsonNull, "amount" to JsonNull, "price" to JsonNull, "sellerId" to JsonNull))
    fun addLine(text: String?): List<RecordWrite> = clean(text)?.let { listOf(newLine(it, null)) } ?: emptyList()

    fun addPot(pot: RawRecord, items: List<RawRecord>, generatedFamilyName: (RawRecord) -> String): List<RecordWrite> {
        require(live(pot, "pots"))
        if (items.any { live(it, ITEMS) && it.data.text("potId")?.let(::id) == pot.key.id && it.data.time("boughtAt") == null })
            return emptyList()
        val family = clean(pot.data.text("name")) ?: generatedFamilyName(pot)
        require(clean(family) != null)
        val top = storedDecimal(pot.data.stored("topCm"))
        val name = if (top == null) family else family + ", " + roundedSize(top) + " cm"
        return listOf(newLine(name, pot.key.id))
    }
    private fun validItem(item: RawRecord) {
        require(live(item, ITEMS) && clean(item.data.text("text")) != null)
    }
    private fun validateStoredAmounts(item: RawRecord) {
        validItem(item)
        for (field in listOf("amount", "price")) {
            require(storedDecimal(item.data.stored(field))?.startsWith('-') != true) { "A price or amount cannot be negative." }
        }
    }
    fun tick(item: RawRecord): RecordWrite {
        validateStoredAmounts(item)
        return edit(item, mapOf("boughtAt" to JsonPrimitive(localNow().wire())))
    }
    fun untick(item: RawRecord): RecordWrite {
        validateStoredAmounts(item)
        return edit(item, mapOf("boughtAt" to JsonNull))
    }

    private fun purchaseFields(row: RawRecord, dateField: String, details: PurchaseDetails): Map<String,JsonElement> {
        positiveOrZero(details.amount); positiveOrZero(details.price)
        require(details.day != null || dateField != "at") { "A purchase has a day." }
        val existing = row.data.time(dateField)
        val current = existing ?: if (dateField == "at") MIN_INSTANT else context.now
        val at = if (details.day == null) null else if (current.toLocalDateTime(context.zone).date == details.day) {
            row.data.text(dateField) ?: if (dateField == "at") PlantLogMoment(MIN_INSTANT).wire() else localNow().wire()
        } else PhotoDates.momentOn(details.day,context.now,context.zone).wire()
        return mapOf("amount" to (details.amount ?: JsonNull), "price" to (details.price ?: JsonNull),
            "sellerId" to details.sellerId?.let(::id).j(), dateField to at.j())
    }
    fun updateEntryBought(entry: RawRecord?, details: PurchaseDetails): List<RecordWrite> =
        if (entry == null || !live(entry, ENTRIES)) emptyList()
        else listOf(edit(entry, purchaseFields(entry, "at", details)))

    // Intentionally atomic: C# can persist the first purchase change before a later related write fails.
    fun updateItemBought(item: RawRecord, details: PurchaseDetails, pot: RawRecord? = null): List<RecordWrite> {
        validItem(item)
        val firstAmount = storedDecimal(item.data.stored("amount")) == null
        val saved = edit(item, purchaseFields(item, "boughtAt", details))
        val amount = decimalParts(details.amount)
        if (!details.raisePot || !firstAmount || amount == null || amount == "0" || pot == null) return listOf(saved)
        val potId = item.data.text("potId")?.let(::id) ?: return listOf(saved)
        require(pot.key.id == potId)
        if (!live(pot,"pots")) return listOf(saved)
        val count = pot.data.nonnull("owned")?.let { requireInt(it) } ?: 1
        val increase = requireNotNull(amount.substringBefore('.').toIntOrNull()) { "The amount exceeds the pot count range." }
        val owned = count + increase
        require(owned >= 1)
        validatePot(pot.data)
        val changes = if (increase == 0) emptyMap() else mapOf("owned" to JsonPrimitive(owned))
        return listOf(saved, edit(pot, changes))
    }

    private fun requireInt(value: JsonElement): Int {
        require(value is JsonPrimitive && Regex("[+-]?[0-9]+").matches(value.content))
        return requireNotNull(value.content.toIntOrNull())
    }

    private fun validatePot(pot: JsonObject) {
        val flag = pot.nonnull("forPropagation")?.let {
            require(it is JsonPrimitive && !it.isString)
            requireNotNull(it.booleanOrNull)
        } ?: false
        require(!flag || clean(pot.text("name")) != null)
        val top = storedDecimal(pot.stored("topCm")); val bottom = storedDecimal(pot.stored("bottomCm"))
        val rim = storedDecimal(pot.stored("rimMm")); val height = storedDecimal(pot.stored("heightCm"))
        require(listOfNotNull(top,bottom,rim,height).all { it != "0" && !it.startsWith('-') })
        require(top == null || bottom == null || compareDecimal(bottom,top) <= 0)
        if (top != null && rim != null) require(compareDecimal(rim, timesFive(top)) < 0)
    }
}

