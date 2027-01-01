package app.stikling.core.stock

import app.stikling.core.feeds.storedObjectList
import app.stikling.core.today.sortName
import app.stikling.core.measurements.*
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.*
import app.stikling.core.model.DotNetText
import kotlinx.datetime.*
import kotlinx.serialization.json.*

data class StockWords(val mixing: List<String>, val pests: List<String>, val potName: (RawRecord) -> String)
data class StockPageData(val shelf: ShelfView, val sellers: StockSellers, val products: List<RawRecord>,
    val mixing: List<String>, val pests: List<String>, val language: String, val mayEdit: Boolean) {
    fun suggestions(kind: StockKind, editing: String? = null): List<String> {
        val existing = shelf.supplies.filterNot { it.raw.key.id == guid(editing) }.map { DotNetText.trim(it.name) }
        return when (kind) { StockKind.Mixing -> mixing; StockKind.Pests -> pests; else -> emptyList() }
            .filter { name -> existing.none { it.sortName(language).compareTo(DotNetText.trim(name).sortName(language)) == 0 } }
    }
}
data class StockSellers(val choices: List<String>, private val names: Map<String, String?>, private val targets: MergeTargets) {
    fun name(id: String?) = names[targets.find(id)]
}
data class ShoppingPageData(val shelf: ShelfView, val sellers: StockSellers, val mayEdit: Boolean)
/** A cached read is still readable after a change of role; it must not grant edit controls. */
fun StockPageData.forCurrentAccess(canEdit: Boolean): StockPageData =
    if (mayEdit && !canEdit) copy(mayEdit = false) else this
fun ShoppingPageData.forCurrentAccess(canEdit: Boolean): ShoppingPageData =
    if (mayEdit && !canEdit) copy(mayEdit = false) else this

enum class DueKind { Supply, Feed, Recipe }
data class DueStock(val kind: DueKind, val id: String, val name: String, val day: LocalDate, val isPast: Boolean) {
    val href get() = when (kind) { DueKind.Supply -> "stock"; DueKind.Feed -> "feeds"; DueKind.Recipe -> "treatment-recipes" } + "?show=" + id
}
data class SuppliesPageData(val stock: ShelfView, val due: List<DueStock>, val sellers: Int, val ordersOnWay: Int,
    val plainTypes: Int, val potsHere: Int, val potsFree: Int, val containers: Int, val mixes: Int, val retired: Int,
    val products: Int, val feeds: Int, val recipes: Int, val links: List<String>)

