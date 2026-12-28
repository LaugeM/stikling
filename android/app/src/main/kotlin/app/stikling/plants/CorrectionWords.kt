package app.stikling.plants

import android.content.res.Resources
import app.stikling.R
import app.stikling.core.measurements.EntryMeasure
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.measurements.MeasurementForm
import app.stikling.core.measurements.OwnKindChoice
import app.stikling.core.edits.EditUnit
import app.stikling.core.model.PlantStatus
import app.stikling.core.plantform.PlantDeparture
import app.stikling.core.today.HarvestUnit
import app.stikling.core.today.NoteCorrections
import app.stikling.core.today.NoteReason
import app.stikling.edits.EditWords
import app.stikling.measures.measureName
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private fun JsonObject.shown(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull

/** What the question about a newer version calls the parts of a note or an entry of measurements. */
internal class NoteWords(
    private val resources: Resources, private val text: DiaryText, private val today: LocalDate,
    private val draft: MeasureDraft, own: List<OwnKindChoice>, stored: List<EntryMeasure>,
) : EditWords {
    private val fields = MeasurementForm.fields(own, stored, draft).associateBy { it.key }

    override fun heading(unit: EditUnit): String = unit.key?.let { key -> fields[key]?.let { measureName(it, resources) } }
        ?: resources.getString(when (unit.fields.first()) {
            NoteCorrections.TEXT -> R.string.plant_page_corrected_note
            NoteCorrections.DAY -> R.string.plant_page_happened_on
            NoteCorrections.COMES_BACK -> R.string.coming_back_label
            // A measurement of a kind that isn't here any more
            else -> R.string.measure_group
        })

    override fun value(unit: EditUnit, values: JsonObject): String? {
        val value = values.shown(unit.fields.first()) ?: return null
        return when (unit.fields.first()) {
            NoteCorrections.DAY, NoteCorrections.COMES_BACK -> text.date(LocalDate.parse(value), today)
            NoteCorrections.MEASUREMENTS -> if (fields[unit.key]?.length != true) value
                else "$value ${if (draft.inches) resources.getString(R.string.plant_form_unit_inch) else "cm"}"
            else -> value
        }
    }

    override fun reason(reason: Any): String = resources.getString(when (reason as NoteReason) {
        NoteReason.NeedsText -> R.string.newer_note_needs_text
        NoteReason.NeedsMeasurement -> R.string.newer_measuring_needs_value
        NoteReason.NeedsTextToComeBack -> R.string.newer_coming_back_needs_text
    })
}

/** The same for care. */
internal class CareWords(private val resources: Resources, private val text: DiaryText, private val today: LocalDate) : EditWords {
    override fun heading(unit: EditUnit): String = when (unit.fields.first()) {
        "occurredOn" -> resources.getString(R.string.plant_page_when)
        "moisture" -> resources.getString(R.string.plant_page_moisture)
        "reservoirLevel" -> resources.getString(R.string.plant_page_how_full)
        "waterLitres" -> resources.getString(R.string.plant_page_water, "L")
        "ec" -> resources.getString(R.string.plant_page_ec_label)
        "ph" -> resources.getString(R.string.plant_page_ph_label)
        "harvestAmount" -> resources.getString(R.string.plant_page_harvest_amount_only)
        else -> resources.getString(R.string.plant_page_notes)
    }

    override fun value(unit: EditUnit, values: JsonObject): String? {
        val value = values.shown(unit.fields.first()) ?: return null
        return when (unit.fields.first()) {
            "occurredOn" -> text.date(LocalDate.parse(value), today)
            "moisture", "ec", "ph" -> text.number(value)
            "reservoirLevel" -> text.level(value.toInt())
            "waterLitres" -> text.water(value)
            "harvestAmount" -> text.harvest(value, HarvestUnit.entries.find { it.name == values.shown("harvestUnit") })
            else -> value
        }
    }

    /** Any correction of care can be saved, however it is put together. */
    override fun reason(reason: Any) = ""
}

/** The same for how a plant left, in the words of its sheet. */
internal class LeavingWords(private val resources: Resources, private val danish: Boolean) : EditWords {
    override fun heading(unit: EditUnit): String = resources.getString(R.string.plant_form_gone_what_group)

    override fun value(unit: EditUnit, values: JsonObject): String = describe(PlantDeparture(values))

    fun describe(form: PlantDeparture): String {
        val sold = form.status == PlantStatus.Sold
        // A question on the sheet is a name with a colon after it here
        fun part(label: Int, text: String) = text.ifBlank { null }?.let { "${resources.getString(label).trimEnd('?')}: $it" }
        fun picked(name: String?, vararg texts: Pair<String, Int>) = texts.toMap()[name]?.let(resources::getString)
        return listOfNotNull(
            when (form.status) {
                PlantStatus.Died -> picked(form.choice("leftBecause"), "LostTrack" to R.string.plant_form_gone_lost_track,
                    "Culled" to R.string.plant_form_gone_culled, "Pests" to R.string.plant_form_gone_pests)
                    ?: resources.getString(R.string.plant_form_gone_died)
                PlantStatus.GivenAway -> resources.getString(R.string.plant_form_gone_status_given)
                PlantStatus.Sold -> resources.getString(R.string.plant_form_gone_status_sold)
                else -> resources.getString(R.string.plants_status_active)
            },
            part(R.string.plant_form_gone_cause, form.text("causeOfDeath")),
            part(if (sold) R.string.plant_form_gone_bought else R.string.plant_form_gone_got, form.text("leftTo")),
            part(if (sold) R.string.plant_form_gone_sold_for else R.string.plant_form_gone_swapped_for, form.text("leftFor")),
            part(R.string.plant_form_gone_price, form.priceBox(danish)),
            part(R.string.plant_form_gone_went_with, picked(form.choice("potsTaken"), "Inner" to R.string.plant_form_gone_with_pot,
                "All" to R.string.plant_form_gone_with_both).orEmpty()),
            part(R.string.plant_form_gone_again, picked(form.choice("getAgain"), "Yes" to R.string.plant_form_gone_again_yes,
                "Maybe" to R.string.plant_form_gone_again_maybe, "No" to R.string.plant_form_gone_again_no).orEmpty()),
            part(R.string.plant_form_gone_why, form.text("getAgainWhy")),
        ).joinToString(" · ")
    }

    /** The sheet checks the price itself, and nothing else can be wrong with it. */
    override fun reason(reason: Any) = ""
}
