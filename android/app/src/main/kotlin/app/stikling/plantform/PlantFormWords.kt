package app.stikling.plantform

import app.stikling.R
import app.stikling.core.edits.EditUnit
import app.stikling.core.fields.FieldKind
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.core.plantform.PlantFormError
import app.stikling.core.propagations.PotUpSheetRules
import app.stikling.core.today.GoodMonthKind
import app.stikling.edits.EditWords
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** What the question about a newer version calls the parts of a plant, which is what the form calls them. */
internal class PlantFormWords(private val text: PlantFormText, private val ui: FormUi) : EditWords {
    override fun heading(unit: EditUnit): String = when (val field = unit.fields.first()) {
        "ownFields" -> ui.choices.fields.firstOrNull { it.id == unit.key }?.name ?: text.text(R.string.plant_form_fields)
        "goodMonths" -> GoodMonthKind.entries.firstOrNull { it.name == unit.key }?.let(text::months) ?: text.text(R.string.plant_form_good_months)
        else -> heading(field)
    }

    private fun heading(field: String): String = when (field) {
        "reservoirFillCm" -> text.text(R.string.plant_form_fill, text.lengthUnit)
        "dryWeightGrams" -> text.text(R.string.plant_form_weight_dry, text.weightUnit)
        "wateredWeightGrams" -> text.text(R.string.plant_form_weight_wet, text.weightUnit)
        else -> text.text(when (field) {
            "genus" -> R.string.plant_form_name
            "nickname" -> R.string.plant_form_nickname
            "collectionNumber" -> R.string.plant_form_number
            "placeId" -> R.string.plant_form_lives
            "origin" -> R.string.plant_form_how_got
            "raisedAs" -> R.string.plant_form_how_raised
            "parentPlantId" -> R.string.plant_form_parent
            "livesElsewhere" -> R.string.plant_form_elsewhere
            "seller" -> R.string.plant_form_seller
            "pricePaid" -> R.string.plant_form_price
            "acquiredOn" -> R.string.plant_form_when
            "light" -> R.string.plant_form_light_stands
            "likesLight" -> R.string.plant_form_likes_light
            "likesWater" -> R.string.plant_form_water
            "likesHumidity" -> R.string.plant_form_humidity
            "growingSeason" -> R.string.plant_form_season
            "lowestTemperature" -> R.string.plant_form_lowest
            "eatsIt" -> R.string.plant_form_eats
            "medium" -> R.string.plant_form_grows_in
            "innerPotId" -> R.string.plant_form_pot
            "outerPotId" -> R.string.plant_form_outer
            "count" -> R.string.plant_form_count
            "wateringReminder" -> R.string.plant_form_remind
            "waterAt" -> R.string.plant_form_water_at
            "waterBy" -> R.string.plant_form_water_by
            "waterType" -> R.string.plant_form_water_type
            "wateringFeedId" -> R.string.plant_form_feed
            "quarantinedSince" -> R.string.plant_form_quarantine
            "quarantineDays" -> R.string.plant_form_quarantine_length
            "spare" -> R.string.plant_form_swap_offered
            "tags" -> R.string.plant_form_tags
            "needsAHand" -> R.string.plant_form_hand
            "traits" -> R.string.plant_form_traits
            "arrivedIn" -> R.string.plant_form_arrival
            "arrivalProblems" -> R.string.plant_form_arrival_wrong
            "arrivalNote" -> R.string.plant_form_arrival_note
            "sitterNote" -> R.string.plant_form_sitter_note
            "notes" -> R.string.plant_form_about
            // The rest can't be changed in the form, so there is nothing to ask about
            else -> R.string.plant_form_more
        })
    }

    override fun value(unit: EditUnit, values: JsonObject): String? {
        val form = PlantFormDraft("", false, values, values)
        return when (val field = unit.fields.first()) {
            "ownFields" -> plain(values, field)?.let { ownField(unit.key, it) }
            "goodMonths" -> (values[field] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.toIntOrNull() }?.ifEmpty { null }?.let(text::months)
            "genus" -> name(form)
            "placeId" -> place(values)
            "origin" -> text.origin(form.origin)
            "parentPlantId" -> parent(form)
            "livesElsewhere" -> joined(yes(form.flag(field)), form.choice("livesWith").takeIf { form.flag(field) })
            "acquiredOn" -> form.choice(field)?.let { ui.days.acquired(it, ui.today) ?: it }
            "growingSeason" -> joined(form.choice(field)?.let { text.choice(field, it) }, form.choice("restHow")?.let { text.choice("restHow", it) })
            "lowestTemperature" -> number(form, field)?.let { "$it ${text.degrees}" }
            "medium" -> medium(form)
            "innerPotId" -> pot(form, field)
            "outerPotId" -> outerPot(form)
            "wateringFeedId" -> feed(form)
            "dryWeightGrams" -> joined(part(field, number(form, field)), part("wateredWeightGrams", number(form, "wateredWeightGrams")))
            "quarantinedSince" -> joined(form.day(field)?.let { ui.days.picked(it, ui.today) },
                part("quarantineDays", form.whole("quarantineDays")?.toString()).takeIf { form.inQuarantine })
            "eatsIt", "wateringReminder" -> yes(form.flag(field))
            "pricePaid", "count", "waterAt" -> number(form, field)
            "raisedAs", "light", "likesLight", "likesWater", "likesHumidity", "waterBy", "waterType", "spare", "arrivedIn" ->
                form.choice(field)?.let { text.choice(field, it) }
            "tags", "needsAHand", "traits" -> form.names(field).joinToString(", ")
            "arrivalProblems" -> form.names(field).joinToString(", ") { text.choice(field, it) }
            else -> plain(values, field)
        }
    }

