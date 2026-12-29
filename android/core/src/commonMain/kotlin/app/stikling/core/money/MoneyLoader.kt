package app.stikling.core.money

import app.stikling.core.today.sortName
import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.names.PlantNames
import app.stikling.core.plantform.looseStart
import app.stikling.core.stock.*
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.webField
import app.stikling.core.sync.MergeLink
import app.stikling.core.sync.MergeTargets
import app.stikling.core.sync.authoredFirstByCreatedAt
import app.stikling.core.sync.guid
import app.stikling.core.sync.isInferredByCreatedAt
import app.stikling.core.today.TodayStrings
import app.stikling.core.today.day
import app.stikling.core.today.sellerId
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

/** Use the same localized and unit-aware pot display name as the stock page. */
class MoneyLoader(private val store: RecordStore, private val space: RecordSpace, private val zone: TimeZone,
    private val language: String, private val potName: (RawRecord) -> String) {

    suspend fun load(today: LocalDate): MoneyPage {
        require(space.owner == RecordOwner.Collection)
        val rows = kinds.associateWith { store.list(space, it) }
        return read(rows, today, zone, language, potName)
    }

    companion object {
        internal val kinds = listOf("plants","orders","orderItems","supplyEntries","shoppingItems","timeline",
            "propagations","promises","sellers","supplies","products","pots","crosses","seedLots","pollen")

        internal fun read(records: Map<String,List<RawRecord>>, today: LocalDate, zone: TimeZone,
            language: String, potName: (RawRecord) -> String): MoneyPage {
            // The web reader rejects explicit null for these non-nullable value fields,
            // even in records that wouldn't add a line. An omitted field keeps its default.
            for (kind in kinds) for (raw in records[kind].orEmpty()) {
                val nonNullable = when (kind) {
                    "plants" -> listOf("livesElsewhere", "status")
                    "orders" -> listOf("orderedOn")
                    "orderItems" -> listOf("didNotCome")
                    "supplyEntries" -> listOf("at")
                    "timeline" -> listOf("subjectType", "occurredAt")
                    "promises" -> listOf("madeOn")
                    else -> emptyList()
                }
                for (field in nonNullable + listOf("createdAt", "updatedAt")) {
                    require(raw.data.webField(field) != JsonNull) { "Unreadable $field" }
                }
            }
            fun live(kind: String) = records[kind].orEmpty().filter { it.liveOnShelf() }
            fun byId(kind: String) = live(kind).associateBy { it.key.id }
            val da = language.substringBefore('-').equals("da",true)
            fun JsonObject.botanical() = PlantNames.botanical(text("genus"), text("species"), text("cultivar"))
            fun name(raw: RawRecord, cutting: Boolean): String {
                val d = raw.data
                clean(d.text("nickname"))?.let { return it }
                val q = d.enumOrNull<NameQualifier>("nameQualifier")
                val g = PlantNames.genus(d.text("genus")); val s = PlantNames.species(d.text("species"))
                    .takeUnless { q == NameQualifier.Sp || q == NameQualifier.Unknown }
                val label = listOfNotNull(g, when {
                    q == NameQualifier.Cf && s != null -> "cf."
                    q == NameQualifier.Aff && s != null -> "aff."
                    q == NameQualifier.Sp && g != null -> "sp."
                    else -> null
                }, s, PlantNames.cultivar(d.text("cultivar"))?.let { "'$it'" }, clean(d.text("nameNote"))).joinToString(" ")
                return label.ifEmpty { TodayStrings.format(language, when {
                    q == NameQualifier.Unknown -> "Plants.NameUnknown"
                    cutting -> "UnnamedPropagation"
                    else -> "NameNone"
                }) }
            }

            val plants = byId("plants"); val cuttings = byId("propagations"); val orders = byId("orders")
            val lots = byId("seedLots"); val pollen = byId("pollen"); val crosses = byId("crosses")
            val supplies = byId("supplies"); val products = byId("products"); val pots = byId("pots")
            val sellers = records["sellers"].orEmpty()
            val sellerRows = sellers.associateBy { it.key.id }
            val links = MergeTargets(sellers.map {
                val createdAt = it.time("createdAt",zone)
                MergeLink(it.key.id, createdAt, !it.liveOnShelf(), it.data.idAt("mergedIntoId"), isInferredByCreatedAt(createdAt))
            })
            // Match SellerName.Clean (char.IsWhiteSpace, including NEL).
            fun sellerClean(s: String?) = clean(s)?.map { if (DotNetText.isWhiteSpace(it)) ' ' else it }
                ?.joinToString("")?.split(' ')?.filter(String::isNotEmpty)?.joinToString(" ")
            fun sellerKey(s: String?) = sellerClean(s)?.let(DotNetText::ignoreCaseKey)
            val named = authoredFirstByCreatedAt(sellers.filter { it.liveOnShelf() },
                { it.time("createdAt", zone) }, { it.key.id })
                .groupBy { sellerKey(it.data.text("name")) }
            // The web's SellerList.ShownName: the seller the id or the name leads to, else the deleted one the id
            // points at under its last name, else the name kept on the order
            fun seller(d: JsonObject): String? {
                val id = d.idAt("sellerId")
                val kept = sellerClean(d.text("sellerName"))
                val found = if (id != null) sellerRows[links.find(id)] else kept?.let {
                    named[DotNetText.ignoreCaseKey(it)]?.firstOrNull() ?: sellerRows[links.find(sellerId(it))]
                }
                if (found != null) return found.data.text("name").orEmpty()
                return sellerClean(sellerRows[links.deletedEnd(id)]?.data?.text("name")) ?: kept
            }
            fun parent(id: String?, typed: String?) = plants[id]?.let { name(it,false) } ?: clean(typed)
                ?: TodayStrings.format(language,"ParentGone")
            fun lot(d: JsonObject): String {
                d.botanical()?.let { return it }
                val cross = crosses[d.idAt("crossId")]?.data ?: return clean(d.text("source")) ?: TodayStrings.format(language,"LotUnnamed")
                clean(cross.text("name"))?.let { return it }
                val pod = cross.idAt("podParentPlantId"); val other = cross.idAt("pollenParentPlantId")
                val a = clean(cross.text("podParentName")); val b = clean(cross.text("pollenParentName"))
                val from = parent(pod,a)
                val self = if (pod != null) pod == other else other == null && a != null && b != null && a.sortName(language).compareTo(b.sortName(language)) == 0
                return if (!self) "$from × ${parent(other,b)}" else TodayStrings.format(language,"TitleSelf",from)
            }

            val lines = mutableListOf<MoneyLine>()
            val history = live("timeline")
            fun type(d: JsonObject) = d.strictEnum<SubjectType>("subjectType", SubjectType.Plant)
            val soldAt = history.filter { type(it.data) == SubjectType.Plant && it.data.text("text").orEmpty().split('\n').any { line ->
                line.startsWith("Status: Sold") || da && line.startsWith("Status: Solgt")
            } }.groupBy { it.data.idAt("subjectId") }.mapValues { (_,items) -> items.maxOf { it.time("occurredAt",zone) } }
            for ((id,row) in plants) {
                val d = row.data
                if (d.bool("livesElsewhere") != true) d.price("pricePaid")?.let {
                    val date = d.text("acquiredOn")?.let { requireNotNull(looseStart(DotNetText.trim(it))) } ?: row.time("createdAt",zone).day(zone)
                    lines += MoneyLine(date,name(row,false),it,MoneyPart.Plants,MoneyLink.Plant,id)
                }
                if (d.strictEnum("status",PlantStatus.Active) == PlantStatus.Sold) d.price("soldPrice")?.let {
                    val date = d.text("statusSince")?.let(LocalDate::parse) ?: soldAt[id]?.day(zone)
                        ?: minOf(row.time("updatedAt", zone).day(zone), today)
                    lines += MoneyLine(date,name(row,false),it,MoneyPart.BroughtIn,MoneyLink.Plant,id)
                }
            }
            for (row in live("orderItems")) {
                val d=row.data; val order=orders[d.idAt("orderId")] ?: continue
                if (d.idAt("plantId") != null || d.bool("didNotCome") == true) continue
                val amount=d.price("price") ?: continue
                lines += MoneyLine(order.data.date("orderedOn"), d.botanical() ?: clean(d.text("name")) ?: TodayStrings.format(language,"OrderItemUnnamed"),
                    amount,MoneyPart.Plants,MoneyLink.Order,order.key.id)
            }
            for ((id,row) in orders) row.data.price("shipping")?.let {
                lines += MoneyLine(row.data.date("orderedOn"),seller(row.data),it,MoneyPart.Shipping,MoneyLink.Order,id)
            }
            for (row in live("supplyEntries")) {
                val d=row.data
                if (d.enumOrNull<StockMark>("kind") != StockMark.Bought) continue
                val amount=d.price("price") ?: continue
                val id=d.idAt("supplyId") ?: EMPTY
                val supply=supplies[id]?.data
                val label=supply?.let { clean(products[it.idAt("productId")]?.data?.text("name")) ?: DotNetText.trim(it.text("name").orEmpty()) }
                lines += MoneyLine(row.time("at",zone).day(zone),label,amount,MoneyPart.Supplies,MoneyLink.Supply,id)
            }
            for (row in live("shoppingItems")) {
                val d=row.data
                if (d.text("boughtAt")==null) continue
                val amount=d.price("price") ?: continue
                lines += MoneyLine(row.time("boughtAt",zone).day(zone),pots[d.idAt("potId")]?.let(potName) ?: (if (d.webField("text")==null) "" else d.text("text")),amount,MoneyPart.Other,MoneyLink.ShoppingList,null)
            }
            for (row in history) {
                val d=row.data
                if (type(d)!=SubjectType.Propagation || d.enumOrNull<TimelineEvent>("event")!=TimelineEvent.GaveAway) continue
                val amount=d.price("price") ?: continue
                val cutting=cuttings[d.idAt("subjectId")] ?: continue
                lines += MoneyLine(row.time("occurredAt",zone).day(zone),name(cutting,true),amount,MoneyPart.BroughtIn,MoneyLink.Propagation,cutting.key.id)
            }
            for (row in live("promises")) {
                val d=row.data
                if (d.enumOrNull<PromiseState>("state")!=PromiseState.Sold) continue
                val link=when(d.enumOrNull<PromiseOf>("of")) {
                    PromiseOf.SeedLot -> MoneyLink.SeedLot
                    PromiseOf.Pollen -> MoneyLink.Pollen
                    else -> continue
                }
                val amount=d.price("price") ?: continue
                val id=d.idAt("subjectId") ?: EMPTY
                val title = if (link==MoneyLink.SeedLot) lots[id]?.data?.let(::lot)
                    else pollen[id]?.data?.let { parent(it.idAt("fromPlantId"),it.text("fromName")) }
                lines += MoneyLine(d.text("stateSince")?.let(LocalDate::parse) ?: d.date("madeOn"),title,amount,MoneyPart.BroughtIn,link,id)
            }
            val order=compareByDescending<MoneyLine> { it.date }.thenComparator { a,b -> compareDecimal(b.amount,a.amount) }
                .thenBy { it.name?.sortName(language) }.thenBy { it.linkId }
            val years=lines.groupBy { it.date.year }.entries.sortedByDescending { it.key }.map { MoneyYear(it.key,it.value.sortedWith(order)) }
            return MoneyPage(years,today)
        }
    }
}

private fun clean(text: String?) = text?.let(DotNetText::trim)?.ifEmpty { null }
private fun JsonObject.date(field: String) = text(field)?.let(LocalDate::parse) ?: LocalDate(1,1,1)
private fun JsonObject.price(field: String) = storedDecimal(webField(field))?.takeUnless { it=="0" || it.startsWith('-') }
private inline fun <reified E:Enum<E>> JsonObject.strictEnum(field:String, default:E): E? {
    val raw = webField(field) ?: return default
    val p = raw as? JsonPrimitive ?: error("Unreadable $field")
    val parsed = DotNetEnum.parse(p.content, enumValues<E>().asList(), ignoreCase=true)
    require(parsed!=null || p.content.toIntOrNull()!=null) { "Unreadable $field" }
    return parsed
}
