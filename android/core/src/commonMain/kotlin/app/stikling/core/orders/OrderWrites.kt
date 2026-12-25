package app.stikling.core.orders

import app.stikling.core.sync.nextUpdatedPast
import app.stikling.core.measurements.restored
import app.stikling.core.model.DotNetText
import app.stikling.core.model.MIN_INSTANT
import app.stikling.core.plantform.PlantRecordRules
import app.stikling.core.plantform.PlantRow
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.*
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.core.today.sellerId
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*
import kotlin.time.Duration
import kotlin.time.Instant

/** A snapshot from one collection. Lists keep the order in which the repositories returned them. */
data class OrderRows(
    val orders: List<RawRecord> = emptyList(),
    val items: List<RawRecord> = emptyList(),
    val plants: List<RawRecord> = emptyList(),
    val wishes: List<RawRecord> = emptyList(),
    val sellers: List<RawRecord> = emptyList(),
)

/** Adding a link returns its existing or newly allocated item ID, or null if a parent is missing. */
data class OrderLink(val itemId: String?, val writes: List<RecordWrite>)

private val zero = "00000000-0000-0000-0000-000000000000"
private val orderKeys = listOf("sellerId", "sellerName", "orderedOn", "expectedOn", "shipping", "notes")
private val itemKeys = listOf("orderId", "name", "genus", "species", "cultivar", "price", "wishId", "plantId",
    "propagationId", "arrivedOn", "didNotCome")

private fun String?.wire(): JsonElement = this?.let(::JsonPrimitive) ?: JsonNull
private fun blank(value: String?) = value == null || value.all(DotNetText::isWhiteSpace)
private fun clean(value: String?): String? = value?.splitToSequence(*whiteSpace)
    ?.filter { it.isNotEmpty() }?.joinToString(" ")?.ifEmpty { null }
private val whiteSpace = charArrayOf('\t', '\n', '\u000b', '\u000c', '\r', ' ', '\u0085', '\u00a0', '\u1680',
    '\u2000', '\u2001', '\u2002', '\u2003', '\u2004', '\u2005', '\u2006', '\u2007', '\u2008', '\u2009',
    '\u200a', '\u2028', '\u2029', '\u202f', '\u205f', '\u3000')

// The web serializer matches entity property names without regard to case. If aliases coexist,
// its last matching property supplies the value. Keep the original spelling on edits.
private fun JsonObject.spelling(key: String) = keys.lastOrNull {
    it == key || DotNetText.ignoreCaseKey(it) == DotNetText.ignoreCaseKey(key)
}
private fun JsonObject.value(key: String) = spelling(key)?.let(::get)
private fun JsonObject.known(keys: Collection<String>) =
    keys.mapNotNull { name -> value(name)?.let { name to it } }.toMap()

private fun JsonObject.s(key: String): String? {
    val v = value(key) ?: return null
    if (v == JsonNull) return null
    require(v is JsonPrimitive && v.isString) { "A stored text field cannot be read." }
    return v.content
}
private fun JsonObject.id(key: String) = s(key)?.let { requireNotNull(guid(it)) { "A stored ID cannot be read." } }
private fun JsonObject.flag(key: String): Boolean {
    val v = value(key) ?: return false
    require(v is JsonPrimitive && !v.isString)
    return requireNotNull(v.booleanOrNull)
}
private fun date(value: String): LocalDate {
    require(value.length == 10 && value[4] == '-' && value[7] == '-')
    return LocalDate.parse(value).also { require(it.year in 1..9999) }
}
private fun stamp(at: Instant): String = RecordStamp.text(at).let {
    it.take(19) + it.substring(19, 27).trimEnd('0').trimEnd('.') + it.substring(27)
}