    override fun reason(reason: Any) = text.problem(reason as PlantFormError, ui.choices.fields)

    private fun plain(values: JsonObject, field: String) = (values[field] as? JsonPrimitive)?.contentOrNull
    private fun number(form: PlantFormDraft, field: String) = text.box(form, field).ifBlank { null }
    private fun yes(on: Boolean) = text.text(if (on) R.string.newer_yes else R.string.newer_no)
    private fun part(field: String, value: String?) = value?.let { text.text(R.string.prop_pair, heading(field), it) }
    private fun joined(vararg parts: String?) = parts.filterNot { it.isNullOrBlank() }.joinToString(" · ").ifEmpty { null }
    private val missing get() = text.text(R.string.newer_not_here)

    private fun ownField(id: String?, value: String): String {
        val field = ui.choices.fields.firstOrNull { it.id == id } ?: return value
        if (field.kind == FieldKind.Date) return runCatching { LocalDate.parse(value) }.getOrNull()?.let { ui.days.date(it, ui.today) } ?: value
        return if (field.several) field.picks(value).joinToString(", ") else field.boxed(value, text.danish)
    }

    private fun name(form: PlantFormDraft): String? {
        val named = listOf("genus", "species", "cultivar", "nameQualifier").any { form.text(it).isNotBlank() }
        return joined(if (named) ui.names.plant(form.plant).text else null, form.text("nameNote"))
    }

    private fun place(values: JsonObject): String? {
        plain(values, "newRoom")?.let { return it }
        val id = plain(values, "placeId") ?: return text.text(R.string.act_potup_no_room)
        return joined(ui.records.places.nameOf(id) ?: missing, plain(values, "newSpot"))
    }

    private fun parent(form: PlantFormDraft): String? {
        val parent = form.choice("parentPlantId") ?: return null
        return joined(ui.choices.plants.firstOrNull { it.plant.id == parent }?.let { ui.names.plant(it.plant).text } ?: missing,
            if (form.flag("parentIsGuess")) text.text(R.string.plant_form_parent_guess) else null)
    }

    private fun medium(form: PlantFormDraft): String? {
        val mix = form.choice("soilMixId") ?: return text.medium(form.medium)
        val batch = form.choice("soilBatchId")
        val mixed = batch?.let { id ->
            PotUpSheetRules.soilBatches(mix, id, ui.choices.soilBatches, ui.choices.mixings, TimeZone.currentSystemDefault()).firstOrNull { it.id == id }
        }
        return joined(text.medium(form.medium), ui.choices.mixes.firstOrNull { it.id == mix }?.name ?: missing,
            mixed?.let { text.text(R.string.act_potup_batch_chip, text.batchDay(it.mixedOn), text.litres(it.litres)) })
    }

    private fun pot(form: PlantFormDraft, field: String) = form.choice(field)?.let { ui.potName(it) ?: missing }

    private fun outerPot(form: PlantFormDraft) = joined(pot(form, "outerPotId"),
        text.text(R.string.plant_form_outer_water).takeIf { form.flag("waterInOuterPot") },
        when (form.outerWatering) {
            null -> null
            "Wick" -> text.text(R.string.plant_form_outer_wick)
            else -> text.text(R.string.plant_form_outer_stands)
        },
        part("reservoirFillCm", number(form, "reservoirFillCm")))

    private fun feed(form: PlantFormDraft): String? {
        val feed = form.choice("wateringFeedId") ?: return text.text(R.string.plant_form_feed_off)
        val often = when (form.whole("wateringFeedEvery") ?: 1) {
            1 -> R.string.plant_form_feed_every
            2 -> R.string.plant_form_feed_second
            else -> R.string.plant_form_feed_third
        }
        return joined(ui.choices.feeds.firstOrNull { it.id == feed }?.name ?: missing, text.text(often))
    }
}
