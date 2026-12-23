package app.stikling.core.orders

import app.stikling.core.measurements.*
import app.stikling.core.care.enumCode
import app.stikling.core.fields.FieldNames
import app.stikling.core.model.*
import app.stikling.core.rooms.Room
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.*
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*
import kotlin.time.Instant

private enum class AttachmentSubject { Plant, Propagation, Order }

enum class ParcelState { Waiting, WishOnWay, OwnPlant, NowPlant, MissingPlant, NowCutting, MissingCutting, DidNotCome }

data class OrderPageLine(
    val id: String, val state: ParcelState, val plantId: String?, val propagationId: String?,
    val arrivedOn: LocalDate?, val price: String?, val form: JsonObject, val displayName: String?,
) {
    val waiting get() = state == ParcelState.Waiting || state == ParcelState.WishOnWay
    val canEditName get() = waiting
    val canEditPrice get() = form.bool("didNotCome") != true
}

data class Parcel(
    val id: String, val form: JsonObject, val sellerId: String?, val sellerName: String?,
    val orderedOn: LocalDate, val expectedOn: LocalDate?, val shipping: String?, val created: Instant,
    val lines: List<OrderPageLine>, val files: List<RawRecord>,
) {
    val onWay = lines.any { it.waiting }
    val arrivedOn = if (onWay) null else lines.mapNotNull { it.arrivedOn }.maxOrNull()
    val came = lines.count { it.plantId != null || it.propagationId != null }
    private val counted = lines.filter { it.canEditPrice }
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
    val canEdit: Boolean, private val language: String,
) {
    fun parcel(id: String) = (onWay + arrived).find { it.id == guid(id) }
    fun choices(lines: List<JsonObject>) = plantChoices.filter { p -> lines.none { it.idAt("plantId") == p.plant.id } }
    fun mayAddFile(parcel: Parcel) = canEdit && parcel.files.size < FileRules.MAX_FILES_PER_RECORD
    fun mayOfferNewSeller(typed: String?): Boolean {
        val wanted = tidySeller(typed)?.let(DotNetText::ignoreCaseKey) ?: return false
        return sellerNames.none { tidySeller(it)?.let(DotNetText::ignoreCaseKey) == wanted }
    }

    /** The picker keeps duplicate sellers. Its substring search is linguistic, not an id lookup. */
    fun matchingSellers(input: String?): List<String> {
        val typed = tidySeller(input) ?: return sellerNames.take(8)
        val ordinal = DotNetText.ignoreCaseKey(typed)
        val names = FieldNames(language.substringBefore('-').equals("da", true))
        return sellerNames.asSequence().filter { candidate ->
            tidySeller(candidate)?.let(DotNetText::ignoreCaseKey) != ordinal &&
                candidate.indices.any { start ->
                    (start + 1..candidate.length).any { end -> names.equal(candidate.substring(start,end), typed) }
                }
        }.take(8).toList()
    }

    fun mayUnpack(parcel: Parcel) = canEdit && parcel.onWay
}

private val headFields = listOf("id", "sellerId", "sellerName", "orderedOn", "expectedOn", "shipping", "notes")
private val lineFields = listOf("id", "orderId", "name", "genus", "species", "cultivar", "price", "wishId", "plantId", "propagationId", "arrivedOn", "didNotCome")
internal fun JsonObject.project(keys: List<String>) = JsonObject(keys.mapNotNull { k -> webField(k)?.let { k to it } }.toMap())
internal fun orderWords(s: String?) = s?.let(DotNetText::trim)?.ifEmpty { null }
internal fun tidySeller(s: String?) = orderWords(s)?.let { text -> buildString {
    for(c in text) if (!DotNetText.isWhiteSpace(c)) append(c) else if (isNotEmpty() && last() != ' ') append(' ')
} }
private fun title(d: JsonObject): String? {
    val genus = orderWords(d.text("genus"))?.let { it.first().uppercaseChar() + it.drop(1).lowercase() }
    val species = orderWords(d.text("species"))?.lowercase()
    val cultivar = orderWords(d.text("cultivar"))?.trim('\'', '"')?.ifEmpty { null }?.let { "'$it'" }
    return listOfNotNull(genus, species, cultivar).joinToString(" ").ifEmpty { orderWords(d.text("name")) }
}

/** Read the records needed by the list, form, detail and unpack sheet once per collection load. */
class OrderPageLoader(private val store: RecordStore, private val context: WriteContext) {
    suspend fun load(role: CollectionRole, language: String): OrderPageData {
        suspend fun list(kind: String) = store.list(context.space, kind)
        return read(OrderRows(list("orders"), list("orderItems"), list("plants"), list("wishes"), list("sellers")),
            list("propagations"), list("places"), list("files"), context, role, language)
    }

