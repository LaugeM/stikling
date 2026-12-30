package app.stikling.core.feeds

import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.plantform.formText
import app.stikling.core.stock.*
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.isDeletedByNameOnly
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.WriteContext
import kotlinx.datetime.*
import kotlinx.serialization.json.*

enum class FeedSupplyLevel { Have, Low, Out }
enum class FeedOrderNote { SilicaFirst, PhLast }
data class FeedTakeoffChoice(val supplyId: String, val supplyName: String, val doseName: String, val amount: String?, val unit: String?)
data class FeedRate(val amount: String,val unit: String,val singleDrop: Boolean,val per: String,val perUnit: String,val perLitre: Boolean)
data class FeedNutrients(val listed: List<String>, val text: Map<String,String>, val existingNumbers: Set<String> = emptySet()) {
    fun setNpk(name: String, value: String): FeedNutrients {
        require(name in FeedScreenRules.npk)
        val next=if(formText(value)==null) listed-name else if(name !in listed) listed+name else listed
        return copy(listed=next,text=text+(name to value))
    }
    fun add(name: String): FeedNutrients {
        require(name in FeedScreenRules.nutrients)
        return if(name in listed) this else copy(listed=listed+name,text=text+(name to text[name].orEmpty()))
    }
    fun remove(name: String) = copy(listed=listed-name,text=text-name)
    fun fields() = listed.map { it to text[it].orEmpty() }
}

object FeedScreenRules {
    val nutrients=listOf("Nitrogen","Phosphorus","Potassium","Calcium","Magnesium","Sulphur","Silicon","Iron","Manganese","Zinc","Boron","Copper","Molybdenum")
    val npk=nutrients.take(3)
    val productKinds=listOf("Fertiliser","Stimulant","Silica","CalMag","Ph","Other")
    val doseUnits=listOf("Millilitres","Grams","Drops")
    val waterUnits=listOf("Litres","Millilitres")
    private val symbols=listOf("N","P","K","Ca","Mg","S","Si","Fe","Mn","Zn","B","Cu","Mo")
    fun nutrientLabel(product: JsonObject): String? {
        val rows=initial(FeedCatalogue.Product,product).screenRows("nutrients")
        fun key(r: JsonObject)=r.getValue("nutrient").jsonPrimitive.content
        fun pct(r: JsonObject)=FeedScreenNumbers.ratio(requireNotNull(storedDecimal(r.webField("percent"))),"1","1",0,2)
        val parts=mutableListOf<String>()
        if(rows.any { key(it) in npk }) parts+="NPK "+npk.joinToString("-") { n -> rows.firstOrNull { key(it)==n }?.let(::pct) ?: "0" }
        for(r in rows.filterNot { key(it) in npk }.sortedBy { nutrients.indexOf(key(it)).takeIf { i -> i>=0 } ?: key(it).toInt() }) {
            parts+=(symbols.getOrNull(nutrients.indexOf(key(r))) ?: "Mo")+" "+pct(r)
        }
        return parts.joinToString(" · ").ifEmpty { null }
    }
    // Product and recipe rows use the same strict enum converters. Ask the existing form
    // reader to normalize just the unit so a future ordinal stays distinct from a known value.
    private fun unitOf(row: JsonObject,field: String): String {
        val fields=buildJsonObject { row.webField(field)?.let { put(field,it) } }
        return initial(FeedCatalogue.Product,fields).getValue(field).jsonPrimitive.content
    }

    // The existing text parser accepts only today's known nutrients. For an ordinal which
    // came from storage, parse the percentage with it, then restore the original enum number.
    internal fun enteredRows(fields: List<Pair<String,String>>, existingNumbers: Set<String>): JsonArray =
        JsonArray(fields.flatMap { (name,text) ->
            if(name in nutrients) app.stikling.core.feeds.nutrientRows(listOf(name to text)) else {
                val ordinal=name.toIntOrNull()
                require(ordinal!=null && ordinal.toString()==name && name in existingNumbers)
                app.stikling.core.feeds.nutrientRows(listOf(nutrients.first() to text)).map { parsed ->
                    JsonObject(parsed.jsonObject + ("nutrient" to JsonPrimitive(ordinal)))
                }
            }
        })

