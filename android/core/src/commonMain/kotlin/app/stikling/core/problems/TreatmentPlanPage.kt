package app.stikling.core.problems

import app.stikling.core.feeds.*
import app.stikling.core.measurements.EMPTY
import app.stikling.core.model.displayNameOrder
import app.stikling.core.storage.webField
import app.stikling.core.measurements.idAt
import app.stikling.core.measurements.text
import app.stikling.core.model.DotNetText
import app.stikling.core.model.PlanStep
import app.stikling.core.moving.integerText
import app.stikling.core.plantform.formText
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.serialization.json.*

internal fun treatmentOrder(language: String) = displayNameOrder(language.substringBefore('-').equals("da", true))
internal fun JsonObject.planInt(name: String): Int? = webField(name)?.takeUnless { it == JsonNull }?.let {
    requireNotNull(it.integerText().toIntOrNull()) { "Cannot read $name." }
}
// NumberStyles.Integer accepts ASCII whitespace and trailing NULs. The JSON reader does not.
private val formInteger = Regex("[+-]?[0-9]+")
private fun String?.planFormInt(): Int? = this?.trimEnd('\u0000')?.trim { it == ' ' || it in '\t'..'\r' }
    ?.takeIf(formInteger::matches)?.toIntOrNull()
// The web initializes an absent step id on deserialization. Explicit null and malformed ids fail.
internal fun JsonObject.planStepId(): String = if (webField("id") == null) PlanStep().id else requireNotNull(idAt("id"))

internal fun JsonObject.planList(name: String): List<JsonObject> = webField(name)?.let { it.jsonArray.map(JsonElement::jsonObject) }.orEmpty()
internal fun String?.planJson(): JsonElement = this?.let(::JsonPrimitive) ?: JsonNull

data class TreatmentPlanChoice(val id: String, val name: String?, val ingredients: List<JsonObject>, val method: String?, val waitDays: Int?)
data class TreatmentStep(val id: String, val daysAfter: Int, val what: String?, val recipeId: String?, val notes: String?, val original: JsonObject = JsonObject(emptyMap())) {
    fun label(recipes: List<TreatmentPlanChoice>): String? {
        val recipe = recipes.firstOrNull { it.id == recipeId }
        // A matched recipe whose name is empty displays the generic step, not the older typed text.
        return formText(if (recipe == null) what else recipe.name)
    }
    fun pick(recipe: TreatmentPlanChoice) = if (recipeId == recipe.id) copy(recipeId = null)
        else copy(recipeId = recipe.id, what = recipe.name?.let(DotNetText::trim))
    fun type(value: String?, recipes: List<TreatmentPlanChoice>) = copy(what = value,
        recipeId = recipeId?.takeIf { id -> recipes.find { it.id == id }?.name?.let(DotNetText::trim) == value?.let(DotNetText::trim) })
    fun days(value: String?) = copy(daysAfter = value.planFormInt() ?: daysAfter)
    internal fun wire(): JsonObject = JsonObject(original.filterKeys { k -> listOf("id","daysAfter","what","recipeId","notes").none { it.isWebField(k) } } + buildJsonObject {
        put("id",id); put("daysAfter",daysAfter); put("what",what.planJson()); put("recipeId",recipeId.planJson()); put("notes",notes.planJson())
    })
}

