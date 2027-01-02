package app.stikling.core.orders

import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.storage.isWebField
import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetText
import app.stikling.core.names.NameSuggestion
import app.stikling.core.names.PlantNames
import app.stikling.core.plantform.PlaceFormWrites
import app.stikling.core.stock.PurchaseNumbers
import app.stikling.core.sellers.SellerKind
import app.stikling.core.sellers.SellerWrites
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.*
import app.stikling.core.today.*
import kotlin.time.Duration.Companion.microseconds
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** What an item became, which decides what can still be changed on it. */
@Serializable
enum class OrderLineIs { Waiting, Plant, Cutting, DidNotCome, MissingPlant, MissingCutting }

/** One item as it is typed. Its id is made when it is added, so saving twice never makes two. */
@Serializable
data class OrderLineDraft(
    val id: String, val name: String = "", val genus: String? = null, val species: String? = null, val cultivar: String? = null,
    val price: String = "",
    /** The price as it was shown first, to know whether the person changed it. */
    val priceWas: String = "",
    val wishId: String? = null, val plantId: String? = null, val state: OrderLineIs = OrderLineIs.Waiting,
    /** Linked plant's own price (empty when cleared), before the form's fallback to the item price. Local draft only. */
    val plantPriceAtOpen: String? = null,
) {
    val botanical get() = PlantNames.botanical(genus, species, cultivar)

    /** What the name box shows: the botanical name once one was picked, else what was typed. */
    val shown get() = botanical ?: name

    /** Typing goes back to free text. */
    fun typed(text: String) = copy(name = text, genus = null, species = null, cultivar = null)
    fun picked(found: NameSuggestion) = copy(name = "", genus = found.genus, species = found.species, cultivar = found.cultivar)
    internal val hasName get() = orderWords(name) != null || orderWords(genus) != null
    internal val names get() = listOf(name, genus.orEmpty(), species.orEmpty(), cultivar.orEmpty())
}

@Serializable
data class OrderDraft(
    val id: String, val isNew: Boolean, val seller: String = "", val orderedOn: String, val expectedOn: String? = null,
    val shipping: String = "", val notes: String = "", val lines: List<OrderLineDraft> = emptyList(),
    /** The items taken off. Only these are deleted, so one added on another device meanwhile stays. */
    val removed: List<String> = emptyList(),
) {
    fun line(id: String, change: (OrderLineDraft) -> OrderLineDraft) = copy(lines = lines.map { if (it.id == id) change(it) else it })
    fun remove(id: String) = copy(lines = lines.filterNot { it.id == id }, removed = removed + id)
}

/** The form as it opened, what is typed since, and the records it was opened from. It is kept as text when the phone is turned. */
@Serializable
data class OpenOrder(
    val opened: OrderDraft, val draft: OrderDraft, private val order: String? = null, private val items: List<String> = emptyList(),
    /** Whose marks the numbers are typed in. */
    val language: String = "en",
) {
    val changed get() = draft != opened
    internal fun rows(c: WriteContext) = OrderRows(
        orders = listOfNotNull(order).map { RawRecord.read(c.space, "orders", it) },
        items = items.map { RawRecord.read(c.space, "orderItems", it) },
    )
}

enum class OrderProblem { NeedsSeller, ShippingNegative, ExpectedBeforeOrdered, PriceNegative, NameNeeded, NotANumber, GroupedPrice }

/** [field] is "seller", "shipping", "expectedOn" or the id of an item. */
data class OrderError(val problem: OrderProblem, val field: String)

/** What to do with one item when the box is unpacked. */
@Serializable
data class ParcelChoice(
    val itemId: String, val name: String?, val isBotanical: Boolean, val ticked: Boolean = true, val missing: Boolean = false,
    val cutting: Boolean = false, val rating: String? = null, val problems: List<String> = emptyList(), val note: String = "",
    val genus: String = "", val species: String = "", val cultivar: String = "",
) {
    /** Ticking an item again takes the mark off that it didn't come. */
    fun toggle() = copy(ticked = !ticked, missing = ticked && missing)

    // Tidied names replace every name the item has, so without a genus the one it had is kept
    internal fun choice() = UnpackChoice(itemId, if (cutting) UnpackAs.Cutting else UnpackAs.Plant, rating, problems, note, genus, species, cultivar,
        name.takeIf { orderWords(genus) == null && listOf(species, cultivar).any { orderWords(it) != null } })
}

/** [skipped] counts the items that were unpacked, marked or removed on another device meanwhile, which are left as they are. */
data class ParcelUnpacked(val result: UnpackResult, val skipped: Int)

