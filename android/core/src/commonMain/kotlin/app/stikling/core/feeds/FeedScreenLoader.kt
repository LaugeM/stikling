package app.stikling.core.feeds

import app.stikling.core.measurements.bool
import app.stikling.core.measurements.idAt
import app.stikling.core.measurements.text
import app.stikling.core.model.displayNameOrder
import app.stikling.core.storage.isDeletedByNameOnly
import app.stikling.core.storage.webField
import app.stikling.core.model.*
import app.stikling.core.plantform.formText
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.timestamp
import app.stikling.core.today.displayName
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

internal fun JsonObject.recordId() = requireNotNull(idAt("id"))
internal fun JsonObject.screenRows(field: String): List<JsonObject> {
    // StoredJson's legacy lists treat null as empty and omit null entries. Non-list
    // values and non-object entries are still unreadable; never hide a broken record.
    val value = webField(field)?.takeUnless { it == JsonNull } ?: return emptyList()
    return requireNotNull(value as? JsonArray).mapNotNull { item ->
        if (item == JsonNull) null else requireNotNull(item as? JsonObject)
    }
}
internal fun JsonObject.day(field: String): LocalDate = LocalDate.parse(text(field) ?: "0001-01-01")
internal fun JsonObject.stamp(field: String, zone: TimeZone) =
    text(field)?.let { requireNotNull(timestamp(it, zone)) } ?: MIN_INSTANT
private fun JsonObject.dayOfUse() = day("occurredOn")

data class FeedPlantHistory(val plant: JsonObject, val displayName: String, val inCollection: Boolean, val dates: List<LocalDate>, val more: Int)
data class FeedCount(val count: Int, val lastUsed: LocalDate?)
data class FeedCard(val feed: JsonObject, val use: FeedCount, val plants: List<FeedPlantHistory>,
    val cans: List<JsonObject>, val doses: List<JsonObject>)
data class FeedProductCard(val product: JsonObject, val use: FeedCount, val supply: JsonObject?, val level: FeedSupplyLevel)
data class RecipeCard(val recipe: JsonObject, val use: FeedCount, val bottles: List<JsonObject>)
data class FeedScreenData(val feeds: List<FeedCard>, val products: List<FeedProductCard>, val recipes: List<RecipeCard>,
    val ingredients: List<String>, val canEdit: Boolean, val supplies: List<JsonObject>)
data class FeedPage(val feeds: List<FeedCard>,val products: List<JsonObject>,val supplies: List<JsonObject>,val canEdit: Boolean)
data class FeedRecipePage(val recipes: List<RecipeCard>,val ingredients: List<String>,val canEdit: Boolean)
data class FeedScreenLabels(val commonIngredients: List<String>, val unknown: String, val unnamed: String)