/** One read per required record kind for a single page. Consumers supply translated labels, not HTML or app state. */
class SupplyScreenLoader(private val store: RecordStore, private val space: RecordSpace, private val today: LocalDate,
    private val zone: TimeZone, private val language: String, private val words: StockWords) {
    init { require(space.owner == RecordOwner.Collection) }
    private suspend fun read(kinds: List<String>) = (base + kinds).distinct().associateWith { store.list(space, it) }
    private fun Map<String,List<RawRecord>>.live(kind: String) = getValue(kind).filter { it.liveOnShelf() }
    private fun shelf(rows: Map<String,List<RawRecord>>): ShelfView {
        val batches = rows.live("soilBatches").map { it.key.id }.toSet()
        val sources = (rows.live("batchMixings").filter { it.data.idAt("batchId") in batches } + rows.live("feedMixings")).map { it.key.id }.toSet()
        val gone = rows.live("supplyEntries").mapNotNull { it.data.idAt("usedForId") }.filterNot { it in sources }.toSet()
        return ShelfReader.build(rows.getValue("supplies"), rows.getValue("supplyEntries"), rows.getValue("shoppingItems"),
            rows.getValue("products"), rows.getValue("pots"), gone, today, zone, language, words.potName)
    }
    private fun sellers(all: List<RawRecord>): StockSellers {
        val links = all.map {
            val createdAt = it.time("createdAt", zone)
            MergeLink(it.key.id, createdAt, !it.liveOnShelf(), it.data.idAt("mergedIntoId"),
                isInferredByCreatedAt(createdAt))
        }
        val names = all.associate { it.key.id to it.data.text("name") }
        return StockSellers(all.filter { it.liveOnShelf() }.map { it.data.text("name").orEmpty() }.sortedBy { it.sortName(language) }, names, MergeTargets(links))
    }
    suspend fun shopping(role: CollectionRole): ShoppingPageData {
        val rows = read(listOf("sellers"))
        return ShoppingPageData(shelf(rows), sellers(rows.getValue("sellers")), role == CollectionRole.Editor)
    }
    suspend fun stock(role: CollectionRole): StockPageData {
        val rows = read(listOf("sellers","soilMixes","treatmentRecipes"))
        val shelf = shelf(rows)
        val offered = rows.live("products").filter { p -> shelf.supplies.none { it.form.productId == p.key.id } }
            .sortedBy { it.data.text("name").orEmpty().sortName(language) }
        fun ingredients(kind: String) = rows.live(kind).flatMap { record ->
            record.data.storedObjectList("ingredients").mapNotNull { part ->
                part.text("name")?.let(DotNetText::trim)?.takeIf(String::isNotEmpty)
            }
        }
        val mixing = (words.mixing + ingredients("soilMixes")).distinctBy { app.stikling.core.model.DotNetText.ignoreCaseKey(it) }
        val pests = (words.pests + ingredients("treatmentRecipes")).fold(mutableListOf<String>()) { names, name ->
            if (names.none { it.sortName(language).compareTo(name.sortName(language)) == 0 }) names.add(name)
            names
        }
        return StockPageData(shelf, sellers(rows.getValue("sellers")), offered, mixing, pests, language, role == CollectionRole.Editor)
    }
    suspend fun supplies(role: CollectionRole): SuppliesPageData {
        val rows = read(listOf("sellers","orders","orderItems","soilMixes","plants","feeds","treatmentRecipes"))
        val shelf = shelf(rows)
        val due = dueStock(shelf, rows.live("feeds"), rows.live("treatmentRecipes"), rows.live("feedMixings"), today, language)
        val plants = rows.live("plants").map { it.data }.filter { it.bool("livesElsewhere") != true }
        val pots = rows.live("pots")
        val (containerPots, plain) = pots.partition { it.data.bool("forPropagation") == true }
        val boxes = containerPots.sumOf { (it.data.intOrNull("owned") ?: 1).coerceAtLeast(0) }
        val plainIds = plain.mapTo(HashSet()) { it.key.id }
        val goneByPot = HashMap<String, Int>()
        val takenByPot = HashMap<String, Int>()
        for (p in plants) {
            val innerId = p.idAt("innerPotId")?.takeIf { it in plainIds }
            val outerId = p.idAt("outerPotId")?.takeIf { it in plainIds }
            if (innerId == null && outerId == null) continue
            val status = p.readEnumName("status", app.stikling.core.model.PlantStatus.entries, "Active")
            val potsTaken = p.readEnumName("potsTaken", app.stikling.core.plantform.PotsTakenName.entries, "None")
            val left = status.equals("Sold", true) || status.equals("GivenAway", true)
            val isTaken = status.equals("Active", true) && p.idAt("pottedWithPlantId") == null
            if (innerId != null) {
                if (left && (potsTaken.equals("All", true) || potsTaken.equals("Inner", true))) {
                    goneByPot[innerId] = (goneByPot[innerId] ?: 0) + 1
                }
                if (isTaken) takenByPot[innerId] = (takenByPot[innerId] ?: 0) + 1
            }
            if (outerId != null && outerId != innerId) {
                if (left && potsTaken.equals("All", true)) {
                    goneByPot[outerId] = (goneByPot[outerId] ?: 0) + 1
                }
                if (isTaken) takenByPot[outerId] = (takenByPot[outerId] ?: 0) + 1
            }
        }
        var here = 0; var free = 0
        for (pot in plain) {
            val id = pot.key.id
            val gone = goneByPot[id] ?: 0
            val taken = takenByPot[id] ?: 0
            val n = ((pot.data.intOrNull("owned") ?: 1) - gone).coerceAtLeast(0)
            here += n; free += (n - taken).coerceAtLeast(0)
        }
        val onWay = rows.live("orderItems").map { it.data }.filter {
            it.idAt("plantId") == null && it.idAt("propagationId") == null && it.bool("didNotCome") != true
        }.mapNotNull { it.idAt("orderId") }.toSet()
        val links = listOf("shopping-list?from=supplies","stock","orders","sellers","money") +
            (if (role == CollectionRole.Editor) listOf("pots","soil-mixes","products") else emptyList()) +
            listOf("feeds","treatment-recipes?from=supplies")
        return SuppliesPageData(shelf, due, rows.live("sellers").size, rows.live("orders").count { it.key.id in onWay },
            plain.size, here, free, boxes, rows.live("soilMixes").size, rows.live("soilMixes").count { it.data.text("retiredOn") != null },
            rows.live("products").size, rows.live("feeds").size, rows.live("treatmentRecipes").size, links)
    }
    private companion object {
        val base = listOf("supplies","supplyEntries","shoppingItems","products","pots","soilBatches","batchMixings","feedMixings")
    }
}

