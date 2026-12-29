package app.stikling.treatments

import app.stikling.R
import app.stikling.core.edits.EditUnit
import app.stikling.core.problems.IngredientRead
import app.stikling.edits.EditWords
import app.stikling.problems.ProblemWords
import kotlinx.serialization.json.*

internal class TreatmentWords(private val words: ProblemWords) : EditWords {
    override fun heading(unit: EditUnit) = words.text(when (unit.fields.first()) {
        "name" -> R.string.plant_form_name
        "steps" -> R.string.treatment_plans_plans_steps
        "repeatAfterDays" -> R.string.treatment_plans_plans_repeat_days
        "notes" -> R.string.ci_notes
        else -> R.string.treatment_plans_round_what
    })

    override fun value(unit: EditUnit, values: JsonObject): String? {
        fun JsonObject.text(name: String) = (field(name) as? JsonPrimitive)?.contentOrNull
        return when (val name = unit.fields.first()) {
            "steps" -> (values[name] as? JsonArray)?.mapIndexed { i, item ->
                val step = item.jsonObject
                val delay = step.text("daysAfter")?.toIntOrNull()?.takeIf { it > 0 }
                words.joined("${i + 1}. " + (step.text("what")?.takeIf { it.isNotBlank() } ?: words.text(R.string.problems_case_step)),
                    delay?.let { words.plural(R.plurals.problems_duration_day, it) }, step.text("notes"))
            }?.joinToString("\n")
            "recipeId" -> words.joined(values.text("what"), values.text("method"),
                (values["ingredients"] as? JsonArray)?.joinToString(" · ") { words.ingredient(it.jsonObject.asIngredient()) },
                values.text("daysBeforeEating")?.let { words.text(R.string.problems_treat_days_before_eating) + " " + it })
                .ifBlank { null }
            else -> values.text(name)
        }
    }

    override fun reason(reason: Any) = words.text(R.string.problems_app_save_failed)
}

internal fun JsonObject.asIngredient(): IngredientRead {
    fun value(key: String) = (field(key) as? JsonPrimitive)?.contentOrNull
    return IngredientRead(value("name").orEmpty(), value("amount"), value("unit") ?: "Millilitres",
        value("per") ?: "1", value("perUnit") ?: "Litres")
}
