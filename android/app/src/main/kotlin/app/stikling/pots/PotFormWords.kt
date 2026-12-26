package app.stikling.pots

import app.stikling.R
import app.stikling.core.edits.EditUnit
import app.stikling.core.pots.LibraryPot
import app.stikling.edits.EditWords
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/** What the question about a newer version calls the parts of a pot, which is what the form calls them. */
internal class PotFormWords(private val text: PotsText, private val container: Boolean) : EditWords {
    override fun heading(unit: EditUnit) = when (unit.fields.first()) {
        "group" -> text.string(R.string.pots_what_kind)
        "name" -> text.string(if (container) R.string.pots_name else R.string.pots_name_optional)
        "material" -> text.string(R.string.pots_made_of)
        "colour" -> text.string(R.string.pots_colour)
        "topCm" -> text.string(R.string.pots_across_top, text.lengthUnit)
        "bottomCm" -> text.string(R.string.pots_across_bottom, text.lengthUnit)
        "heightCm" -> text.string(R.string.pots_height, text.lengthUnit)
        "rimMm" -> text.string(R.string.pots_rim, text.smallUnit)
        "owned" -> text.string(R.string.pots_how_many)
        "selfWatering" -> text.string(R.string.pots_how_waters_itself)
        else -> text.string(R.string.plant_page_notes)
    }

    override fun value(unit: EditUnit, values: JsonObject): String? {
        if (unit.fields.all { values[it] == null || values[it] == JsonNull }) return null
        val pot = LibraryPot.from(values)
        return when (unit.fields.first()) {
            "group" -> text.kindLabel(pot.kind)
            "name" -> pot.name
            "material" -> text.materialLabel(pot.material)
            "colour" -> pot.colour?.let(text::colourLabel)
            "topCm" -> pot.topCm?.let(text::cm)
            "bottomCm" -> pot.bottomCm?.let(text::cm)
            "heightCm" -> pot.heightCm?.let(text::cm)
            "rimMm" -> pot.rimMm?.let(text::mm)
            "owned" -> pot.owned.toString()
            "selfWatering" -> pot.watering?.let(text::wateringLabel)
            else -> pot.notes
        }
    }

    override fun reason(reason: Any) = text.error(reason.toString())
}
