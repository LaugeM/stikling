package app.stikling.treatments

import app.stikling.core.problems.*
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

internal fun treatmentId() = Uuid.random().toString()

/** Text controls, including incomplete numbers, survive the phone being turned or the process stopping. */
@Serializable
internal data class PlanBox(
    val id: String, val original: String?, val name: String, val notes: String, val steps: List<StepBox>,
    val repeat: Boolean, val repeatDays: String,
) {
    fun draft() = TreatmentPlanDraft(name, notes, steps.map(StepBox::step),
        if (repeat) number(repeatDays) else null)
    fun withSteps(next: List<StepBox>) = copy(steps = next.mapIndexed { i, step ->
        when {
            i == 0 -> step.copy(days = "0")
            // Incomplete or invalid text on another step is still the person's draft.
            // Only a parsed interval below one gets the web's default after reordering.
            integer(step.days)?.let { it < 1 } == true -> step.copy(days = "7")
            else -> step
        }
    })
    companion object {
        fun start(row: TreatmentPlanEntry? = null): PlanBox {
            val model = row?.draft ?: TreatmentPlanDraft.start(treatmentId())
            return PlanBox(row?.raw?.key?.id ?: treatmentId(), row?.raw?.json, model.name.orEmpty(), model.notes.orEmpty(),
                model.steps.map(StepBox::from), model.repeatAfterDays != null, model.repeatAfterDays?.toString().orEmpty())
        }
    }
}

private fun integer(s: String) = s.trim().takeIf { Regex("[+-]?[0-9]+").matches(it) }?.toIntOrNull()
private fun number(s: String) = integer(s) ?: -1

@Serializable
internal data class StepBox(val id: String, val days: String, val what: String, val recipe: String?, val note: String,
    val original: JsonObject) {
    fun step() = TreatmentStep(id, number(days), what, recipe, note, original)
    companion object {
        fun from(s: TreatmentStep) = StepBox(s.id, s.daysAfter.toString(), s.what.orEmpty(), s.recipeId, s.notes.orEmpty(), s.original)
    }
}

/** The recipe shown or picked, not a reference to a later catalogue revision. */
@Serializable
internal data class RecipeBox(
    val id: String, val name: String?, val ingredients: List<JsonObject>, val method: String?, val waitDays: Int?,
) {
    fun choice() = TreatmentPlanChoice(id, name, ingredients, method, waitDays)
    companion object {
        fun from(choice: TreatmentPlanChoice) = RecipeBox(choice.id, choice.name, choice.ingredients, choice.method, choice.waitDays)
    }
}

@Serializable
internal data class RoundBox(
    val id: String, val base: JsonObject, val original: String?, val pick: String?, val what: String, val notes: String,
    val recipeChanged: Boolean = false, val noteChanged: Boolean = false, val displayedRecipe: RecipeBox? = null,
    /** The records named with an @ in the notes, and whether the picker changed them. */
    val picked: List<JsonObject> = emptyList(), val pickChanged: Boolean = false,
) {
    val dirty get() = recipeChanged || noteChanged || pickChanged
    companion object {
        fun from(page: TreatmentChecklistPage): RoundBox {
            val e = page.entry
            return RoundBox(e.id, e.fields, e.original?.json, e.recipeId, e.typedWhat.orEmpty(), e.notes.orEmpty(),
                displayedRecipe = page.picked?.let(RecipeBox::from), picked = e.picked)
        }
    }
}
