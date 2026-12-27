package app.stikling.batchform

import app.stikling.R
import app.stikling.core.edits.EditUnit
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.core.plantform.PlantFormError
import app.stikling.core.propagations.OtherParent
import app.stikling.core.propagations.PotUpSheetRules
import app.stikling.edits.EditWords
import app.stikling.plantform.FormUi
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** What the question about a newer version calls the parts of a propagation, which is what the form calls them. */
internal class BatchFormWords(
    private val text: BatchFormText, private val ui: FormUi,
    /** A parent that was typed in the form, which isn't among the plants yet. */
    private val otherParent: OtherParent?,
) : EditWords {
    override fun heading(unit: EditUnit) = heading(unit.fields.first())

    private fun heading(field: String): String = when (field) {
        "cormSizeMm" -> text.text(R.string.batch_form_corm_size, text.smallUnit)
        else -> text.text(when (field) {
            "genus" -> R.string.plant_form_name
            "nickname" -> R.string.plant_form_nickname
            "collectionNumber" -> R.string.plant_form_number
            "parentPlantId" -> R.string.plant_form_from
            "type" -> R.string.batch_form_type
            "medium" -> R.string.plant_form_grows_in
            "container" -> R.string.prop_container
            "placeId" -> R.string.batch_form_where
            "startedOn" -> R.string.batch_form_started_on
            "initialCount" -> R.string.batch_form_how_many
            "pottedUpCount" -> R.string.prop_tl_kind_potted_up
            "givenAwayCount" -> R.string.prop_tl_kind_gave_away
            "failedCount" -> R.string.prop_stage_failed
            "splitOffCount" -> R.string.batch_form_split_off
            "spareCount" -> R.string.batch_form_spare
            "stage" -> R.string.act_how_far
            "rootedOn" -> R.string.act_rooted_on
            "firstRootOn" -> R.string.prop_first_root
            "firstLeafOn" -> R.string.prop_first_leaf
            "seedsGerminated" -> R.string.batch_form_came_up
            "firstGerminatedOn" -> R.string.batch_form_first_up
            "waterChangeDays" -> R.string.batch_form_water_change
            "driedForHours" -> R.string.batch_form_dry_how_long
            "experiment" -> R.string.batch_form_experiment
            "arrivedIn" -> R.string.plant_form_arrival_how
            "arrivalNote" -> R.string.plant_form_arrival_note
            "sitterNote" -> R.string.plant_form_sitter_note
            "notes" -> R.string.batch_form_about
            // The rest can't be changed in the form, so there is nothing to ask about
            else -> R.string.batch_form_progress
        })
    }

    override fun value(unit: EditUnit, values: JsonObject): String? {
        val form = PlantFormDraft("", false, values, values)
        return when (val field = unit.fields.first()) {
            "genus" -> name(form)
            "parentPlantId" -> from(form)
            "type" -> type(form)
            "medium" -> medium(form)
            "placeId" -> place(values)
            "stage" -> text.stage(form.choice(field), seed = ui.draft.choice("type") == "Seed")
            "driedForHours" -> form.whole(field)?.let(text::dried)
            "arrivedIn" -> form.choice(field)?.let { text.choice(field, it) }
            else -> if (field.endsWith("On")) day(form.day(field)) else plain(values, field)
        }
    }

    override fun reason(reason: Any) = text.problem(reason as PlantFormError, emptyList())

    private fun plain(values: JsonObject, field: String) = (values[field] as? JsonPrimitive)?.contentOrNull
    private fun day(day: LocalDate?) = day?.let { ui.days.picked(it, ui.today) }
    private fun part(field: String, value: String?) = value?.let { text.text(R.string.prop_pair, heading(field), it) }
    private fun joined(vararg parts: String?) = parts.filterNot { it.isNullOrBlank() }.joinToString(" · ").ifEmpty { null }

    private fun name(form: PlantFormDraft): String? {
        val named = listOf("genus", "species", "cultivar", "nameQualifier").any { form.text(it).isNotBlank() }
        return joined(if (named) ui.names.plant(form.plant).text else null, form.text("nameNote"))
    }

    private fun from(form: PlantFormDraft): String? {
        val parent = form.choice("parentPlantId") ?: return form.choice("seller")
        val name = ui.choices.plants.firstOrNull { it.plant.id == parent }?.let { ui.names.plant(it.plant).text }
            ?: otherParent?.takeIf { it.id == parent }?.name ?: text.text(R.string.newer_not_here)
        return joined(name, if (form.flag("parentIsGuess")) text.text(R.string.plant_form_parent_guess) else null)
    }

    private fun type(form: PlantFormDraft): String? {
        val type = form.choice("type") ?: "Cutting"
        return joined(text.type(type),
            part("seedsGerminated", form.whole("seedsGerminated")?.toString()).takeIf { type == "Seed" },
            part("firstGerminatedOn", day(form.day("firstGerminatedOn"))).takeIf { type == "Seed" },
            part("cormSizeMm", text.box(form, "cormSizeMm").ifEmpty { null }).takeIf { type == "Corm" })
    }

    private fun medium(form: PlantFormDraft): String? {
        val medium = form.choice("medium") ?: "Water"
        val mix = form.choice("soilMixId").takeIf { medium == "Soil" } ?: return text.medium(medium)
        val batch = form.choice("soilBatchId")
        val mixed = batch?.let { id ->
            PotUpSheetRules.soilBatches(mix, id, ui.choices.soilBatches, ui.choices.mixings, TimeZone.currentSystemDefault()).firstOrNull { it.id == id }
        }
        return joined(text.medium(medium), ui.choices.mixes.firstOrNull { it.id == mix }?.name ?: text.text(R.string.newer_not_here),
            mixed?.let { text.text(R.string.act_potup_batch_chip, text.batchDay(it.mixedOn), text.litres(it.litres)) })
    }

    private fun place(values: JsonObject): String? {
        plain(values, "newRoom")?.let { return it }
        val id = plain(values, "placeId") ?: return text.text(R.string.act_potup_no_room)
        return joined(ui.records.places.nameOf(id) ?: text.text(R.string.newer_not_here), plain(values, "newSpot"))
    }
}