    fun rate(dose: JsonObject): FeedRate? {
        val value=storedDecimal(dose.webField("amount")) ?: return null
        val per=storedDecimal(dose.webField("per") ?: JsonPrimitive(1)) ?: return null
        val unit=unitOf(dose,"unit")
        val perUnit=unitOf(dose,"perUnit")
        fun display(v: String)=FeedScreenNumbers.ratio(v,"1","1",0,2)
        return FeedRate(display(value),unit,value=="1",display(per),perUnit,per=="1" && perUnit=="Litres")
    }
    fun productPageAllowed(role: CollectionRole)=role==CollectionRole.Editor
    fun showNpk(kind: String)=kind=="Fertiliser"
    fun nutrientRows(kind: String, listed: List<String>)=listed.filterNot { showNpk(kind) && it in npk }
    fun addableNutrients(kind: String, listed: List<String>)=nutrients.filterNot { it in listed || (showNpk(kind) && it in npk) }
    fun initial(catalogue: FeedCatalogue, existing: JsonObject?=null): JsonObject {
        require(catalogue in listOf(FeedCatalogue.Feed,FeedCatalogue.Product,FeedCatalogue.TreatmentRecipe))
        return feedForm(catalogue.kind,existing ?: JsonObject(emptyMap()),emptyMap(),false)
    }
    /** A translated resource key, in web validation order. Badly typed stored data is not a user form error. */
    fun errors(catalogue: FeedCatalogue, form: JsonObject, nutrientInput: FeedNutrients?=null,products: List<JsonObject> = emptyList()): List<String> {
        val n=initial(catalogue,form)
        fun text(k: String)=formText(n.text(k))
        fun decimal(row: JsonObject,k: String)=storedDecimal(row.webField(k))
        fun negative(row: JsonObject,k: String)=decimal(row,k)?.startsWith('-')==true
        fun range(k: String,start: Int,end: Int)=n.webField(k)?.takeUnless { it==JsonNull }?.jsonPrimitive?.int?.let { it !in start..end }==true
        val names=products.mapNotNull { p -> formText(p.text("name"))?.let { p.recordId() to it } }.toMap()
        return buildList {
            when(catalogue) {
                FeedCatalogue.Feed -> {
                    val doses=feedDoses(n,names)
                    if(text("name")==null)add("FeedNeedsName")
                    if(doses.isEmpty())add("FeedNeedsProduct")
                    if(doses.any { formText(it.text("name"))==null })add("FeedProductNeedsName")
                    if(doses.any { negative(it,"amount") })add("DoseNegative")
                    if(doses.any { !positive(it.getValue("per")) })add("NoWater")
                    if(range("keepsMonths",1,120))add("KeepsMonthsRange")
                }
                FeedCatalogue.Product -> {
                    val rows=if(nutrientInput==null)n.screenRows("nutrients") else {
                        val inputs=nutrientInput.fields()
                        val invalid=inputs.firstOrNull { pair -> runCatching { enteredRows(listOf(pair),nutrientInput.existingNumbers) }.isFailure }
                        if(invalid!=null){add("ProductNumberError:"+invalid.first);return@buildList}
                        enteredRows(inputs,nutrientInput.existingNumbers).map { it.jsonObject }
                    }
                    if(text("name")==null)add("ProductNeedsName")
                    if(negative(n,"defaultDose"))add("DoseNegative")
                    if(!positive(n.getValue("per")))add("NoWater")
                    if(rows.any { val d=decimal(it,"percent") ?: "0"; d.startsWith('-') || compareDecimal(d,"100")>0 })add("NutrientRange")
                    if(rows.distinctBy { it.webField("nutrient") }.size!=rows.size)add("NutrientOnce")
                }
                FeedCatalogue.TreatmentRecipe -> {
                    val rows=n.screenRows("ingredients").filterNot { formText(it.text("name"))==null && decimal(it,"amount")==null }
                    if(text("name")==null)add("RecipeNeedsName")
                    if(rows.any { formText(it.text("name"))==null })add("IngredientNeedsName")
                    if(rows.any { negative(it,"amount") })add("IngredientAmountBelowZero")
                    if(rows.any { !positive(it.getValue("per")) })add("IngredientPerAboveZero")
                    if(range("keepsMonths",1,120))add("KeepsMonthsRange")
                    if(range("daysBeforeEating",0,365))add("DaysBeforeEatingRange")
                }
                else -> error("Not a feed page.")
            }
        }
    }
    fun productNutrients(product: JsonObject): FeedNutrients {
        val rows=initial(FeedCatalogue.Product,product).screenRows("nutrients")
        return FeedNutrients(rows.map { it.getValue("nutrient").jsonPrimitive.content },
            rows.associate { it.getValue("nutrient").jsonPrimitive.content to FeedScreenNumbers.ratio(
                requireNotNull(storedDecimal(it.webField("percent"))),"1","1",0,28) },
            rows.mapNotNull { it.getValue("nutrient").jsonPrimitive.content.takeIf { name -> name.toIntOrNull()!=null } }.toSet())
    }
    fun productChoices(sorted: List<JsonObject>, draft: JsonObject)=sorted.filterNot { p ->
        draft.screenRows("products").any { it.idAt("productId")==p.recordId() } }
    fun ingredientChoices(suggestions: List<String>, draft: JsonObject): List<String> {
        val used=draft.screenRows("ingredients").mapNotNull { formText(it.text("name")) }.map(DotNetText::ignoreCaseKey).toSet()
        return suggestions.filterNot { DotNetText.ignoreCaseKey(it) in used }
    }
    fun newDose(product: JsonObject): JsonObject {
        val p=initial(FeedCatalogue.Product,product)
        return buildJsonObject { put("productId",product.recordId());put("name",formText(p.text("name")).orEmpty())
            put("amount",p.getValue("defaultDose"));for(k in listOf("unit","per","perUnit"))put(k,p.getValue(k)) }
    }
    fun newIngredient(name: String?)=buildJsonObject { put("name",name.orEmpty());put("amount",JsonNull);put("unit","Millilitres");put("per",1);put("perUnit","Litres") }
    fun <T> move(rows: List<T>, index: Int, by: Int): List<T> {
        require(by==1 || by== -1);if(index !in rows.indices || index+by !in rows.indices)return rows
        return rows.toMutableList().apply { add(index+by,removeAt(index)) }
    }
    fun orderNote(feed: JsonObject,products: List<JsonObject>): FeedOrderNote? {
        val kinds=products.associate { it.recordId() to initial(FeedCatalogue.Product,it).getValue("kind").jsonPrimitive.content }
        val order=feed.screenRows("products").map { kinds[it.idAt("productId")] }
        val silica=order.lastIndexOf("Silica");val ph=order.indexOf("Ph")
        return when { silica>=0 && order.take(silica).any { it!="Silica" } -> FeedOrderNote.SilicaFirst
            ph>=0 && order.drop(ph).any { it!="Ph" } -> FeedOrderNote.PhLast
            else -> null }
    }
    fun canMeasureRecipe(recipe: JsonObject)=recipe.screenRows("ingredients").any { storedDecimal(it.webField("amount"))!=null } ||
        recipe.webField("keepsMonths")?.takeUnless { it==JsonNull }!=null
    fun useBy(mixed: LocalDate?,months: Int?)=if(mixed==null || months==null || months !in 1..120)null else mixed.plus(months,DateTimeUnit.MONTH)
    fun canSaveMix(role: CollectionRole,litres: JsonElement?,busy:Boolean)=!busy && role==CollectionRole.Editor &&
        storedDecimal(litres)?.let { !it.startsWith('-') && it!="0" }==true
    fun measure(dose: JsonObject,litres: JsonPrimitive,places: Int=2,unitShift: Int=0): String? {
        val amount=storedDecimal(dose.webField("amount")) ?: return null
        val water=storedDecimal(litres) ?: return null
        val per=storedDecimal(dose.webField("per") ?: JsonPrimitive(1)) ?: return null
        if(per.startsWith('-') || per=="0" || water.startsWith('-') || water=="0")return null
        val shift=if(unitOf(dose,"perUnit")=="Millilitres")3 else 0
        return FeedScreenNumbers.ratio(amount,water,per,shift+unitShift,places)
    }
    /** Opening and confirming an offer must interpret a numeric enum spelling the same way. */
    fun stockUnit(supply: JsonObject): String? = supply.enumOrNull<StockUnit>("unit")?.name

