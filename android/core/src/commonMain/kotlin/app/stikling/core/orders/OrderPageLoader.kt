package app.stikling.core.orders

import app.stikling.core.measurements.*
import app.stikling.core.care.enumCode
import app.stikling.core.names.NameInUse
import app.stikling.core.names.PlantNames
import app.stikling.core.fields.FieldNames
import app.stikling.core.model.*
import app.stikling.core.rooms.Room
import app.stikling.core.sellers.storedSellerNameId
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.*
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*
import kotlin.time.Instant

enum class ParcelState { Waiting, WishOnWay, OwnPlant, NowPlant, MissingPlant, NowCutting, MissingCutting, DidNotCome }

data class OrderPageLine(
    val id: String, val state: ParcelState, val plantId: String?, val propagationId: String?,
    val arrivedOn: LocalDate?, val price: String?, val form: JsonObject, val displayName: String?,
    /** The linked, live plant or cutting's arrival fields, from the same collection read. */
    internal val arrival: JsonObject? = null,
) {
    val waiting get() = state == ParcelState.Waiting || state == ParcelState.WishOnWay
    /** One that didn't come shows its price, which counts for nothing. */
    val counts get() = form.bool("didNotCome") != true
    val isBotanical get() = PlantNames.genus(form.text("genus")) != null
}

data class Parcel(
    val id: String, val form: JsonObject, val sellerId: String?, val sellerName: String?,
    val orderedOn: LocalDate, val expectedOn: LocalDate?, val shipping: String?, val created: Instant,
    val lines: List<OrderPageLine>,
    /** The order and its lines as they are stored, which the form keeps to know what the person saw. */
    internal val records: OrderRows,
) {
    val onWay = lines.any { it.waiting }
    val notes get() = form.text("notes")?.takeIf { orderWords(it) != null }
    val arrivedOn = if (onWay) null else lines.mapNotNull { it.arrivedOn }.maxOrNull()
    val came = lines.count { it.plantId != null || it.propagationId != null }
    private val counted = lines.filter { it.counts }
    val itemsTotal = counted.fold("0") { sum, i -> OrderPageAmounts.add(sum, i.price ?: "0") }
    val total = OrderPageAmounts.add(itemsTotal, shipping ?: "0")
    val shippingEach = shipping?.takeIf { !it.startsWith('-') && it != "0" && counted.isNotEmpty() }?.let { OrderPageAmounts.share(it, counted.size) }
    val showTotals = itemsTotal != "0" && !itemsTotal.startsWith('-') || shippingEach != null || shipping != null && shipping != "0" && !shipping.startsWith('-')
}

data class OrderPlantPick(val plant: Plant, val name: String, val price: String?)

class OrderPageData internal constructor(
    val onWay: List<Parcel>, val arrived: List<Parcel>, val sellerNames: List<String>,
    val plantChoices: List<OrderPlantPick>, val rooms: List<Room>, val places: Places,
    internal val sellerDisplay: (String) -> String?, internal val openWishes: Map<String, RawRecord>,
    val canEdit: Boolean, val language: String,
    /** The names in the collection, which are suggested first. */
    val names: List<NameInUse>,
    private val plantNames: Map<String, String>,
) {
    fun parcel(id: String) = (onWay + arrived).find { it.id == guid(id) }
    fun choices(lines: List<OrderLineDraft>) = plantChoices.filter { p -> lines.none { it.plantId == p.plant.id } }
    fun plantName(id: String?) = plantNames[id]
    fun mayUnpack(parcel: Parcel) = canEdit && parcel.onWay
}