object OrderPageRules {
    /** Null for an order that isn't there. */
    fun form(data: OrderPageData, today: LocalDate, id: String?, newId: () -> String, seller: String? = null, wish: String? = null): OpenOrder? {
        require(data.canEdit)
        if (id != null) {
            val parcel = data.parcel(id) ?: return null
            val draft = OrderDraft(parcel.id, false, parcel.sellerName.orEmpty(), parcel.orderedOn.toString(), parcel.expectedOn?.toString(),
                priceText(parcel.shipping, data.language), parcel.form.text("notes").orEmpty(), parcel.lines.map { line ->
                    // As on the web, a plant without a price leaves the item's own in the box
                    val price = priceText(line.price ?: storedDecimal(line.form.webField("price")), data.language)
                    OrderLineDraft(line.id, line.form.text("name").orEmpty(), line.form.text("genus"), line.form.text("species"),
                        line.form.text("cultivar"), price, price, line.form.idAt("wishId"), line.plantId, when (line.state) {
                            ParcelState.OwnPlant, ParcelState.NowPlant -> OrderLineIs.Plant
                            ParcelState.MissingPlant -> OrderLineIs.MissingPlant
                            ParcelState.NowCutting -> OrderLineIs.Cutting
                            ParcelState.MissingCutting -> OrderLineIs.MissingCutting
                            ParcelState.DidNotCome -> OrderLineIs.DidNotCome
                            ParcelState.Waiting, ParcelState.WishOnWay -> OrderLineIs.Waiting
                        }, plantPriceAtOpen = if (line.state == ParcelState.OwnPlant || line.state == ParcelState.NowPlant)
                            priceText(line.price, data.language) else null)
                })
            return OpenOrder(draft, draft, parcel.records.orders.single().json, parcel.records.items.map { it.json }, data.language)
        }
        val lines = listOfNotNull(wish?.let { data.openWishes[guid(it)] }?.data?.let {
            OrderLineDraft(newId(), it.text("name").orEmpty(), it.text("genus"), it.text("species"), it.text("cultivar"), wishId = it.idAt("id"))
        })
        val draft = OrderDraft(newId(), true, seller?.let(data.sellerDisplay).orEmpty(), today.toString(), lines = lines)
        return OpenOrder(draft, draft, language = data.language)
    }

    /** An item for a plant that is in the app already. */
    fun plantLine(pick: OrderPlantPick, language: String, id: String): OrderLineDraft {
        val price = priceText(pick.price, language)
        return OrderLineDraft(id, pick.plant.nickname.orEmpty(), pick.plant.genus, pick.plant.species, pick.plant.cultivar, price, price,
            plantId = pick.plant.id, state = OrderLineIs.Plant)
    }

    fun priceText(price: String?, language: String) =
        PurchaseNumbers.show(price, language.substringBefore('-').equals("da", true))

    private fun isNegative(price: JsonElement?) = (price as? JsonPrimitive)?.content?.startsWith('-') == true

    /**
     * Order and line validation plus the web DecimalInput checks: no new ambiguous price or invalid amount is saved.
     */
    fun errors(form: OpenOrder): List<OrderError> = buildList {
        val draft = form.draft
        if (tidySeller(draft.seller) == null) add(OrderError(OrderProblem.NeedsSeller, "seller"))
        val shipping = PurchaseNumbers.read(draft.shipping)
        if (PurchaseNumbers.groupedChange(draft.shipping, form.opened.shipping)) add(OrderError(OrderProblem.GroupedPrice, "shipping"))
        else if (shipping == null) add(OrderError(OrderProblem.NotANumber, "shipping"))
        else if (isNegative(shipping)) add(OrderError(OrderProblem.ShippingNegative, "shipping"))
        if (draft.expectedOn?.let { LocalDate.parse(it) < LocalDate.parse(draft.orderedOn) } == true)
            add(OrderError(OrderProblem.ExpectedBeforeOrdered, "expectedOn"))
        for (line in kept(draft, form.opened)) {
            val price = PurchaseNumbers.read(line.price)
            if (line.state == OrderLineIs.Waiting && !line.hasName) add(OrderError(OrderProblem.NameNeeded, line.id))
            if (PurchaseNumbers.groupedChange(line.price, line.priceWas)) add(OrderError(OrderProblem.GroupedPrice, line.id))
            else if (price == null) add(OrderError(OrderProblem.NotANumber, line.id))
            else if (isNegative(price)) add(OrderError(OrderProblem.PriceNegative, line.id))
        }
    }