// System.Text.Json's web profile also reads decimals quoted as UTF-8 text. Round to the
// nearest even 96-bit coefficient, with at most 28 decimal places, without binary floating point.
private val numeric = Regex("""([+-]?)([0-9]*)(?:\.([0-9]*))?(?:[eE]([+-]?[0-9]+))?""")
private fun amount(value: JsonElement?): String? {
    if (value == null || value == JsonNull) return null
    require(value is JsonPrimitive)
    val (sign, whole, fraction, power) = requireNotNull(numeric.matchEntire(value.content)).destructured
    require(whole.isNotEmpty() || fraction.isNotEmpty())
    val digits = (whole + fraction).trimStart('0')
    if (digits.isEmpty()) return "0"
    val exponent = power.toLongOrNull() ?: when {
        power.isEmpty() -> 0L
        power.startsWith('-') -> return "0"
        else -> throw IllegalArgumentException("The price is outside the decimal range.")
    }
    if (exponent < -10000000000L) return "0"
    require(exponent <= 10000000000L)
    val scale = fraction.length.toLong() - exponent
    val integerLength = digits.length - scale
    require(integerLength <= 29)
    if (integerLength < -28) return "0"
    val maximum = "79228162514264337593543950335"
    var candidateScale = scale.coerceIn(0, 28).toInt()
    while (candidateScale >= 0) {
        val keep = (integerLength + candidateScale).toInt()
        var coefficient = when {
            keep <= 0 -> "0"
            keep >= digits.length -> digits.padEnd(keep, '0')
            else -> digits.take(keep)
        }
        if (keep >= 0 && keep < digits.length && (digits[keep] > '5' || (digits[keep] == '5' &&
                (coefficient.last().digitToInt() % 2 == 1 || digits.substring(keep + 1).any { it != '0' })))) {
            val head = coefficient.trimEnd('9')
            coefficient = if (head.isEmpty()) "1" + "0".repeat(coefficient.length)
                else head.dropLast(1) + (head.last() + 1) + "0".repeat(coefficient.length - head.length)
        }
        if (coefficient.length < 29 || coefficient.length == 29 && coefficient <= maximum) {
            if (coefficient == "0") return "0"
            val decimal = if (candidateScale == 0) coefficient else {
                val padded = coefficient.padStart(candidateScale + 1, '0')
                (padded.dropLast(candidateScale) + "." + padded.takeLast(candidateScale)).trimEnd('0').trimEnd('.')
            }
            return (if (sign == "-") "-" else "") + decimal
        }
        candidateScale--
    }
    throw IllegalArgumentException("The price is outside the decimal range.")
}

private fun storedValue(key: String, value: JsonElement): JsonElement =
    if (key in listOf("price", "pricePaid", "shipping") && value is JsonPrimitive && value.isString)
        wireJson.parseToJsonElement(requireNotNull(amount(value)))
    else value

private fun same(key: String, a: JsonElement?, b: JsonElement?): Boolean =
    if (key in listOf("price", "pricePaid", "shipping")) amount(a) == amount(b)
    else (a ?: fallback(key)) == (b ?: fallback(key))

private fun fallback(key: String): JsonElement = when (key) {
    "didNotCome" -> JsonPrimitive(false)
    "orderedOn" -> JsonPrimitive("0001-01-01")
    "orderId" -> JsonPrimitive(zero)
    else -> JsonNull
}

