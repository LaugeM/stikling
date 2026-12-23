package app.stikling.core.orders

import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetText
import app.stikling.core.plantform.PlaceFormWrites
import app.stikling.core.sellers.SellerKind
import app.stikling.core.sellers.SellerWrites
import app.stikling.core.stock.roundedSize
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.*
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

data class OrderDraft(val form: JsonObject, val sellerText: String?, val lines: List<JsonObject>)
data class ParcelChoice(val choice: UnpackChoice, val ticked: Boolean = true, val missing: Boolean = false) {
    fun toggle() = copy(ticked = !ticked, missing = ticked && missing)
}

object OrderPageRules {
    fun form(data: OrderPageData, today: LocalDate, id: String?, newId: () -> String, seller: String? = null,
             wish: String? = null): OrderDraft? {
        require(data.canEdit)
        if (id != null) return data.parcel(id)?.let { OrderDraft(it.form, it.sellerName, it.lines.map { line -> line.form }) }
        val offer = wish?.let { data.openWishes[guid(it)] }
        val lines = listOfNotNull(offer?.let { w -> buildJsonObject {
            put("id", newId()); put("wishId", w.key.id)
            for (field in listOf("name","genus","species","cultivar")) put(field, JsonPrimitive(w.data.text(field)))
        } })
        return OrderDraft(buildJsonObject { put("id", newId()); put("orderedOn", today.toString()) },
            seller?.let(data.sellerDisplay), lines)
    }

    /** The editable row takes its names and price from the selected plant, without saving it yet. */
    fun plantLine(plant: OrderPlantPick, lines: List<JsonObject>, newId: () -> String): JsonObject? =
        if (lines.any { it.idAt("plantId") == plant.plant.id }) null else buildJsonObject {
            put("id", newId()); put("plantId", plant.plant.id); put("name", JsonPrimitive(plant.plant.nickname))
            put("genus", JsonPrimitive(plant.plant.genus)); put("species", JsonPrimitive(plant.plant.species))
            put("cultivar", JsonPrimitive(plant.plant.cultivar)); put("price", plant.price?.let(wireJson::parseToJsonElement) ?: JsonNull)
        }

    fun typed(line: JsonObject, name: String?): JsonObject = JsonObject(line + mapOf(
        "name" to JsonPrimitive(name), "genus" to JsonNull, "species" to JsonNull, "cultivar" to JsonNull))
    fun picked(line: JsonObject, genus: String?, species: String?, cultivar: String?): JsonObject = JsonObject(line + mapOf(
        "name" to JsonNull, "genus" to JsonPrimitive(genus), "species" to JsonPrimitive(species), "cultivar" to JsonPrimitive(cultivar)))

    fun priceText(price: String?, language: String) = price?.let(::roundedSize).orEmpty().let {
        if (language.substringBefore('-').equals("da",true)) it.replace('.', ',') else it
    }
    fun parsePrice(text: String?): JsonElement {
        val raw = text?.let(DotNetText::trim)?.replace(',', '.') ?: return JsonNull
        val s = if (raw.lastOrNull() == '-' || raw.lastOrNull() == '+') {
            if (raw.firstOrNull() in listOf('-', '+')) return JsonNull
            raw.last() + raw.dropLast(1)
        } else raw
        if (!Regex("""[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)""").matches(s)) return JsonNull
        return runCatching { wireJson.parseToJsonElement(requireNotNull(storedDecimal(JsonPrimitive(s)))) }.getOrNull() ?: JsonNull
    }

    fun kept(lines: List<JsonObject>) = lines.filter { it.idAt("plantId") != null || it.idAt("propagationId") != null ||
            orderWords(it.text("name")) != null || orderWords(it.text("genus")) != null }

    /** These identifiers are resource suffixes. A blank seller explicitly clears the previous link. */
    fun errors(draft: OrderDraft): List<String> = buildList {
        val f = draft.form
        if (tidySeller(draft.sellerText) == null) add("order_needs_seller")
        if (storedDecimal(f.webField("shipping"))?.startsWith('-') == true) add("order_shipping_negative")
        val ordered = f.text("orderedOn")?.let(LocalDate::parse) ?: LocalDate(1,1,1)
        if (f.text("expectedOn")?.let(LocalDate::parse)?.let { it < ordered } == true) add("order_expected_before_ordered")
        if (kept(draft.lines).any { storedDecimal(it.webField("price"))?.startsWith('-') == true }) add("order_item_price_negative")
    }

    fun save(draft: OrderDraft, removed: Set<String>, rows: OrderRows, c: WriteContext, role: CollectionRole): List<RecordWrite> {
        require(errors(draft).isEmpty())
        val sellers = rows.sellers.map { row ->
            // The seller writer expects canonical spellings. Choosing only reads here or creates a new seller.
            val fields = row.data.project(listOf("id","name","createdAt","updatedAt","deletedAt","mergedIntoId"))
            RawRecord.read(c.space, "sellers", JsonObject(row.data + fields).toString())
        }
        val choice = SellerWrites(sellers,c,role).choose(draft.sellerText, SellerKind.OnlineShop, draft.form.idAt("sellerId"))
        val head = JsonObject(draft.form + mapOf("sellerId" to JsonPrimitive(choice.sellerId),
            "sellerName" to JsonPrimitive(choice.source), "notes" to JsonPrimitive(orderWords(draft.form.text("notes")))))
        return choice.writes + OrderWrites.save(head, kept(draft.lines), removed, rows, c, role)
    }

    fun startingChoices(parcel: Parcel) = parcel.lines.filter { it.waiting }.map { ParcelChoice(UnpackChoice(it.id)) }
    fun canSave(choices: List<ParcelChoice>) = choices.any { it.ticked || it.missing }

    /** Missing items are applied first. Only then is a place resolved and the checked items unpacked. */
    fun unpack(parcel: Parcel, choices: List<ParcelChoice>, arrivedOn: LocalDate, place: String?, data: OrderPageData,
               rows: OrderRows, batches: List<RawRecord>, photos: List<RawRecord>, c: WriteContext, role: CollectionRole): UnpackResult {
        require(role == CollectionRole.Editor && data.mayUnpack(parcel) && canSave(choices))
        val current = parcel.lines.filter { it.waiting }.map { it.id }.toSet()
        val ids = choices.map { requireNotNull(guid(it.choice.itemId)) }
        require(ids.all { it in current } && ids.distinct().size == ids.size)
        val writes = mutableListOf<RecordWrite>()
        var items = rows.items
        for (row in choices.filter { !it.ticked && it.missing }) {
            val marked = OrderWrites.setDidNotCome(row.choice.itemId, true, rows.copy(items = items), c, role)
            for (w in marked) {
                require(w is RecordWrite.Edit)
                items = items.map { if(it.key == w.key) it.edit(w.edits) else it }
            }
            writes.addAll(marked)
        }
        val picked = choices.filter { it.ticked }.map { it.choice }
        if (picked.isEmpty()) return UnpackResult(emptyList(), emptyList(), writes)
        val placeResult = PlaceFormWrites.placeId(place, null, data.places, role, c)
        val unpacked = OrderUnpackWrites.unpack(parcel.id, arrivedOn, placeResult.id, picked, rows.copy(items = items), batches, photos, c, role)
        return unpacked.copy(writes = writes + placeResult.writes + unpacked.writes)
    }

    fun delete(id: String, rows: OrderRows, c: WriteContext, role: CollectionRole) = OrderWrites.delete(id, rows, c, role)
}