    /** A new row nobody typed anything in is not an item. */
    private fun kept(draft: OrderDraft, opened: OrderDraft) = draft.lines.filter { line ->
        line.hasName || line.price.isNotBlank() || line.state != OrderLineIs.Waiting || opened.lines.any { it.id == line.id }
    }

    /**
     * The writes for what the person changed, worked into the records as they are in [rows]. What another device changed
     * since the form opened is kept, and what both changed is asked about with [AskFirst], as is an order that was deleted.
     * Null when the new order was saved and deleted since, so there is nothing to go on with.
     */
    fun save(
        form: OpenOrder, rows: OrderRows, c: WriteContext, role: CollectionRole, answers: EditAnswers = EditAnswers(),
    ): List<RecordWrite>? {
        require(errors(form).isEmpty())
        if (form.draft.isNew) {
            val stored = rows.orders.firstOrNull { it.key.id == form.draft.id } ?: return write(form, rows, c, role, answers)
            if (!stored.live(c)) return null
            // An earlier save of it went through, and the order can have been changed since
        }
        val onto = OrderEdits.onto(form, rows, c, role, answers)
        return onto.back.fold(write(onto.form, onto.rows, c, role, answers)) { writes, base -> base.writes(writes, c) }
    }

    /** [form] was opened from [rows], or is put together with them. */
    private fun write(form: OpenOrder, rows: OrderRows, c: WriteContext, role: CollectionRole, answers: EditAnswers): List<RecordWrite> {
        val draft = pickedPlantPrices(form, rows, c, answers)
        val opened = form.opened
        val stored = rows.orders.firstOrNull { it.key.id == draft.id }

        val sellerWrites = mutableListOf<RecordWrite>()
        val head = buildJsonObject {
            put("id", draft.id)
            if (draft.isNew || draft.orderedOn != opened.orderedOn) put("orderedOn", draft.orderedOn)
            if (draft.isNew || draft.expectedOn != opened.expectedOn) put("expectedOn", draft.expectedOn)
            if (draft.isNew || draft.shipping != opened.shipping) put("shipping", requireNotNull(PurchaseNumbers.read(draft.shipping)))
            if (draft.isNew || draft.notes != opened.notes) put("notes", orderWords(draft.notes))
            if (draft.isNew || tidySeller(draft.seller) != tidySeller(opened.seller)) {
                val choice = sellers(rows, c, role).choose(draft.seller, SellerKind.OnlineShop, stored?.data?.idAt("sellerId"))
                sellerWrites += choice.writes
                put("sellerId", choice.sellerId)
                put("sellerName", choice.source)
            }
        }
        val repriced = mutableSetOf<String>()
        val lines = kept(draft, opened).mapNotNull { line ->
            // A wish can be in the form from the start without having a stored order item yet.
            val was = if (draft.isNew) null else opened.lines.firstOrNull { it.id == line.id }
            val fields = buildJsonObject {
                if (was == null) {
                    put("wishId", line.wishId)
                    put("plantId", line.plantId)
                }
                if (was == null || line.names != was.names) {
                    put("name", line.name.ifEmpty { null }); put("genus", line.genus); put("species", line.species); put("cultivar", line.cultivar)
                }
                if (line.price != line.priceWas) {
                    put("price", requireNotNull(PurchaseNumbers.read(line.price)))
                    repriced += line.id
                } else if (was == null) {
                    // The plant's price can have changed since it was picked
                    val plant = rows.plants.firstOrNull { it.key.id == line.plantId && it.live(c) }
                    put("price", if (plant != null) plant.data.webField("pricePaid") ?: JsonNull else requireNotNull(PurchaseNumbers.read(line.price)))
                }
            }
            if (fields.isEmpty()) null else JsonObject(fields + ("id" to JsonPrimitive(line.id)))
        }
        val writes = OrderWrites.save(head, lines, draft.removed.toSet(), rows, OrderRows(), c, role, repriced, apart = 1.microseconds)
        return sellerWrites + writes.filterNot { it is RecordWrite.Edit && it.edits.all { edit -> edit.path == updatedAt(rows, it) } }
    }

    // A record that gets nothing but a new date would win over what another device changed on it
    private fun updatedAt(rows: OrderRows, edit: RecordWrite.Edit) = listOf(JsonStep.Field(
        (rows.orders + rows.items + rows.plants).first { it.key == edit.key }.data.keys.lastOrNull { it.isWebField("updatedAt") } ?: "updatedAt"))

    // The seller writer expects canonical spellings. Choosing only reads here or creates a new seller.
    private fun sellers(rows: OrderRows, c: WriteContext, role: CollectionRole) = SellerWrites(rows.sellers.map { row ->
        val fields = row.data.project(listOf("id", "name", "createdAt", "updatedAt", "deletedAt", "mergedIntoId"))
        RawRecord.read(c.space, "sellers", JsonObject(row.data + fields).toString())
    }, c, role)