private class Changes(val rows: OrderRows, val ctx: WriteContext, val role: CollectionRole, kind: String,
                      opened: OrderRows = OrderRows()) {
    private val before = (opened.orders + opened.items).associateBy { it.key }
    val writes = mutableListOf<RecordWrite>()
    val state = mutableMapOf<RecordKey, RawRecord>()
    init {
        require(ctx.space.owner == RecordOwner.Collection)
        require(HelperSync.maySend(kind, "{}", ctx.createdBy.orEmpty(), role)) { "This role cannot change an order." }
        for ((expected, group) in listOf("orders" to rows.orders, "orderItems" to rows.items, "plants" to rows.plants,
            "sellers" to rows.sellers, "wishes" to rows.wishes)) for (row in group) {
            require(row.key.space == ctx.space && row.key.kind == expected && state.put(row.key, row) == null)
        }
    }
    fun time(row: JsonObject, key: String): Instant {
        if (row.value(key) == JsonNull && key != "deletedAt") errorField()
        return row.s(key)?.let { requireNotNull(timestamp(it, ctx.zone)) } ?: MIN_INSTANT
    }
    private fun errorField(): Nothing = throw IllegalArgumentException("The stored timestamp cannot be read.")
    fun live(r: RawRecord): Boolean {
        if (r.data.value("deletedAt") == null || r.data.value("deletedAt") == JsonNull) return true
        time(r.data, "deletedAt")
        return false
    }
    fun stored(kind: String, id: String?) = id?.let { state[RecordKey(ctx.space, kind, requireNotNull(guid(it)))] }
    fun find(kind: String, id: String?) = stored(kind, id)?.takeIf(::live)
    fun orderItems(id: String) = rows.items.map { state.getValue(it.key) }.filter { live(it) && it.data.id("orderId") == id }
    /** What the form shows for a stored row: the row, or the copy the form opened when the row was deleted since. */
    fun shown(row: RawRecord?): JsonObject? = when {
        row == null -> null
        live(row) -> row.data
        else -> requireNotNull(before[row.key]?.takeIf(::live)) { "A deleted record only comes back from the form that had it open." }.data
    }
    fun save(kind: String, id: String, fields: JsonObject, existing: RawRecord?, madeAt: Instant = ctx.now) {
        if (existing == null) {
            val keys = if (kind == "orders") orderKeys else itemKeys
            val data = buildJsonObject {
                for (key in keys) put(key, storedValue(key, fields[key] ?: fallback(key)))
                put("id", id); put("createdAt", stamp(madeAt)); put("updatedAt", stamp(madeAt)); put("deletedAt", JsonNull)
            }
            val row = RawRecord.read(ctx.space, kind, data.toString())
            require(row.key !in state) { "A new record would replace an existing ID." }
            state[row.key] = row
            writes += RecordWrite.New(row)
        } else {
            change(existing, if (live(existing)) fields else restored(checkNotNull(shown(existing)), fields), false)
        }
    }
    private fun change(row: RawRecord, fields: JsonObject, deletion: Boolean) {
        require(HelperSync.maySend(row.key.kind, row.json, ctx.createdBy.orEmpty(), role))
        val data = row.data
        time(data, "updatedAt") // Refuses a time that can't be read
        val updated = stamp(nextUpdatedPast(data, ctx.now, ctx.zone))
        val edits = mutableListOf<JsonEdit>()
        fun set(k: String, v: JsonElement) { edits += JsonEdit.Set(listOf(JsonStep.Field(data.spelling(k) ?: k)), storedValue(k, v)) }
        for ((key, value) in fields) if (!same(key, data.value(key), value)) set(key, value)
        if (!deletion && time(data, "createdAt") == MIN_INSTANT) set("createdAt", JsonPrimitive(stamp(ctx.now)))
        set("updatedAt", JsonPrimitive(updated))
        if (deletion) set("deletedAt", JsonPrimitive(updated))
        writes += RecordWrite.Edit(row.key, edits)
        state[row.key] = row.edit(edits)
    }
    fun delete(row: RawRecord) = change(row, JsonObject(emptyMap()), true)
    fun savePlant(plant: RawRecord, fields: JsonObject) {
        val edited = JsonObject(plant.data.known(PlantRecordRules.changeable) + fields)
        require(PlantRecordRules.readable(edited) &&
            PlantRecordRules.valid(PlantRow(edited), plant.key.id, ctx.now.toLocalDateTime(ctx.zone).date))
        change(plant, fields, false)
    }
    fun giveSeller(plant: RawRecord, id: String?, name: String?) {
        if (plant.data.id("sellerId") == null && blank(plant.data.s("source")) && name != null)
            savePlant(plant, buildJsonObject { put("sellerId", id.wire()); put("source", name) })
    }
    fun seller(order: JsonObject): Pair<String?, String?> {
        val fallback = clean(order.s("sellerName"))
        val links = rows.sellers.map { row -> MergeLink(row.key.id, time(row.data, "createdAt"), !live(row),
            row.data.id("mergedIntoId"), isInferredByCreatedAt(time(row.data, "createdAt"))) }
        val resolver = MergeTargets(links)
        val byId = order.id("sellerId")
        val id = when {
            byId != null -> resolver.find(byId)
            fallback == null -> null
            else -> authoredFirstByCreatedAt(
                rows.sellers.filter { live(it) && clean(it.data.s("name"))?.let(DotNetText::ignoreCaseKey) == DotNetText.ignoreCaseKey(fallback) },
                { time(it.data, "createdAt") }, { it.key.id },
            ).firstOrNull()?.key?.id ?: resolver.find(sellerId(fallback))
        }
        val seller = rows.sellers.firstOrNull { it.key.id == id }
        val last = resolver.deletedEnd(byId)?.let { end -> rows.sellers.firstOrNull { it.key.id == end }?.data?.s("name") }
        return id to (seller?.data?.s("name") ?: clean(last) ?: fallback)
    }
}