enum class PlanIssue { NeedsName, RepeatTooShort, NeedsStep, StepsApart, NeedsWhat, DurationTooLong }
data class TreatmentPlanDraft(val name: String?, val notes: String?, val steps: List<TreatmentStep>, val repeatAfterDays: Int?) {
    fun errors(): List<PlanIssue> = buildList {
        if (formText(name) == null) add(PlanIssue.NeedsName)
        if ((repeatAfterDays ?: 1) < 1) add(PlanIssue.RepeatTooShort)
        if (steps.isEmpty()) add(PlanIssue.NeedsStep) else {
            if (steps.first().daysAfter != 0 || steps.drop(1).any { it.daysAfter < 1 }) add(PlanIssue.StepsApart)
            if (steps.any { formText(it.what) == null && it.recipeId == null }) add(PlanIssue.NeedsWhat)
            if (summary.durationOutOfRange) add(PlanIssue.DurationTooLong)
        }
    }
    /** The screen formats these numbers using the matching singular and plural resources. */
    val summary: PlanSummary get() {
        val days = steps.sumOf { it.daysAfter.toLong() }
        val invalid = days !in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()
        return PlanSummary(steps.size, days.takeIf { !invalid && it > 0 }?.toInt(),
            repeatAfterDays?.takeIf { it > 0 }, invalid)
    }
    fun addStep(id: String) = copy(steps = steps + TreatmentStep(id, if (steps.isEmpty()) 0 else 7,null,null,null))
    fun repeat(on: Boolean) = copy(repeatAfterDays = if (!on) null else steps.lastOrNull()?.daysAfter?.takeIf { steps.size > 1 && it > 0 } ?: 4)
    fun repeatDays(value: String?) = copy(repeatAfterDays = value.planFormInt() ?: repeatAfterDays)
    fun move(index: Int, delta: Int): TreatmentPlanDraft {
        require(delta == -1 || delta == 1)
        val next = steps.toMutableList()
        if (index in next.indices && index+delta in next.indices) next.add(index+delta,next.removeAt(index))
        return fixed(next)
    }
    fun remove(index: Int) = fixed(steps.toMutableList().apply { removeAt(index) })
    private fun fixed(list: List<TreatmentStep>) = copy(steps = list.mapIndexed { i,s -> when {
        i == 0 -> s.copy(daysAfter = 0)
        s.daysAfter < 1 -> s.copy(daysAfter = 7)
        else -> s
    } })
    fun save(context: WriteContext, role: CollectionRole, original: RawRecord? = null): RecordWrite {
        require(!summary.durationOutOfRange) { "The total plan duration cannot be represented." }
        return FeedWrites(context,role).save(FeedCatalogue.TreatmentPlan,buildJsonObject {
            put("name",name.planJson()); put("notes",notes.planJson()); put("steps",JsonArray(steps.map { it.wire() }))
            put("repeatAfterDays",JsonPrimitive(repeatAfterDays))
        },original?.withLegacyStepComparisonIds())
    }
    companion object {
        fun start(id: String) = TreatmentPlanDraft(null,null,emptyList(),null).addStep(id)
        fun read(data: JsonObject) = TreatmentPlanDraft(data.text("name"),data.text("notes"),data.planList("steps").map {
            val days = if (it.webField("daysAfter") == null) 0 else requireNotNull(it.planInt("daysAfter"))
            TreatmentStep(it.planStepId(),days,it.text("what"),it.idAt("recipeId"),it.text("notes"),it)
        },data.planInt("repeatAfterDays"))
    }
}
// FeedWrites compares the original typed form before constructing the edit. A legacy step
// has no persisted id to compare, so give that comparison-only copy the empty GUID. The loaded
// draft keeps its own non-empty generated id, so saving writes that id through FeedWrites.
// This does not write or otherwise mutate the original record.
private fun RawRecord.withLegacyStepComparisonIds(): RawRecord {
    val steps = data.planList("steps")
    if (steps.none { it.webField("id") == null }) return this
    val field = data.keys.last { it.isWebField("steps") }
    val comparison = JsonArray(steps.map {
        if (it.webField("id") == null) JsonObject(it + ("id" to JsonPrimitive(EMPTY))) else it
    })
    return edit(listOf(JsonEdit.Set(listOf(JsonStep.Field(field)), comparison)))
}
data class PlanSummary(val steps: Int, val days: Int?, val repeats: Int?, val durationOutOfRange: Boolean = false)
data class TreatmentPlanEntry(val raw: RawRecord, val draft: TreatmentPlanDraft) {
    fun delete(context: WriteContext, role: CollectionRole) = FeedWrites(context,role).delete(FeedCatalogue.TreatmentPlan,raw)
}
data class TreatmentPlanPage(val plans: List<TreatmentPlanEntry>, val recipes: List<TreatmentPlanChoice>, val canEdit: Boolean)
class TreatmentPlanLoader(private val store: RecordStore, private val space: RecordSpace) {
    internal suspend fun recipes(language: String): List<TreatmentPlanChoice> {
        val order = treatmentOrder(language)
        return store.list(space,"treatmentRecipes").filter { it.data.text("deletedAt") == null }.map { row ->
            // Use the catalogue reader so typed amounts, dose units and unknown ingredient fields are retained.
            val data = feedForm("treatmentRecipes",row.data,emptyMap(),false)
            TreatmentPlanChoice(row.key.id,data.text("name"),data.planList("ingredients"),data.text("method"),data.planInt("daysBeforeEating"))
        }.sortedWith(compareBy(nullsFirst(order)) { it.name })
    }
    suspend fun load(role: CollectionRole, language: String): TreatmentPlanPage {
        val plans = store.list(space,"treatmentPlans").filter { it.data.text("deletedAt") == null }
            .map { TreatmentPlanEntry(it,TreatmentPlanDraft.read(it.data)) }
            .sortedWith(compareBy(nullsFirst(treatmentOrder(language))) { it.draft.name })
        return TreatmentPlanPage(plans,recipes(language),role == CollectionRole.Editor)
    }
}
