package app.stikling.core.sellers

import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.plantform.ArrivalName
import app.stikling.core.plantform.ArrivalProblemName
import app.stikling.core.storage.*
import app.stikling.core.stock.storedDecimal
import app.stikling.core.sync.*
import app.stikling.core.today.*
import kotlinx.datetime.*
import kotlinx.serialization.json.*

data class SellerEntry(val seller: Seller, val kind: SellerKind, val notes: String?, val plantCount: Int, val batchCount: Int)
data class SellerThing(val id: String, val name: String, val status: String?, val inCollection: Boolean,
    val rating: String?, val problems: List<String>, val price: String?, val acquired: LocalDate?,
    val livesElsewhere: Boolean, val livesWith: String?, val pottedWith: String?) {
    /** Exposes the status note even when the plant still has Active as its stored status. */
    val statusNote: String? get() = when {
        status == null || inCollection -> null
        livesElsewhere -> if (livesWith == null) "StatusNotYours" else "StatusLivesWith"
        status == "Active" && pottedWith != null -> "StatusPottedWithOther"
        status.toIntOrNull() != null -> status
        else -> "Status$status"
    }
    val poorArrival get() = rating == "Poor"
}
data class SellerDetailData(val entry: SellerEntry, val plants: List<SellerThing>, val batches: List<SellerThing>,
    val pestCases: Int, val plantsWithPests: Int, val problems: Map<String, Int>, val orders: List<OrderView>,
    val mergeChoices: List<SellerEntry>, val editable: Boolean) {
    val stillHere get() = plants.count { it.inCollection }
    val died get() = plants.count { it.status == "Died" }
    val givenAway get() = plants.count { it.status == "GivenAway" }
    val sold get() = plants.count { it.status == "Sold" }
    val ratings = (plants+batches).mapNotNull { it.rating }.groupingBy { it }.eachCount()
    val paidCount = plants.count { it.price != null }
    /** Invariant numbers ready for 0.## display; substitute a decimal comma for Danish. */
    val paid = sellerMoney(plants.mapNotNull { it.price })
    val kindChoices get() = SellerKind.entries
    fun save(writer: SellerWrites, name: String?, kind: SellerKind, notes: String?, plants: List<RawRecord>, batches: List<RawRecord>): List<RecordWrite> {
        require(editable)
        return writer.update(entry.seller.id, name, kind, notes, plants, batches)
    }
    fun merge(writer: SellerWrites, target: String, plants: List<RawRecord>, batches: List<RawRecord>): List<RecordWrite> {
        require(editable && mergeChoices.any { it.seller.id == guid(target) })
        return writer.merge(entry.seller.id,target,plants,batches)
    }
    fun delete(writer: SellerWrites, confirmedId: String?, plants: List<RawRecord>, batches: List<RawRecord>): List<RecordWrite> {
        require(editable && guid(confirmedId) == entry.seller.id)
        return writer.delete(entry.seller.id,plants,batches)
    }
}

data class SellerPages(val list: List<SellerEntry>, val redirect: String?, val detail: SellerDetailData?)