private fun validateOrder(data: JsonObject) {
    require(data.id("sellerId") != null || !blank(data.s("sellerName")))
    require(amount(data.value("shipping"))?.startsWith("-") != true)
    val day = date(requireNotNull(data.s("orderedOn")) { "An order needs the day it was made." })
    require(data.s("expectedOn")?.let(::date)?.let { it >= day } != false)
    data.s("notes")
}
private fun validateItem(data: JsonObject) {
    val name = data.s("name"); val genus = data.s("genus")
    val plant = data.id("plantId"); val cutting = data.id("propagationId")
    require(!blank(name) || !blank(genus) || plant != null || cutting != null)
    require(amount(data.value("price"))?.startsWith("-") != true)
    data.s("species"); data.s("cultivar"); data.id("wishId"); data.flag("didNotCome")
    data.s("arrivedOn")?.let(::date)
}

/** The returned writes are applied in order. */
object OrderWrites {
    /**
     * The form passes its edited fields, and a field left out stays as it is stored in [rows]. [opened] holds
     * the order and its lines as the form loaded them, empty for a new order. An order or a line deleted on
     * another device since comes back from there, as the web saves its whole copy, because the server strips a
     * deleted record to its id and dates. A deleted one that isn't in [opened] is refused.
     * A deleted line that is left out stays deleted. For the lines in [repriced] the person changed the price, so a plant gets
     * it also when the line had that price already, or when it was emptied. The others follow the web, which compares with the line.
     *
     * An order lists its items by when they were made, and the web saves them one at a time. Here each new one is made
     * [apart] after the one before it, so they stay in the order they were typed.
     */
    fun save(form: JsonObject, lines: List<JsonObject>, removed: Set<String>, rows: OrderRows, opened: OrderRows,
             context: WriteContext, role: CollectionRole, repriced: Set<String> = emptySet(), apart: Duration = Duration.ZERO): List<RecordWrite> {
        val c = Changes(rows, context, role, "orders", opened)
        val orderId = requireNotNull(form.id("id"))
        val order = c.stored("orders", orderId)
        require(form.keys.all { it in orderKeys || it == "id" })
        val orderFields = JsonObject((c.shown(order)?.known(orderKeys).orEmpty() + form).filterKeys { it in orderKeys })
        validateOrder(orderFields)
        val prepared = lines.map { line ->
            require(line.keys.all { it in itemKeys || it == "id" })
            val id = requireNotNull(line.id("id"))
            val current = c.stored("orderItems", id)
            val item = JsonObject(((c.shown(current)?.known(itemKeys).orEmpty() + line).filterKeys { it in itemKeys }) + ("orderId" to JsonPrimitive(orderId)))
            validateItem(item)
            id to item
        }
        c.save("orders", orderId, orderFields, order)
        val stored = c.orderItems(orderId).associateBy { it.key.id }
        val removedIds = removed.map { requireNotNull(guid(it)) }.toSet()
        val keep = prepared.map { it.first }.toSet()
        for ((id, row) in stored) if (id in removedIds && id !in keep) c.delete(row)
        var added = 0
        for ((id, fields) in prepared) {
            val linked = fields.id("plantId")
            val previous = stored[id]
            if (previous == null) c.find("plants", linked)?.let { plant ->
                // A stored seller can have been renamed, merged or deleted since. One this save makes isn't in the rows yet
                val onOrder = orderFields.id("sellerId")
                val (sellerId, sellerName) = if (rows.sellers.any { it.key.id == onOrder }) c.seller(orderFields)
                    else onOrder to clean(orderFields.s("sellerName"))
                c.giveSeller(plant, sellerId, sellerName)
            }
            val price = fields["price"]
            if (price != null && (id in repriced || price != JsonNull && !same("price", previous?.data?.value("price"), price)))
                c.find("plants", linked)?.let { plant ->
                    if (!same("pricePaid", plant.data.value("pricePaid"), price))
                        c.savePlant(plant, buildJsonObject { put("pricePaid", price) })
                }
            val there = c.stored("orderItems", id)
            c.save("orderItems", id, fields, there, context.now + apart * added)
            if (there == null) added++
        }
        return c.writes
    }