    fun takeoff(doses: List<JsonObject>,litres: JsonPrimitive,supplies: List<JsonObject>): List<FeedTakeoffChoice> {
        val byProduct=supplies.filter { it.text("deletedAt")==null && !it.isDeletedByNameOnly() }.sortedBy { it.recordId() }.groupBy { it.idAt("productId") }
        return doses.mapNotNull { d ->
            val p=d.idAt("productId") ?: return@mapNotNull null
            val s=byProduct[p]?.firstOrNull() ?: return@mapNotNull null
            val unit=stockUnit(s);val shift=when (unitOf(d,"unit") to unit) {
                "Millilitres" to "Millilitres","Grams" to "Grams" -> 0
                "Millilitres" to "Litres","Grams" to "Kilograms" -> -3
                else -> null }
            FeedTakeoffChoice(s.recordId(),formText(s.text("name")).orEmpty(),formText(d.text("name")).orEmpty(),
                shift?.let { measure(d,litres,3,it) },unit)
        }
    }
    internal fun stockLevel(rows: List<JsonObject>,zone: TimeZone): FeedSupplyLevel {
        fun mark(r: JsonObject)=r.webField("kind")?.let { it as? JsonPrimitive }?.takeIf { it.isString }
            ?.let { DotNetEnum.parse(it.content,StockMark.entries) }
        val entries=rows.filter { mark(it)!=null }.sortedWith(compareBy({ it.stamp("at",zone) },{ it.stamp("createdAt",zone) },{ it.recordId() }))
        val latest=entries.filter { mark(it)!=StockMark.Used }.maxWithOrNull(compareBy({ it.stamp("createdAt",zone) },{ it.stamp("at",zone) },{ it.recordId() }))
        val idx=entries.indexOfLast { mark(it)==StockMark.Out || mark(it)==StockMark.Counted }
        if(idx>=0 && mark(entries[idx])==StockMark.Counted) {
            val counted=storedDecimal(entries[idx].webField("amount"))
            if(counted!=null) {
                val since=entries.drop(idx+1).map { mark(it) to storedDecimal(it.webField("amount")) }
                if(leftAfterCount(counted,since)=="0")return FeedSupplyLevel.Out
            }
        }
        return when(latest?.let(::mark)) { StockMark.RunningLow -> FeedSupplyLevel.Low; StockMark.Out -> FeedSupplyLevel.Out
            StockMark.Counted -> if(storedDecimal(latest.webField("amount"))=="0") FeedSupplyLevel.Out else FeedSupplyLevel.Have
            else -> FeedSupplyLevel.Have }
    }
}