object SellerPageLoader {
    private val kinds = listOf("sellers","plants","propagations","pestCases","orders","orderItems")
    private val problems = ArrivalProblemName.entries.map { it.name }
    private fun norm(d: JsonObject, names: String): JsonObject {
        val fields = ("id createdAt deletedAt updatedAt "+names).split(" ")
        return JsonObject(d.entries.associate { (k,v) -> (fields.firstOrNull { it.equals(k,true) } ?: k) to v })
    }
    private fun <T : Enum<T>> tolerant(value: JsonElement?, options: List<T>): T? =
        (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { DotNetEnum.parse(it,options) }

    suspend fun load(store: RecordStore, space: RecordSpace, zone: TimeZone, language: String, role: CollectionRole, sellerId: String? = null): SellerPages {
        val readKinds = if (sellerId == null) kinds.take(3) else kinds
        return read(readKinds.associateWith { key -> store.list(space,key).map { it.data } },zone,language,role,sellerId)
    }

    fun read(rows: Map<String,List<JsonObject>>,zone: TimeZone, language: String, role: CollectionRole, sellerId: String? = null): SellerPages {
        val reader = RecordReader(zone)
        val all = rows["sellers"].orEmpty().associate { source ->
            val d = norm(source,"mergedIntoId name kind notes")
            val id = requireNotNull(d.idAt("id"))
            fun stamp(key: String) = d.text(key)?.let { requireNotNull(timestamp(it,zone)) }
            val s = Seller(id,d.text("name").orEmpty(),d.idAt("mergedIntoId"),stamp("createdAt") ?: MIN_INSTANT, deletedAt=stamp("deletedAt"))
            val kind = if (!d.containsKey("kind")) SellerKind.Shop else tolerant(d["kind"],SellerKind.entries) ?: SellerKind.Other
            id to SellerEntry(s,kind,d.text("notes"),0,0)
        }
        val inferred = rows["sellers"].orEmpty().associate { source ->
            val d = norm(source,"updatedAt")
            requireNotNull(d.idAt("id")) to (d.text("updatedAt")?.let { timestamp(it,zone) } == SyncRules.adoptedAt)
        }
        val targets = MergeTargets(all.values.map { it.seller }.map {
            MergeLink(it.id,it.createdAt,it.isDeleted,it.mergedIntoId,inferred[it.id] == true)
        })
        val live = all.values.filterNot { it.seller.isDeleted }
            .sortedWith(compareBy({ inferred[it.seller.id] == true },{ it.seller.createdAt },{ it.seller.id }))
        fun clean(s: String?) = s?.fold(StringBuilder()) { b,c ->
            if (!DotNetText.isWhiteSpace(c)) b.append(c) else if (b.isNotEmpty() && b.last()!=' ') b.append(' ') else b
        }?.toString()?.trimEnd(' ')?.ifEmpty { null }
        val named = live.groupBy { clean(it.seller.name)?.let(DotNetText::ignoreCaseKey) }
        fun resolve(id: String?,name: String?): String? {
            if (id!=null) return targets.find(id)
            val text = clean(name) ?: return null
            return named[DotNetText.ignoreCaseKey(text)]?.firstOrNull()?.seller?.id ?: targets.find(app.stikling.core.today.sellerId(text))
        }
        fun linked(key: String) = rows[key].orEmpty().filter { it.text("deletedAt")==null }
            .groupBy { resolve(it.idAt("sellerId"),it.text("source")) }
        val plants = linked("plants")
        val batches = linked("propagations")
        val entries = live.map { it.copy(plantCount=plants[it.seller.id].orEmpty().size,batchCount=batches[it.seller.id].orEmpty().size) }
        val byName = Comparator<SellerEntry> { a,b -> sellerCompare(a.seller.name,b.seller.name,language) }
        val list = entries.sortedWith(compareByDescending<SellerEntry>{it.plantCount+it.batchCount}.then(byName))
        val requested = guid(sellerId)
        val found = targets.find(requested)
        if (found==null || requested!=found) return SellerPages(list,found,null)
        fun thing(raw: JsonObject, plant: Boolean): SellerThing {
            val d = norm(raw,"nickname genus species cultivar nameQualifier nameNote acquiredOn status pottedWithPlantId livesElsewhere livesWith")
            val names = listOf("id","nickname","genus","species","cultivar","nameQualifier","nameNote")
            val display = JsonObject(d.filterKeys { it in names })
            val name = if (plant) requireNotNull(reader.decode<Plant>(display)).displayName(language) else requireNotNull(reader.decode<Propagation>(display)).displayName(language)
            val token = d["status"]
            val status = if (!plant) null else if (token==null) "Active" else {
                val strict = requireNotNull((token as? JsonPrimitive)?.content)
                val code = DotNetText.trim(strict).toIntOrNull()
                if (code!=null && code !in PlantStatus.entries.indices) code.toString()
                else sellerPlantEnumView("status",token).jsonPrimitive.content
            }
            return SellerThing(requireNotNull(d.idAt("id")),name,status,
                plant && status=="Active" && d.idAt("pottedWithPlantId")==null && d.bool("livesElsewhere")!=true,
                tolerant(raw.webField("arrivedIn"),ArrivalName.entries)?.name,
                (raw.webField("arrivalProblems") as? JsonArray).orEmpty().mapNotNull { tolerant(it,ArrivalProblemName.entries)?.name }.distinct(),
                if (plant) storedDecimal(raw.webField("pricePaid")) else null, if (plant) d.text("acquiredOn")?.let { LooseDate(it).start } else null,
                plant && d.bool("livesElsewhere") == true, if (plant) d.text("livesWith")?.let(DotNetText::trim)?.ifEmpty { null } else null,
                if (plant) d.idAt("pottedWithPlantId") else null)
        }
        val mine = plants[found].orEmpty().map { thing(it,true) }.sortedWith { a,b -> sellerCompare(a.name,b.name,language) }
        val cuttings = batches[found].orEmpty().map { thing(it,false) }
        val caught = mutableSetOf<String>()
        val withPests = mutableSetOf<String>()
        for (p in rows["pestCases"].orEmpty()) {
            if (p.text("deletedAt")!=null) continue
            val scope = (p.webField("scope") as? JsonPrimitive)?.content
            if (scope?.let { DotNetEnum.parse(it,PestScope.entries,ignoreCase=true) } != PestScope.PickedPlants) continue
            val day = p.text("startedOn")?.let(LocalDate::parse) ?: MIN_DAY
            val ids = (p.webField("plantIds") as? JsonArray).orEmpty().map { requireNotNull(guid(it.jsonPrimitive.content)) }.toSet()
            for (plant in mine) if (plant.id in ids && (plant.acquired?.let { it.daysUntil(day) in 0..30 } == true)) {
                caught.add(requireNotNull(p.idAt("id"))); withPests.add(plant.id)
            }
        }
        val orders = rows["orders"].orEmpty().mapNotNull { reader.decode<Order>(norm(it,"sellerId sellerName orderedOn expectedOn")) }
        val items = rows["orderItems"].orEmpty().mapNotNull { reader.decode<OrderItem>(norm(it,"orderId plantId propagationId didNotCome")) }
        val views = orderViews(orders,items,all.values.map { it.seller }).filter { resolve(it.order.sellerId,it.order.sellerName)==found }.map { it.copy(sellerId=found,sellerName=all.getValue(found).seller.name) }
        val counts = (mine+cuttings).flatMap { it.problems }.groupingBy { it }.eachCount()
        val entry = entries.firstOrNull { it.seller.id==found } ?: all.getValue(found).copy(plantCount=mine.size,batchCount=cuttings.size)
        return SellerPages(list,null,SellerDetailData(entry,mine,cuttings,caught.size,withPests.size,
            problems.filter { it in counts }.associateWith(counts::getValue),views,entries.filterNot { it.seller.id==found }.sortedWith(byName), role==CollectionRole.Editor))
    }
}

// These marks have primary weights on the web. Some JDK collators instead demote spaces
// and hyphens or assign different weights to punctuation. The C# reference checks every mark.
private val sellerMarks = " _-,;:!?.'\"()[]{}@*/\\&#%`^+<=>|~\$".toList()
private val markWeights = sellerMarks.mapIndexed { i,c -> c to ("!" + i.toString().padStart(2,'0')) }.toMap()
private fun needsWeights(da: Boolean) = (sellerMarks.map { "p"+it+"z" } + "p0z")
    .zipWithNext().any { (x,y) -> compareNames(x,y,da) >= 0 }
private val needsEnglishWeights by lazy { needsWeights(false) }
private val needsDanishWeights by lazy { needsWeights(true) }
private val needsDanishCaseFold by lazy { compareNames("GROSS","Gross",true) != 0 }
private val danishDoubleA = Regex("aa|Aa|AA")

private fun sellerCompare(a: String, b: String, language: String): Int {
    val da = language.substringBefore('-').equals("da",true)
    val mapMarks = if (da) needsDanishWeights else needsEnglishWeights
    fun key(s: String): String {
        val normalized = if (!da) s else {
            val joined = s.replace(danishDoubleA,"å")
            // ICU contracts aa, Aa and AA, but not aA. On a case-sensitive JDK
            // table fold only after that decision. The ignored joiner keeps the
            // two separate letters apart instead of introducing a new contraction.
            if (needsDanishCaseFold) joined.replace("aA","a\u200da").lowercase() else joined
        }
        if (!mapMarks) return normalized
        // Every literal marker is encoded too. No input punctuation can collide with its
        // encoded counterpart. Compare whole keys so accents never outrank later letters.
        return buildString {
            for (c in normalized) {
                val weight = markWeights[c]
                if (weight == null) append(c) else append(weight)
            }
        }
    }
    return if (da) compareNames(key(a),key(b),true) else compareEnglishSellerNames(key(a),key(b))
}

internal expect fun compareEnglishSellerNames(a: String, b: String): Int
