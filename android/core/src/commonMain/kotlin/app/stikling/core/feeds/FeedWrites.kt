package app.stikling.core.feeds

import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetText
import app.stikling.core.plantform.formText
import app.stikling.core.stock.StockWrites
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

enum class FeedCatalogue(val kind: String) {
    Feed("feeds"), Product("products"), TreatmentRecipe("treatmentRecipes"), SoilMix("soilMixes"), TreatmentPlan("treatmentPlans")
}

/** Pure writes for the five catalogue editors and for making or deleting a can or a bottle. */
class FeedWrites(private val context: WriteContext, private val role: CollectionRole) {
    private fun names(products: List<RawRecord>): Map<String,String> = buildMap {
        for (p in products.scoped(context,"products")) if (p.live(context))
            formText(p.data.text("name"))?.let { put(p.key.id,it) }
    }
    private fun check(row: RawRecord, kind: String) = require(row.key.space == context.space && row.key.kind == kind)
    private fun permitted(kind: String) = authorize(context, role, kind)

    /**
     * The caller supplies the changed form fields, including complete ordered ingredient/step lists if
     * those lists change. Unchanged fields, including values only a newer client understands, stay put.
     * Product nutrient rows are already parsed from the text controls, in the order shown by the page.
     */
    fun save(catalogue: FeedCatalogue, changes: JsonObject, prior: RawRecord? = null, products: List<RawRecord> = emptyList()): RecordWrite {
        val kind = catalogue.kind
        permitted(kind)
        if (prior != null) { check(prior,kind); require(prior.live(context)) }
        val fields = changes.except(meta)
        val combined = if (prior == null) JsonObject(fields) else JsonObject(
            prior.data.except(fields.keys) + fields
        )
        val target = feedForm(kind,combined, if (catalogue == FeedCatalogue.Feed) names(products) else emptyMap(),true)
        if (prior != null) {
            val old = feedForm(kind,prior.data,emptyMap(),false)
            return edit(prior,JsonObject(target.filter { (k,v) -> !sameTyped(v,old[k]) }),context)
        }
        val base = makeRecord(kind,{ target.forEach { (k,v) -> put(k,v) } },context.newId(),context)
        val extensions = combined.except(target.keys + meta)
        return if (extensions.isEmpty()) base else RecordWrite.New(RawRecord.read(context.space,kind,
            JsonObject(base.record.data + extensions).toString()))
    }

    fun saveProduct(changes: JsonObject, nutrientText: List<Pair<String,String>>, prior: RawRecord? = null): RecordWrite {
        permitted("products")
        return save(FeedCatalogue.Product,JsonObject(changes.except(setOf("nutrients")) + ("nutrients" to nutrientRows(nutrientText,prior?.data))),prior)
    }

    /** Deleting a catalogue entry does not change doses or history copied elsewhere. */
    fun delete(catalogue: FeedCatalogue, prior: RawRecord?): List<RecordWrite> {
        val kind = catalogue.kind
        permitted(kind)
        if (prior == null) return emptyList()
        check(prior,kind)
        return if (prior.live(context)) listOf(remove(prior,context)) else emptyList()
    }

    fun mix(feed: RawRecord, litres: JsonPrimitive, day: LocalDate, products: List<RawRecord>): RecordWrite.New {
        permitted("feedMixings"); check(feed,"feeds")
        return mixing(feed,litres,day,false,feedDoses(feed.data,names(products)))
    }

    fun mixBottle(recipe: RawRecord, litres: JsonPrimitive, day: LocalDate): RecordWrite.New {
        permitted("feedMixings"); check(recipe,"treatmentRecipes")
        return mixing(recipe,litres,day,true,emptyList())
    }

    private fun mixing(source: RawRecord, litres: JsonPrimitive, day: LocalDate, bottle: Boolean, doses: List<JsonObject>): RecordWrite.New {
        val volume = number(litres)
        require(positive(volume) && day.year in 1..9999)
        return makeRecord("feedMixings",{
            put("feedId", if (bottle) EMPTY else id(source.key.id)); put("feedName",source.data.text("name")?.let(DotNetText::trim).j())
            put("mixedOn",day.toString()); put("litres",volume); put("doses",JsonArray(doses))
            put("recipeId", if (bottle) JsonPrimitive(id(source.key.id)) else JsonNull)
        },context.newId(),context)
    }

    /** Return the matching stock takes even if the can itself has already disappeared. */
    fun undoMixing(mixingId: String, mixing: RawRecord?, entries: List<RawRecord>): List<RecordWrite> {
        permitted("feedMixings")
        val key = id(mixingId)
        if (mixing != null) { check(mixing,"feedMixings"); require(mixing.key.id == key) }
        val indexed = entries.scoped(context,"supplyEntries").associateBy { it.key }
        // Reuse the stock service's selection. Preserve the stored spelling of timestamp fields on edits.
        val reversals = StockWrites(context,role).returnTakeoff(key,entries).map { write ->
            require(write is RecordWrite.Edit)
            remove(indexed.getValue(write.key),context)
        }
        return if (mixing != null && mixing.live(context)) reversals + remove(mixing,context) else reversals
    }
}