private val placeFields = listOf("id","name","roomId","mergedIntoId","deletedAt","createdAt","leftOn")
private val arrivalFields = listOf("acquiredOn", "startedOn", "placeId", "arrivalNote", "arrivedIn", "arrivalProblems")
private val headFields = listOf("id", "sellerId", "sellerName", "orderedOn", "expectedOn", "shipping", "notes")
private val lineFields = listOf("id", "orderId", "name", "genus", "species", "cultivar", "price", "wishId", "plantId", "propagationId", "arrivedOn", "didNotCome")
internal fun JsonObject.project(keys: List<String>) = JsonObject(keys.mapNotNull { k -> webField(k)?.let { k to it } }.toMap())
internal fun orderWords(s: String?) = s?.let(DotNetText::trim)?.ifEmpty { null }
internal fun tidySeller(s: String?) = orderWords(s)?.let { text -> buildString {
    for(c in text) if (!DotNetText.isWhiteSpace(c)) append(c) else if (isNotEmpty() && last() != ' ') append(' ')
} }
private fun title(d: JsonObject): String? =
    PlantNames.botanical(d.text("genus"), d.text("species"), d.text("cultivar")) ?: orderWords(d.text("name"))

/** Everything an order's pages read and write, as it is stored. */
class OrderRecords(val rows: OrderRows, val propagations: List<RawRecord>, val places: List<RawRecord>)

/** Read the records needed by the list, form, detail and unpack sheet once per collection load. */
class OrderPageLoader(private val store: RecordStore, private val context: WriteContext) {
    suspend fun records(): OrderRecords {
        suspend fun list(kind: String) = store.list(context.space, kind)
        return OrderRecords(OrderRows(list("orders"), list("orderItems"), list("plants"), list("wishes"), list("sellers")),
            list("propagations"), list("places"))
    }

    suspend fun load(role: CollectionRole, language: String): OrderPageData = read(records(), context, role, language)