    companion object {
        fun read(rows: OrderRows, propagations: List<RawRecord>, locations: List<RawRecord>, files: List<RawRecord>,
                 c: WriteContext, role: CollectionRole, language: String): OrderPageData {
            require(c.space.owner == RecordOwner.Collection)
            val reader = RecordReader(c.zone)
            fun live(list: List<RawRecord>, kind: String) = list.scoped(c, kind).filter { it.live(c) }
            val plants = live(rows.plants, "plants").associateBy { it.key.id }
            val batches = live(propagations, "propagations").associateBy { it.key.id }
            val sellers = rows.sellers.scoped(c, "sellers").associateBy { it.key.id }
            val links = MergeTargets(sellers.values.map { MergeLink(it.key.id, it.data.instant("createdAt", c), !it.live(c), it.data.idAt("mergedIntoId")) })
            val sortedSellers = sellers.values.filter { it.live(c) }.sortedWith(compareBy({ it.data.instant("createdAt", c) }, { it.key.id }))
            val activeStatus = plants.mapValues { (_, row) -> row.data.enumCode<PlantStatus>("status", nullable = false) ?: 0 }
            val plantModels = plants.values.map { row ->
                val data = row.data.project(listOf("id","nickname","genus","species","cultivar","nameQualifier","nameNote","status","livesElsewhere","pottedWithPlantId","placeId"))
                // An unknown numeric status does not mean Active. Keep it out of the picker
                // without telling the screen that the plant died or changing its stored status.
                requireNotNull(reader.decode<Plant>(JsonObject(data - "status")))
            }
            val plantChoices = plantModels.filter { it.inCollection && activeStatus[it.id] == PlantStatus.Active.ordinal }.map { OrderPlantPick(it, it.displayName(language),
                storedDecimal(plants.getValue(it.id).data.webField("pricePaid"))) }.sortedBy { it.name.sortName(language) }
            val places = Places(locations.scoped(c, "places").mapNotNull { reader.decode<Place>(it.data.project(listOf("id","name","roomId","mergedIntoId","deletedAt","createdAt","leftOn")), keepMerges = true) })
            val rooms = Room.list(places, plantModels, batches.values.map { Propagation(it.key.id, placeId = it.data.idAt("placeId")) }, language)
            val grouped = live(rows.items, "orderItems").groupBy { it.data.idAt("orderId") }
            val attachments = live(files,"files").filter {
                it.data.enumCode<AttachmentSubject>("subjectType", nullable = false) == AttachmentSubject.Order.ordinal
            }.groupBy { it.data.idAt("subjectId") }
            val views = live(rows.orders,"orders").map { row ->
                val d = row.data
                val fallback = tidySeller(d.text("sellerName"))
                val id = d.idAt("sellerId")
                val sellerId = if (id != null || fallback == null) links.find(id) else sortedSellers.firstOrNull {
                    tidySeller(it.data.text("name"))?.let(DotNetText::ignoreCaseKey) == DotNetText.ignoreCaseKey(fallback)
                }?.key?.id ?: links.find(sellerId(fallback))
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
                    OrderPageLine(line.key.id, state, plant, cutting, f.text("arrivedOn")?.let(LocalDate::parse), price, form, title(f))
                }
                val attached = attachments[row.key.id].orEmpty().sortedWith(compareByDescending<RawRecord> { it.data.instant("addedAt", c) }
                    .thenBy { it.data.text("name").orEmpty().sortName(language) })
                Parcel(row.key.id, d.project(headFields), sellerId, sellers[sellerId]?.data?.text("name") ?: fallback,
                    d.text("orderedOn")?.let(LocalDate::parse) ?: MIN_DAY, d.text("expectedOn")?.let(LocalDate::parse),
                    storedDecimal(d.webField("shipping")), d.instant("createdAt", c), lines, attached)
            }.sortedWith(compareByDescending<Parcel> { it.orderedOn }.thenByDescending { it.created }.thenBy { it.id })
            val (waiting, arrived) = views.partition { it.onWay || it.lines.isEmpty() }
            val wishes = live(rows.wishes, "wishes").filter { it.data.text("gotOn") == null }.associateBy { it.key.id }
            return OrderPageData(waiting.sortedWith(compareBy({ it.expectedOn == null }, { it.expectedOn }, { it.orderedOn })),
                arrived.sortedWith(compareByDescending<Parcel> { it.arrivedOn }.thenByDescending { it.orderedOn }),
                FieldNames(language.substringBefore('-').equals("da",true)).sorted(sortedSellers.map { it.data.text("name").orEmpty() }),
                plantChoices, rooms, places, { sellers[links.find(guid(it))]?.data?.text("name") }, wishes,
                role == CollectionRole.Editor, language)
        }
    }
}