    fun addPlant(orderId: String, plantId: String, rows: OrderRows, context: WriteContext, role: CollectionRole): OrderLink =
        add(orderId, plantId, true, rows, context, role)

    fun addWish(orderId: String, wishId: String, rows: OrderRows, context: WriteContext, role: CollectionRole): OrderLink =
        add(orderId, wishId, false, rows, context, role)

    private fun add(orderId: String, targetId: String, plant: Boolean, rows: OrderRows, context: WriteContext, role: CollectionRole): OrderLink {
        val c = Changes(rows, context, role, "orderItems")
        val order = c.find("orders", orderId) ?: return OrderLink(null, emptyList())
        val target = c.find(if (plant) "plants" else "wishes", targetId) ?: return OrderLink(null, emptyList())
        val key = if (plant) "plantId" else "wishId"
        val already = c.orderItems(order.key.id).filter { it.data.id(key) == target.key.id }
            .minWithOrNull(compareBy({ c.time(it.data, "createdAt") }, { it.key.id }))
        if (already != null) return OrderLink(already.key.id, emptyList())
        if (plant) {
            val (sellerId, sellerName) = c.seller(order.data)
            c.giveSeller(target, sellerId, sellerName)
        }
        val fields = buildJsonObject {
            put("orderId", order.key.id); put(key, target.key.id)
            put("name", target.data.s(if (plant) "nickname" else "name").wire())
            for (name in listOf("genus", "species", "cultivar")) put(name, target.data.s(name).wire())
        }
        validateItem(fields)
        val id = requireNotNull(guid(context.newId()))
        c.save("orderItems", id, fields, null)
        return OrderLink(id, c.writes)
    }

    fun setDidNotCome(itemId: String, value: Boolean, rows: OrderRows, context: WriteContext, role: CollectionRole): List<RecordWrite> {
        val c = Changes(rows, context, role, "orderItems")
        val item = c.find("orderItems", itemId) ?: return emptyList()
        if (item.data.flag("didNotCome") == value || value && (item.data.id("plantId") != null || item.data.id("propagationId") != null))
            return emptyList()
        val fields = buildJsonObject { put("didNotCome", value) }
        validateItem(JsonObject(item.data.known(itemKeys) + fields))
        c.save("orderItems", item.key.id, fields, item)
        return c.writes
    }

    fun delete(orderId: String, rows: OrderRows, context: WriteContext, role: CollectionRole): List<RecordWrite> {
        val c = Changes(rows, context, role, "orders")
        val id = requireNotNull(guid(orderId))
        c.orderItems(id).forEach(c::delete)
        c.find("orders", id)?.let(c::delete)
        return c.writes
    }
}