/** Delegate changes to their existing write owners; list and preview calculations never write. */
class FeedScreenActions(context: WriteContext,role: CollectionRole) {
    private val feed=FeedWrites(context,role)
    private val stock=StockWrites(context,role)
    fun saveFeed(form: JsonObject,prior: RawRecord?,products: List<RawRecord>)=feed.save(FeedCatalogue.Feed,form,prior,products)
    fun saveRecipe(form: JsonObject,prior: RawRecord?)=feed.save(FeedCatalogue.TreatmentRecipe,form,prior)
    fun saveProduct(form: JsonObject,nutrients: FeedNutrients,prior: RawRecord?): app.stikling.core.today.RecordWrite {
        if (prior == null) return feed.saveProduct(form,nutrients.fields(),null)
        val fields=JsonObject(form.except(setOf("nutrients")))
        val shown=FeedScreenRules.productNutrients(prior.data)
        // The boxes have every decimal, but a number can be stored in another spelling. A note-only edit leaves the entire column alone.
        if (shown.fields() == nutrients.fields()) return feed.save(FeedCatalogue.Product,fields,prior)

        val raw=prior.data.screenRows("nutrients")
        val byName=shown.listed.zip(raw).toMap()
        val rows=JsonArray(nutrients.fields().mapNotNull { (name,text) ->
            val old=byName[name]
            if (old!=null && shown.text[name]==text.replace(',','.')) return@mapNotNull old
            val parsed=FeedScreenRules.enteredRows(listOf(name to text),shown.existingNumbers).singleOrNull()?.jsonObject
                ?: return@mapNotNull null
            if (old==null) return@mapNotNull parsed
            val value=parsed.getValue("percent")
            val oldNames=old.keys.filter { it.equals("percent",true) }
            JsonObject(old + (oldNames.ifEmpty { listOf("percent") }.associateWith { value }))
        })
        val write=feed.save(FeedCatalogue.Product,JsonObject(fields+("nutrients" to rows)),prior)
            as app.stikling.core.today.RecordWrite.Edit
        // The normal validator compares the typed projection. Restore each untouched raw row in
        // a genuinely changed array as well, including newer fields and quoted decimal spelling.
        return write.copy(edits=write.edits.map { e ->
            val f=e.path.singleOrNull() as? app.stikling.core.storage.JsonStep.Field
            if (e is app.stikling.core.storage.JsonEdit.Set && f?.name.equals("nutrients",true)) e.copy(value=rows) else e
        })
    }
    fun delete(catalogue: FeedCatalogue,prior: RawRecord?)=feed.delete(catalogue,prior)
    fun newCan(row: RawRecord,litres: JsonPrimitive,day: LocalDate,products: List<RawRecord>)=feed.mix(row,litres,day,products)
    fun newBottle(row: RawRecord,litres: JsonPrimitive,day: LocalDate)=feed.mixBottle(row,litres,day)
    fun removeMix(row: RawRecord,entries: List<RawRecord>)=feed.undoMixing(row.key.id,row,entries)
    fun acceptTakeoff(id: String,lines: List<SupplyTakeoff>,entries: List<RawRecord>,day: LocalDate)=stock.takeOff(id,lines,entries,day)
    fun runningLow(product: RawRecord,supply: RawRecord?)=stock.runningLowForProduct(product,supply)
}