/** Read the page families together so opening their details doesn't fetch the same care log again. */
class FeedScreenLoader(private val store: RecordStore, private val space: RecordSpace, private val zone: TimeZone) {
    private suspend fun project(kinds: List<String>, language: String, role: CollectionRole, labels: FeedScreenLabels): FeedScreenData {
        require(space.owner == RecordOwner.Collection)
        val rows = kinds.associateWith { kind -> store.list(space,kind).map(RawRecord::data) }
        return read(rows,zone,language,role,labels)
    }
    suspend fun feeds(language: String, role: CollectionRole, labels: FeedScreenLabels): FeedPage {
        val s=project(listOf("feeds","products","careLogs","plants","feedMixings","supplies"),language,role,labels)
        return FeedPage(s.feeds,s.products.map { it.product },s.supplies,s.canEdit)
    }
    suspend fun products(language: String,role: CollectionRole,labels: FeedScreenLabels): List<FeedProductCard> {
        require(FeedScreenRules.productPageAllowed(role))
        return project(listOf("products","careLogs","supplies","supplyEntries","soilBatches","batchMixings","feedMixings"),
            language,role,labels).products
    }
    suspend fun recipes(language: String,role: CollectionRole,labels: FeedScreenLabels): FeedRecipePage {
        val s=project(listOf("treatmentRecipes","pestTreatments","feedMixings"),language,role,labels)
        return FeedRecipePage(s.recipes,s.ingredients,s.canEdit)
    }
    companion object {
        internal fun read(rows: Map<String,List<JsonObject>>, zone: TimeZone, language: String, role: CollectionRole,
            labels: FeedScreenLabels): FeedScreenData {
            fun live(kind: String) = rows[kind].orEmpty().filter { it.text("deletedAt") == null && !it.isDeletedByNameOnly() }
            val order=displayNameOrder(language.substringBefore('-').equals("da",true))
            val nullableOrder=nullsFirst(order)
            fun sorted(items: List<JsonObject>)=items.sortedWith { a,b -> nullableOrder.compare(a.text("name"),b.text("name")) }
            val products = sorted(live("products"))
            val names = products.mapNotNull { p -> formText(p.text("name"))?.let { p.recordId() to it } }.toMap()
            val logs = live("careLogs"); val perFeed = logs.groupBy { it.idAt("feedId") }
            val perProduct = logs.flatMap { log -> log.screenRows("products").mapNotNull { d -> d.idAt("productId")?.let { it to log } } }.groupBy({it.first},{it.second})
            val plants = live("plants").associateBy { it.recordId() }
            val mix = live("feedMixings").sortedWith(compareByDescending<JsonObject> { it.day("mixedOn") }
                .thenByDescending { it.stamp("createdAt",zone) }.thenBy { it.recordId() })
            val cans = mix.filter { it.idAt("recipeId") == null }.groupBy { it.idAt("feedId") }
            val bottles = mix.groupBy { it.idAt("recipeId") }
            fun count(ls: List<JsonObject>) = FeedCount(ls.map { it.idAt("plantId") ?: EMPTY_ID }.distinct().size,ls.maxOfOrNull { it.dayOfUse() })
            fun plantName(p: JsonObject): String {
                val qualifier = (p.webField("nameQualifier") as? JsonPrimitive)?.takeIf { it.isString }?.let { DotNetEnum.parse(it.content,NameQualifier.entries) }
                val plant = Plant(id=p.recordId(),nickname=p.text("nickname"),genus=p.text("genus"),species=p.text("species"),
                    cultivar=p.text("cultivar"),nameQualifier=qualifier,nameNote=p.text("nameNote"))
                if (listOf(plant.nickname,plant.genus,plant.species,plant.cultivar,plant.nameNote).all { formText(it)==null })
                    return if (qualifier==NameQualifier.Unknown) labels.unknown else labels.unnamed
                return plant.displayName(language)
            }
            val feedCards = sorted(live("feeds")).map { feed ->
                val id=feed.recordId(); val ls=perFeed[id].orEmpty()
                val history=ls.groupBy { it.idAt("plantId") }.mapNotNull { (pid,group) ->
                    val p=plants[pid] ?: return@mapNotNull null
                    val days=group.map { it.dayOfUse() }.sortedDescending()
                    val status=p.webField("status")?.let { requireNotNull(it as? JsonPrimitive).content } ?: "Active"
                    val inCollection=DotNetEnum.parse(status,PlantStatus.entries,true)==PlantStatus.Active &&
                        p.idAt("pottedWithPlantId")==null && p.bool("livesElsewhere")!=true
                    FeedPlantHistory(p,plantName(p),inCollection,days.take(5),maxOf(0,days.size-5))
                }.sortedWith(compareByDescending<FeedPlantHistory> { it.dates.first() }.thenBy(order) { it.displayName })
                FeedCard(feed,count(ls),history,cans[id].orEmpty(),feedDoses(feed,names))
            }
            // The raw recipe is kept for editing; first read its typed doses under the same
            // retry/error boundary as products. Neither a list card nor a read-only calculator
            // should be the first place that discovers an unreadable quantity or enum.
            val recipes=live("treatmentRecipes").onEach { FeedScreenRules.initial(FeedCatalogue.TreatmentRecipe,it) }
            val ingredients=(labels.commonIngredients + recipes.flatMap { it.screenRows("ingredients") }.mapNotNull { formText(it.text("name")) })
                .distinctBy(DotNetText::ignoreCaseKey)
            val treatments=live("pestTreatments").groupBy { it.idAt("recipeId") }
            val recipeCards=sorted(recipes).map { r ->
                val id=r.recordId();val uses=treatments[id].orEmpty()
                RecipeCard(r,FeedCount(uses.size,uses.maxOfOrNull { it.dayOfUse() }),bottles[id].orEmpty())
            }
            val stock=live("supplies").sortedBy { it.recordId() }
            val supplyByProduct=stock.groupBy { it.idAt("productId") }
            val batches=live("soilBatches").map { it.recordId() }.toSet()
            val sources=(mix.map { it.recordId() }+live("batchMixings").filter { it.idAt("batchId") in batches }.map { it.recordId() }).toSet()
            val entries=live("supplyEntries").filter { it.idAt("usedForId")?.let(sources::contains) != false }.groupBy { it.idAt("supplyId") }
            val productCards=products.map { p ->
                // Compose must receive a fully readable card. Let the model present its retry
                // action when storage contains a malformed dose or nutrient instead of throwing in UI.
                FeedScreenRules.initial(FeedCatalogue.Product,p)
                val id=p.recordId(); val supply=supplyByProduct[id]?.firstOrNull()
                FeedProductCard(p,count(perProduct[id].orEmpty()),supply,
                    FeedScreenRules.stockLevel(supply?.let { entries[it.recordId()] }.orEmpty(),zone))
            }
            return FeedScreenData(feedCards,productCards,recipeCards,ingredients,role==CollectionRole.Editor,stock)
        }
        private const val EMPTY_ID="00000000-0000-0000-0000-000000000000"
    }
}