    fun startingChoices(parcel: Parcel) = parcel.lines.filter { it.waiting }.map { ParcelChoice(it.id, it.displayName, it.isBotanical) }
    fun canSave(choices: List<ParcelChoice>) = choices.any { it.ticked || it.missing }

    /**
     * A lost callback is not a reason to run unpack again. Compare every selected row with its
     * stored result; a deterministic link by itself is not a receipt (two devices use the same id).
     * This only reads the already loaded parcel. Unselected rows can legitimately still be waiting.
     */
    fun matchesUnpackReceipt(parcel: Parcel, places: Places, choices: List<ParcelChoice>, day: LocalDate?, place: String?): Boolean {
        val asked = choices.filter { it.ticked || it.missing }
        val lines = parcel.lines.associateBy { it.id }
        return asked.isNotEmpty() && asked.all { draft ->
            val line = lines[draft.itemId] ?: return@all false
            if (!draft.ticked) return@all line.state == ParcelState.DidNotCome
            if (line.state != (if (draft.cutting) ParcelState.NowCutting else ParcelState.NowPlant)) return@all false
            val target = line.arrival ?: return@all false
            val targetDay = if (draft.cutting) "startedOn" else "acquiredOn"
            fun token(key: String) = target[key]?.takeUnless { it == JsonNull }
            fun same(key: String, text: String?) = token(key) == text?.let(::JsonPrimitive)
            if (day != null && (line.arrivedOn != day || !same(targetDay, day.toString()))) return@all false
            val placeToken = token("placeId")
            val placeId = (placeToken as? JsonPrimitive)?.takeIf { it.isString }?.content
            val name = places.nameOf(placeId)
            if (placeToken != null && name == null || !PlaceFormWrites.sameName(name, place)) return@all false
            if (!same("arrivalNote", orderWords(draft.note)) || !same("arrivedIn", draft.rating)) return@all false
            val problems = token("arrivalProblems")
            if (problems != null && problems !is JsonArray) return@all false
            val actualProblems = (problems as? JsonArray).orEmpty()
            if (actualProblems.size != draft.problems.size || actualProblems.toSet() != draft.problems.map(::JsonPrimitive).toSet()) return@all false
            // Tidying an item replaces all four name fields, just as the unpack write does.
            val pick = draft.choice()
            val names = mapOf("name" to pick.name, "genus" to pick.genus, "species" to pick.species, "cultivar" to pick.cultivar)
            val renamed = names.values.any { orderWords(it) != null }
            if (renamed) names.all { (key, value) -> line.form.text(key) == orderWords(value) }
            else line.displayName == draft.name
        }
    }

    /**
     * All of an unpacking as one set of writes: what didn't come, then a new room, then the plants and cuttings. An item that
     * isn't waiting any more is skipped. Null when the order is gone.
     */
    fun unpack(orderId: String, choices: List<ParcelChoice>, arrivedOn: LocalDate, place: String?, records: OrderRecords,
               photos: List<RawRecord>, c: WriteContext, role: CollectionRole): ParcelUnpacked? {
        require(role == CollectionRole.Editor && canSave(choices) && choices.distinctBy { it.itemId }.size == choices.size)
        val rows = records.rows
        if (rows.orders.none { it.key.id == orderId && it.live(c) }) return null
        val waiting = rows.items.filter { row ->
            row.live(c) && row.data.idAt("orderId") == orderId && row.data.idAt("plantId") == null && row.data.idAt("propagationId") == null &&
                row.data.bool("didNotCome") != true
        }.map { it.key.id }.toSet()
        val asked = choices.filter { it.ticked || it.missing }
        val (now, late) = asked.partition { it.itemId in waiting }

        val writes = mutableListOf<RecordWrite>()
        for (row in now.filter { !it.ticked }) writes += OrderWrites.setDidNotCome(row.itemId, true, rows, c, role)
        val picked = now.filter { it.ticked }
        if (picked.isEmpty()) return ParcelUnpacked(UnpackResult(emptyList(), emptyList(), writes), late.size)
        val room = PlaceFormWrites.placeId(place, null, OrderPageLoader.places(records.places, c), role, c)
        val unpacked = OrderUnpackWrites.unpack(orderId, arrivedOn, room.id, picked.map { it.choice() }, rows, records.propagations, photos, c, role)
        return ParcelUnpacked(unpacked.copy(writes = writes + room.writes + unpacked.writes), late.size)
    }
}