internal fun dueStock(shelf: ShelfView, feeds: List<RawRecord>, recipes: List<RawRecord>, mixings: List<RawRecord>,
    today: LocalDate, language: String): List<DueStock> = buildList {
    fun addDue(k: DueKind, id: String, name: String, day: LocalDate?) {
        if (day != null && day <= today.plus(14, DateTimeUnit.DAY)) add(DueStock(k,id,name,day,day < today))
    }
    for (row in shelf.supplies) if (row.level != ShelfLevel.Out) addDue(DueKind.Supply,row.raw.key.id,row.name,row.useBy)
    val lastRecipeMixing = HashMap<String, LocalDate>()
    val lastFeedMixing = HashMap<String, LocalDate>()
    val recipeIds = recipes.mapTo(HashSet()) { it.key.id }
    val feedIds = feeds.mapTo(HashSet()) { it.key.id }
    for (mixing in mixings) {
        val recipe = mixing.data.idAt("recipeId")
        val id = recipe ?: mixing.data.idAt("feedId") ?: continue
        // The date of a mixing whose feed or recipe isn't listed is not read, so a bad one there stops nothing
        if (id !in if (recipe != null) recipeIds else feedIds) continue
        val last = if (recipe != null) lastRecipeMixing else lastFeedMixing
        val day = mixing.data.text("mixedOn")?.let(LocalDate::parse) ?: LocalDate(1, 1, 1)
        val prev = last[id]
        if (prev == null || day > prev) last[id] = day
    }
    for ((k, records) in listOf(DueKind.Feed to feeds, DueKind.Recipe to recipes)) for (r in records) {
        val last = if (k == DueKind.Recipe) lastRecipeMixing[r.key.id] else lastFeedMixing[r.key.id]
        addDue(k,r.key.id,DotNetText.trim(r.data.text("name").orEmpty()),useBy(last,r.data.intOrNull("keepsMonths")))
    }
}.sortedWith(compareBy<DueStock>({ !it.isPast }, { it.day }, { it.name.sortName(language) }, { it.id }))


// The standard C# enum reader accepts names without case, quoted numbers and JSON integers.
// A defined numeric value has its named meaning; an undefined integer has no matching UI category.
private fun <E: Enum<E>> JsonObject.readEnumName(field: String, names: List<E>, default: String): String {
    val e = webField(field) ?: return default
    require(e is JsonPrimitive && e != JsonNull)
    val raw = e.content
    return app.stikling.core.model.DotNetEnum.parse(raw,names,ignoreCase = true)?.name ?: run {
        // A name from a newer version fits none of the categories, and is no reason to stop the page
        raw
    }
}
