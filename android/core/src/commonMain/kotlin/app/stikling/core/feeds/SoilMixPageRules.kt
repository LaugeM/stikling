package app.stikling.core.feeds

import app.stikling.core.storage.isWebField
import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetText
import app.stikling.core.stock.*
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.sync.wireJson
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

enum class SoilFormProblem { NeedsName, NeedsIngredient, NegativeAmount }
enum class SoilWarning { None, Plants, PlantsAndCuttings }

object SoilMixPageRules {
    val units = listOf("None","Parts","Percent")
    fun warning(plants: Int, cuttings: Int) = when { cuttings > 0 -> SoilWarning.PlantsAndCuttings
        plants > 0 -> SoilWarning.Plants; else -> SoilWarning.None }
    fun volumeLabel(litres: String) = SoilNumbers.volume(requireNotNull(storedDecimal(JsonPrimitive(litres))))
    fun litres(amount: String?, millilitres: Boolean): String? {
        // Input can be incomplete while the person types. The stored-record reader stays strict.
        val n = try { storedDecimal(amount?.let(::JsonPrimitive)) } catch (_: IllegalArgumentException) { return null }
            ?: return null
        return n.takeUnless { it.startsWith("-") || it == "0" }?.let { if (millilitres) SoilNumbers.divide(it, "1000") else it }
    }
    fun canSaveBatch(busy: Boolean, litres: String?, day: LocalDate, today: LocalDate) =
        !busy && day <= today && litres(litres, false) != null
    fun copyName(name: String?, monthAndYear: String) = DotNetText.trim(name.orEmpty()) + " (" + monthAndYear + ")"
    fun ingredientName(value: String?, fallback: String) = DotNetText.trim(value.orEmpty()).ifEmpty { fallback }
    fun editRows(draft: JsonObject, rows: List<JsonElement>) = replace(draft, "ingredients", JsonArray(rows))
    fun add(draft: JsonObject, name: String?): JsonObject = editRows(draft, rows(draft) + buildJsonObject { put("name", name.orEmpty()) })
    fun move(draft: JsonObject, index: Int, offset: Int): JsonObject {
        require(offset == 1 || offset == -1)
        val rows = rows(draft).toMutableList()
        if (index !in rows.indices || index + offset !in rows.indices) return draft
        rows.add(index + offset,rows.removeAt(index))
        return editRows(draft, rows)
    }
    fun remove(draft: JsonObject, index: Int): JsonObject = editRows(draft,rows(draft).toMutableList().apply { removeAt(index) })
    internal fun rows(draft: JsonObject) = draft.webField("ingredients")?.jsonArray ?: JsonArray(emptyList())
    internal fun replace(d: JsonObject, field: String, value: JsonElement): JsonObject {
        val keys = d.keys.filter { it.isWebField(field) }
        return JsonObject(d.filterKeys { it !in keys.dropLast(1) } + ((keys.lastOrNull() ?: field) to value))
    }
    fun problems(mix: SoilMixDraft, tidy: Boolean = true) = buildList {
        if (DotNetText.trim(mix.name.orEmpty()).isEmpty()) add(SoilFormProblem.NeedsName)
        if (mix.named.isEmpty()) add(SoilFormProblem.NeedsIngredient)
        val amounts = if (tidy) mix.named else mix.ingredients
        if ((!tidy || mix.unit != "None") && amounts.any { it.amount?.startsWith("-") == true }) add(SoilFormProblem.NegativeAmount)
    }
}

/** Action adapters for a page requiring Edit access. Reading or opening a sheet never changes stock. */
class SoilMixPageActions(private val context: WriteContext, role: CollectionRole) {
    init { require(role == CollectionRole.Editor) }
    val batch = SoilBatchWrites(context,role)
    private val feed = FeedWrites(context,role)
    private val stock = StockWrites(context,role)
    fun save(draft: JsonObject, opened: RawRecord? = null) = feed.save(FeedCatalogue.SoilMix, draft, opened)
    fun saveAsNew(draft: JsonObject, monthAndYear: String) = save(SoilMixPageRules.replace(SoilMixPageRules.replace(
        draft, "name", JsonPrimitive(SoilMixPageRules.copyName(draft.text("name"), monthAndYear))), "retiredOn", JsonNull))
    fun deleteMix(mix: RawRecord?) = feed.delete(FeedCatalogue.SoilMix, mix)
    // The repository validates these two changes, but the web does not run Tidy on unrelated fields.
    private fun checked(mix: RawRecord) {
        require(mix.key.space == context.space && mix.key.kind == "soilMixes" && mix.live(context))
        mix.checkSoilInput(context.zone)
        require(SoilMixPageRules.problems(SoilMixDraft(mix.data), tidy=false).isEmpty())
    }
    fun toggleRetired(mix: RawRecord, today: LocalDate): app.stikling.core.today.RecordWrite.Edit {
        checked(mix)
        return edit(mix,buildJsonObject { put("retiredOn", if (mix.data.text("retiredOn") == null) JsonPrimitive(today.toString()) else JsonNull) },context)
    }
    fun saveLinks(mix: RawRecord, selected: List<String?>): app.stikling.core.today.RecordWrite.Edit {
        checked(mix)
        val rows = SoilMixPageRules.rows(mix.data).mapIndexed { i,r ->
            if (i >= selected.size) r else {
                val wanted = selected[i]?.let { requireNotNull(guid(it)) }
                if (r.jsonObject.idAt("supplyId") == wanted) r
                else SoilMixPageRules.replace(r.jsonObject, "supplyId", wanted.j())
            }
        }
        return edit(mix,buildJsonObject { put("ingredients",JsonArray(rows)) },context)
    }
    /** The caller passes only checked rows. A null or zero amount does not remove any stock. */
    fun confirmStock(mixingId: String, day: LocalDate, chosen: List<Pair<String,String?>>, entries: List<RawRecord>) =
        stock.takeOff(mixingId,chosen.map { (id,amount) ->
            SupplyTakeoff(id,storedDecimal(amount?.let(::JsonPrimitive))?.let { wireJson.parseToJsonElement(it).jsonPrimitive })
        },entries,day)
}