    companion object {
        internal fun places(rows: List<RawRecord>, c: WriteContext) = RecordReader(c.zone).let { reader ->
            Places(rows.scoped(c, "places").mapNotNull { reader.decode<Place>(it.data.project(placeFields), keepMerges = true) })
        }

        fun read(records: OrderRecords, c: WriteContext, role: CollectionRole, language: String): OrderPageData {
            val rows = records.rows
            require(c.space.owner == RecordOwner.Collection)
            val reader = RecordReader(c.zone)
            fun live(list: List<RawRecord>, kind: String) = list.scoped(c, kind).filter { it.live(c) }
            val plants = live(rows.plants, "plants").associateBy { it.key.id }
            val batches = live(records.propagations, "propagations").associateBy { it.key.id }
            val sellers = rows.sellers.scoped(c, "sellers").associateBy { it.key.id }
            val links = MergeTargets(sellers.values.map {
                val createdAt = it.data.instant("createdAt", c)
                MergeLink(it.key.id, createdAt, !it.live(c), it.data.idAt("mergedIntoId"), isInferredByCreatedAt(createdAt))
            })
            val sortedSellers = authoredFirstByCreatedAt(sellers.values.filter { it.live(c) },
                { it.data.instant("createdAt", c) }, { it.key.id })
            val activeStatus = plants.mapValues { (_, row) -> row.data.enumCode<PlantStatus>("status", nullable = false) ?: 0 }
            val plantModels = plants.values.map { row ->
                val data = row.data.project(listOf("id","nickname","genus","species","cultivar","nameQualifier","nameNote","status","livesElsewhere","pottedWithPlantId","placeId"))
                // An unknown numeric status does not mean Active. Keep it out of the picker
                // without telling the screen that the plant died or changing its stored status.
                requireNotNull(reader.decode<Plant>(JsonObject(data - "status")))
            }
            val plantChoices = plantModels.filter { it.inCollection && activeStatus[it.id] == PlantStatus.Active.ordinal }.map { OrderPlantPick(it, it.displayName(language),
                storedDecimal(plants.getValue(it.id).data.webField("pricePaid"))) }.sortedBy { it.name.sortName(language) }
            val places = places(records.places, c)
            val rooms = Room.list(places, plantModels, batches.values.map { Propagation(it.key.id, placeId = it.data.idAt("placeId")) }, language)
            val grouped = live(rows.items, "orderItems").groupBy { it.data.idAt("orderId") }
            val views = live(rows.orders,"orders").map { row ->
                val d = row.data
                val fallback = tidySeller(d.text("sellerName"))
                val id = d.idAt("sellerId")
                val sellerId = if (id != null || fallback == null) links.find(id) else sortedSellers.firstOrNull {
                    tidySeller(it.data.text("name"))?.let(DotNetText::ignoreCaseKey) == DotNetText.ignoreCaseKey(fallback)
                }?.key?.id ?: links.find(storedSellerNameId(fallback))
                val lines = grouped[row.key.id].orEmpty().sortedWith(compareBy({ it.data.instant("createdAt", c) }, { it.key.id })).map { line ->
                    val f = line.data
                    val plant = f.idAt("plantId"); val cutting = f.idAt("propagationId")
                    require(f.webField("didNotCome") != JsonNull)
                    val state = when {
                        plant != null && plant !in plants -> ParcelState.MissingPlant
                        plant != null && f.text("arrivedOn") == null -> ParcelState.OwnPlant
                        plant != null -> ParcelState.NowPlant
                        cutting != null && cutting !in batches -> ParcelState.MissingCutting
                        cutting != null -> ParcelState.NowCutting
                        f.bool("didNotCome") == true -> ParcelState.DidNotCome
                        f.idAt("wishId") != null -> ParcelState.WishOnWay
                        else -> ParcelState.Waiting
                    }
                    val price = storedDecimal(if (plant in plants) plants.getValue(plant!!).data.webField("pricePaid") else f.webField("price"))
                    val form = f.project(lineFields).let { if (plant != null && price != null)
                        JsonObject(it + ("price" to wireJson.parseToJsonElement(price))) else it }
                    val arrival = when (state) {
                        ParcelState.NowPlant -> plants[plant]?.data
                        ParcelState.NowCutting -> batches[cutting]?.data
                        else -> null
                    }?.project(arrivalFields)
                    OrderPageLine(line.key.id, state, plant, cutting, f.text("arrivedOn")?.let(LocalDate::parse), price, form, title(f), arrival)
                }
                val shown = sellers[sellerId]?.data?.text("name")
                    ?: links.deletedEnd(id)?.let { tidySeller(sellers[it]?.data?.text("name")) } ?: fallback
                Parcel(row.key.id, d.project(headFields), sellerId, shown,
                    d.text("orderedOn")?.let(LocalDate::parse) ?: MIN_DAY, d.text("expectedOn")?.let(LocalDate::parse),
                    storedDecimal(d.webField("shipping")), d.instant("createdAt", c), lines,
                    OrderRows(orders = listOf(row), items = grouped[row.key.id].orEmpty()))
            }.sortedWith(compareByDescending<Parcel> { it.orderedOn }.thenByDescending { it.created }.thenBy { it.id })
            val (waiting, arrived) = views.partition { it.onWay || it.lines.isEmpty() }
            val wishes = live(rows.wishes, "wishes").filter { it.data.text("gotOn") == null }.associateBy { it.key.id }
            return OrderPageData(waiting.sortedWith(compareBy({ it.expectedOn == null }, { it.expectedOn }, { it.orderedOn })),
                arrived.sortedWith(compareByDescending<Parcel> { it.arrivedOn }.thenByDescending { it.orderedOn }),
                FieldNames(language.substringBefore('-').equals("da",true)).sorted(sortedSellers.map { it.data.text("name").orEmpty() }),
                plantChoices, rooms, places, { sellers[links.find(guid(it))]?.data?.text("name") }, wishes,
                role == CollectionRole.Editor, language,
                (plants.values + batches.values).map { NameInUse(it.data.text("genus"), it.data.text("species"), it.data.text("cultivar")) },
                plantModels.associate { it.id to it.displayName(language) })
        }
    }
}
