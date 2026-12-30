package app.stikling.catalogue

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import app.stikling.R
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditUnit
import app.stikling.core.feeds.SoilFormProblem
import app.stikling.core.storage.webField
import app.stikling.edits.EditWords
import app.stikling.edits.NewerVersion
import kotlinx.serialization.json.*

/** The question lives directly above Save, just as on the web. It is not a generic retry:
 * a choice is good only for the two values actually shown, and a deleted row never comes back silently. */
@Composable
internal fun EditSave(ui: GardenUi, label: Int, enabled: Boolean, more: @Composable () -> Unit = {},
                      save: (EditAnswers) -> Unit) {
    val question = ui.model.question
    if (ui.source.isNotEmpty() && question.form == ui.request) {
        NewerVersion(question, GardenWords(LocalContext.current, ui), enabled,
            onBringBack = { save(question.answers) }, onLeave = ui::skip)
    }
    FormButtons {
        CataloguePrimary(label, enabled) { save(question.answers) }
        more()
    }
}

private class GardenWords(private val context: Context, private val ui: GardenUi) : EditWords {
    private fun text(id: Int) = context.getString(id)
    override fun heading(unit: EditUnit) = text(when (unit.fields.first()) {
        "name" -> R.string.plant_form_name
        "notes" -> R.string.plant_page_notes
        "kind" -> R.string.feeds_what_it_is
        "defaultDose" -> R.string.feeds_product_usual_dose
        "nutrients" -> R.string.feeds_whats_in_it
        "products" -> R.string.feeds_feeds_what_goes_in
        "ingredients" -> if (ui.op == "links") R.string.soil_mixes_link_action else R.string.feeds_recipes_whats_in_it
        "keepsMonths" -> R.string.feeds_recipes_keeps
        "method" -> R.string.feeds_recipes_how_to_use
        "daysBeforeEating" -> R.string.problems_treat_days_before_eating
        "retiredOn" -> R.string.soil_mixes_mixes_no_longer_mixed
        else -> R.string.feeds_save_changes
    })
    private fun name(s: String) = when(s) {
        "Fertiliser" -> text(R.string.feeds_product_fertiliser)
        "Stimulant" -> text(R.string.feeds_product_stimulant)
        "Silica" -> text(R.string.feeds_product_silica)
        "CalMag" -> text(R.string.feeds_product_cal_mag)
        "Ph" -> text(R.string.feeds_product_ph)
        "Other" -> text(R.string.plant_page_feed_other)
        "Millilitres" -> text(R.string.supplies_stock_unit_short_millilitres)
        "Litres" -> text(R.string.supplies_stock_unit_short_litres)
        "Grams" -> text(R.string.plant_page_grams)
        "Drops" -> text(R.string.plant_page_drops)
        "Parts" -> text(R.string.soil_mixes_mix_parts)
        "Percent" -> text(R.string.soil_mixes_mix_percent)
        "None" -> text(R.string.soil_mixes_mix_no_amounts)
        "Nitrogen" -> "N"; "Phosphorus" -> "P"; "Potassium" -> "K"; "Calcium" -> "Ca"
        "Magnesium" -> "Mg"; "Sulphur" -> "S"; "Silicon" -> "Si"; "Iron" -> "Fe"
        "Manganese" -> "Mn"; "Zinc" -> "Zn"; "Boron" -> "B"; "Copper" -> "Cu"; "Molybdenum" -> "Mo"
        else -> s
    }
    private fun valueOf(key: String, e: JsonElement?): String? = when (e) {
        null, JsonNull -> null
        is JsonPrimitive -> when {
            key == "supplyId" -> ui.data.soil?.supplies?.firstOrNull { it.id.equals(e.content,true) }?.name ?: e.content
            key == "perUnit" -> name(displayWaterUnit(e.content))
            key == "unit" && ui.owner.page != app.stikling.core.feeds.FeedCatalogue.SoilMix -> name(displayDoseUnit(e.content))
            key in setOf("kind","unit","nutrient") -> name(e.content)
            key == "retiredOn" -> ui.day(e.content)
            key in setOf("amount","per","percent","defaultDose") && ui.language.substringBefore('-') == "da" -> e.content.replace('.', ',')
            else -> e.content
        }
        is JsonArray -> e.mapNotNull { valueOf(key,it) }.joinToString("\n").ifBlank { null }
        is JsonObject -> listOf("name","nutrient","percent","amount","unit","per","perUnit","supplyId")
            .mapNotNull { k -> valueOf(k,e.webField(k))?.let { if(k=="percent") "$it %" else it } }
            .joinToString(" ").ifBlank { null }
    }

    override fun value(unit: EditUnit, values: JsonObject): String? =
        unit.fields.mapNotNull { k -> valueOf(k,values[k])?.let {
            if(k=="daysBeforeEating") text(R.string.problems_treat_days_before_eating)+": "+it else it
        } }.joinToString(" · ").ifBlank { null }

    override fun reason(reason: Any): String = when (reason) {
        SoilFormProblem.NeedsName -> text(R.string.soil_mixes_mix_needs_name)
        SoilFormProblem.NeedsIngredient -> text(R.string.soil_mixes_mix_needs_ingredient)
        SoilFormProblem.NegativeAmount -> text(R.string.soil_mixes_mix_amount_negative)
        else -> {
            val id = validationMessage(reason.toString())
            if (id == R.string.feeds_product_number_error || id == R.string.measure_not_a_number)
                context.getString(id, reason.toString().substringAfter(':',text(R.string.crosses_seeds_crosses_lot_amount)))
            else text(id)
        }
    }
}
