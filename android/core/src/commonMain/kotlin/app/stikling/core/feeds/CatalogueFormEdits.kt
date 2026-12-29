package app.stikling.core.feeds

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.edits.EditShape
import app.stikling.core.measurements.authorize
import app.stikling.core.measurements.edit
import app.stikling.core.measurements.idAt
import app.stikling.core.measurements.text
import app.stikling.core.plantform.formText
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.isDeletedByNameOnly
import app.stikling.core.storage.isWebField
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.serialization.json.*

/** The current catalogue forms, following RecordGroups.cs. A product dose, soil parts, and the
 * waiting period of a treatment must never be split between two conflicting versions. */
object CatalogueFormEdits {
    private val feed = EditShape()
    private val product = EditShape(listOf(listOf("defaultDose", "unit", "per", "perUnit")))
    private val soil = EditShape(listOf(listOf("ingredients", "unit")))
    private val recipe = EditShape(listOf(listOf("ingredients", "daysBeforeEating")))

    /** Form projection, not a replacement for the stored row. In particular displayed percentages
     * only have two decimal places. Preserve the actual rows, including unknown nutrient IDs and fields. */
    fun fields(page: FeedCatalogue, row: JsonObject): JsonObject {
        val fields = feedForm(page.kind, row, emptyMap(), false)
        val nutrients = row.webField("nutrients") as? JsonArray
        return if (page == FeedCatalogue.Product && nutrients != null)
            JsonObject(fields + ("nutrients" to JsonArray(row.screenRows("nutrients")))) else fields
    }

    /** Feeds.razor/SoilMixes.razor supply a tidy function to RecordEdit. Derived product names
     * and blank ingredient rows must not look like the user's edits when another device saves. */
    private fun compare(page: FeedCatalogue, values: JsonObject, names: Map<String,String>): JsonObject {
        if (page == FeedCatalogue.Feed) return JsonObject(values + ("products" to JsonArray(feedDoses(values,names))))
        if (page != FeedCatalogue.SoilMix) return values
        val rows=values.getValue("ingredients").jsonArray.mapNotNull { item ->
            val row=item.jsonObject
            val name=formText(row.text("name")) ?: return@mapNotNull null
            JsonObject(row + mapOf("name" to JsonPrimitive(name), "amount" to
                (if (values["unit"] == JsonPrimitive("None")) JsonNull else row.getValue("amount"))))
        }
        return JsonObject(values + ("ingredients" to JsonArray(rows)))
    }

    /** Match the normalized editor rows to the same rows the recipe writer keeps. Kotlin's
     * isBlank() differs from the web on some characters, including U+0085. */
    fun retainedIngredientPositions(form: JsonObject): List<Int> =
        form.screenRows("ingredients").mapIndexedNotNull { i, row ->
            i.takeIf { formText(row.text("name")) != null || row.webField("amount")?.let { it != JsonNull } == true }
        }

    /** Called under the same pull lock as the eventual single transaction. [proposed] is the
     * normal validated screen write applied to the opened copy, never directly to the newer row. */
    fun save(page: FeedCatalogue, opened: RawRecord, latest: RawRecord?, answers: EditAnswers,
             context: WriteContext, role: CollectionRole, products: List<JsonObject> = emptyList(),
             tidy: Boolean = true, ingredientOrigins: List<Int?>? = null,
             proposed: (RawRecord) -> RecordWrite): List<RecordWrite> {
        require(opened.key.space == context.space && opened.key.kind == page.kind)
        authorize(context, role, page.kind)
        // The server can have a record as deleted while its last spelling is null. The lists leave it out, so the form
        // asks before it comes back, as for any other deleted one.
        val seen = if (latest != null && latest.data.isDeletedByNameOnly()) {
            latest.edit(latest.data.keys.filter { it != "deletedAt" && it.isWebField("deletedAt") }
                .map { JsonEdit.Remove(listOf(JsonStep.Field(it))) })
        } else latest
        val base = EditBase.of(seen, opened, answers, context)
        val write = proposed(opened) as RecordWrite.Edit
        require(write.key == opened.key)
        val names = if (page == FeedCatalogue.Feed) products.mapNotNull { p ->
            if (p.text("deletedAt") != null) null else p.idAt("id")?.let { id -> formText(p.text("name"))?.let { id to it } }
        }.toMap() else emptyMap()
        val nested = EditableCatalogueRows.forPage(page)
        fun projected(raw: JsonObject): JsonObject {
            if (nested != null) return nested.forComparison(raw)
            val values = fields(page,raw)
            // Linking stock changes only supplyId. Keep the same raw non-null rows as the
            // action, including key spellings, decimal spelling and unknown row metadata.
            return if (page == FeedCatalogue.SoilMix && !tidy)
                JsonObject(values + ("ingredients" to JsonArray(SoilMixPageRules.rows(raw)))) else values
        }
        fun shown(raw: JsonObject) = projected(raw).let { if(tidy) compare(page,it,names) else it }
        val was = shown(opened.data)
        val edited = opened.editToSave(write.edits).data
        val mine = shown(edited)
        val stored = projected(base.row.data)
        val now = if(tidy) compare(page,stored,names) else stored
        val shape = when (page) {
            FeedCatalogue.Feed -> feed
            FeedCatalogue.Product -> product
            FeedCatalogue.SoilMix -> soil
            FeedCatalogue.TreatmentRecipe -> recipe
            else -> error("Not a catalogue page")
        }
        fun errors(values: JsonObject): List<Any> = when (page) {
            FeedCatalogue.SoilMix -> SoilMixPageRules.problems(SoilMixDraft(values),tidy=tidy)
            else -> FeedScreenRules.errors(page, values, products = products)
        }
        val wanted = shape.merge(was, mine, now, answers, errors = ::errors)
        // Write raw, already-validated values onto the latest row. Unknown top-level fields, a
        // newer timestamp and untouched high-precision values do not pass through a typed model.
        val changed = wanted.filter { (k, v) -> !sameTyped(v, stored[k]) }.toMutableMap()
        if (nested != null && nested.array in changed) {
            changed[nested.array] = nested.restoreRows(opened.data, edited, base.row.data, ingredientOrigins)
        }
        val writes = if (changed.isEmpty()) emptyList() else listOf(edit(base.row, JsonObject(changed), context))
        return base.writes(writes, context)
    }
}
