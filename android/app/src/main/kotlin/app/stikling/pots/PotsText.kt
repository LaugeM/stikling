package app.stikling.pots

import android.content.res.Resources
import app.stikling.R
import app.stikling.core.pots.LibraryColour
import app.stikling.core.pots.LibraryKind
import app.stikling.core.pots.LibraryMaterial
import app.stikling.core.pots.LibraryPot
import app.stikling.core.pots.LibraryRow
import app.stikling.core.pots.LibraryWatering
import app.stikling.core.pots.PotDeleteMessage
import app.stikling.core.pots.PotDeletePrompt
import app.stikling.core.pots.PotFormDraft
import app.stikling.core.pots.insideWidthCm
import app.stikling.core.pots.potLengthFromInput
import app.stikling.core.pots.potLengthToInput
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols

/** The words on the pot library screen for what a record has as a name. */
internal class PotsText(private val resources: Resources, val danish: Boolean, val inches: Boolean) {
    // The language of the texts, which is not the phone's when the app has no texts in that
    private val locale = java.util.Locale.forLanguageTag(resources.getString(R.string.today_language))
    private val numbers = DecimalFormat("0.##", DecimalFormatSymbols.getInstance(locale)).apply {
        roundingMode = RoundingMode.HALF_UP
    }

    val lengthUnit = if (inches) resources.getString(R.string.plant_form_unit_inch) else "cm"
    val smallUnit = if (inches) resources.getString(R.string.plant_form_unit_inch) else "mm"

    fun string(id: Int, vararg values: Any): String = resources.getString(id, *values)

    fun tab(kind: LibraryKind) = resources.getString(when (kind) {
        LibraryKind.Inner -> R.string.pots_tab_nursery
        LibraryKind.Outer -> R.string.pots_tab_outer
        LibraryKind.Standalone -> R.string.pots_tab_standalone
        LibraryKind.Propagation -> R.string.pots_tab_propagation
    })

    fun heading(kind: LibraryKind) = resources.getString(when (kind) {
        LibraryKind.Inner -> R.string.pots_heading_nursery
        LibraryKind.Outer -> R.string.pots_heading_outer
        LibraryKind.Standalone -> R.string.pots_heading_standalone
        LibraryKind.Propagation -> R.string.pots_heading_propagation
    })

    fun kindLabel(kind: LibraryKind) = resources.getString(when (kind) {
        LibraryKind.Inner -> R.string.pots_pot_nursery
        LibraryKind.Outer -> R.string.pots_pot_outer
        LibraryKind.Standalone -> R.string.pots_pot_standalone
        LibraryKind.Propagation -> R.string.pots_pot_propagation
    })

    fun materialLabel(material: LibraryMaterial) = resources.getString(when (material) {
        LibraryMaterial.Plastic -> R.string.pots_material_plastic
        LibraryMaterial.Ceramic -> R.string.pots_material_ceramic
        LibraryMaterial.Terracotta -> R.string.pots_material_terracotta
        LibraryMaterial.Glass -> R.string.pots_material_glass
        LibraryMaterial.Metal -> R.string.pots_material_metal
        LibraryMaterial.Other -> R.string.pots_material_other
    })

    fun colourLabel(colour: LibraryColour) = resources.getString(when (colour) {
        LibraryColour.White -> R.string.act_pot_colour_white
        LibraryColour.Black -> R.string.act_pot_colour_black
        LibraryColour.Grey -> R.string.act_pot_colour_grey
        LibraryColour.Clear -> R.string.act_pot_colour_clear
        LibraryColour.Beige -> R.string.act_pot_colour_beige
        LibraryColour.Brown -> R.string.act_pot_colour_brown
        LibraryColour.Green -> R.string.act_pot_colour_green
        LibraryColour.Blue -> R.string.act_pot_colour_blue
        LibraryColour.Pink -> R.string.act_pot_colour_pink
        LibraryColour.Patterned -> R.string.act_pot_colour_patterned
    })

    fun wateringLabel(watering: LibraryWatering) = resources.getString(when (watering) {
        LibraryWatering.Wick -> R.string.pots_watering_wick
        LibraryWatering.Submerged -> R.string.pots_watering_submerged
    })

    /** A length stored in cm, shown in the person's unit, like "13 cm" or "5.12 in". */
    fun cm(value: String): String {
        val d = value.toDoubleOrNull() ?: return value
        return "${numbers.format(if (inches) d / 2.54 else d)} $lengthUnit"
    }

    /** A length stored in mm, shown in the person's unit, like "4 mm" or "0.16 in". */
    fun mm(value: String): String {
        val d = value.toDoubleOrNull() ?: return value
        return "${numbers.format(if (inches) d / 25.4 else d)} $smallUnit"
    }

    /** The number for an input box showing a length stored in cm. */
    fun cmToInput(value: String?): String = inputNumber(potLengthToInput(value, inches))

    /** The number for an input box showing a length stored in mm. */
    fun mmToInput(value: String?): String = inputNumber(potLengthToInput(value, inches, millimetres = true))

    /** A number box as it was typed, or the stored value in the phone's decimal style. */
    fun box(draft: PotFormDraft, field: String): String {
        val shown = draft.shown(field, inches)
        return if (danish && field !in draft.typed) shown.replace('.', ',') else shown
    }

    /** The cm to store for a number typed in an input box, with a point and no display rounding. */
    fun cmFromInput(typed: String): String? = potLengthFromInput(typed, inches)

    /** The mm to store for a number typed in an input box, with a point and no display rounding. */
    fun mmFromInput(typed: String): String? = potLengthFromInput(typed, inches, millimetres = true)

    private fun inputNumber(value: String) = if (danish) value.replace('.', ',') else value

    /** The size line of a row: the top width, or the text for no size. */
    fun sizeText(pot: LibraryPot) = pot.topCm?.let(::cm) ?: resources.getString(R.string.pots_no_size)

    /** The muted line beside a pot: what it is made of, and anything unusual about it. */
    fun about(pot: LibraryPot): String {
        val watering = pot.watering
        val rimMm = pot.rimMm
        val parts = mutableListOf(materialLabel(pot.material))
        if (watering != null)
            parts.add(resources.getString(R.string.pots_self_watering, wateringLabel(watering).lowercase()))
        if (rimMm != null && rimMm != "0")
            parts.add(resources.getString(R.string.pots_rim_mm, mm(rimMm)))
        val inside = pot.insideWidthCm()
        if (inside != null)
            parts.add(resources.getString(R.string.pots_inside_cm, cm(inside)))
        val height = pot.heightCm
        if (height != null)
            parts.add(resources.getString(R.string.pots_tall_cm, cm(height)))
        return parts.joinToString(" · ")
    }

    /** "2 of 3 in use, 1 free", so the library says what is still available. */
    fun useText(row: LibraryRow): String {
        val here = when {
            row.here == 0 -> null
            row.inUse == 0 -> if (row.here == 1) resources.getString(R.string.pots_use_free)
                else resources.getString(R.string.pots_use_all_free, row.here)
            row.free == 0 -> if (row.here == 1) resources.getString(R.string.pots_use_in_use)
                else resources.getString(R.string.pots_use_all_in_use, row.here)
            else -> resources.getString(R.string.pots_use_some, row.inUse, row.here, row.free)
        }
        val gone = if (row.gone == 0) null else resources.getQuantityString(R.plurals.pots_use_gone, row.gone, row.gone)
        return listOfNotNull(here, gone).joinToString(", ")
    }

    /** The family name of a pot without one, made from its colour, material and kind. */
    fun generatedName(pot: LibraryPot): String {
        val kind = when (pot.kind) {
            LibraryKind.Inner -> resources.getString(R.string.act_pot_nursery)
            LibraryKind.Outer -> resources.getString(R.string.plant_form_pot_cover)
            LibraryKind.Standalone, LibraryKind.Propagation -> resources.getString(R.string.act_pot_plain)
        }
        val colour = pot.colour?.let(::colourLabel)
        val material = when (pot.material) {
            LibraryMaterial.Plastic -> resources.getString(R.string.act_pot_material_plastic)
            LibraryMaterial.Ceramic -> resources.getString(R.string.act_pot_material_ceramic)
            LibraryMaterial.Terracotta -> resources.getString(R.string.act_pot_material_terracotta)
            LibraryMaterial.Glass -> resources.getString(R.string.act_pot_material_glass)
            LibraryMaterial.Metal -> resources.getString(R.string.act_pot_material_metal)
            LibraryMaterial.Other -> null
        }
        val words = when {
            colour != null && material != null ->
                resources.getString(R.string.act_pot_colour_material_kind, colour, material, kind)
            colour != null -> resources.getString(R.string.act_pot_colour_kind, colour, kind)
            material != null -> resources.getString(R.string.act_pot_material_kind, material, kind)
            else -> kind
        }
        return words.replaceFirstChar { it.uppercaseChar() }
    }

    /** The family name with the size, as the web's DisplayName. */
    fun displayName(row: LibraryRow): String = named(row.family, row.pot.topCm)

    /** [displayName] for a pot that isn't a row of the page, as in the search. */
    fun title(pot: LibraryPot): String = named(pot.name?.trim()?.ifEmpty { null } ?: generatedName(pot), pot.topCm)

    private fun named(family: String, top: String?): String = if (top != null) "$family, ${cm(top)}" else family

    /** The question before deleting a pot, with what it does to the plants in it and its photos. */
    fun deletePrompt(prompt: PotDeletePrompt, family: String): String {
        val photoWarning = if (prompt.photoCount == 0) ""
            else " " + resources.getQuantityString(R.plurals.pots_photos_deleted_too, prompt.photoCount, prompt.photoCount)
        val gone = if (prompt.photoCount == 0)
            resources.getString(R.string.pots_delete_confirm, family)
        else resources.getQuantityString(R.plurals.pots_delete_and_photo, prompt.photoCount, family, prompt.photoCount)
        return when (prompt.message) {
            PotDeleteMessage.JustPot, PotDeleteMessage.PotAndPhotos -> gone
            PotDeleteMessage.UsedByPlants ->
                resources.getQuantityString(R.plurals.pots_pot_in_use, prompt.links, prompt.links) + photoWarning
            PotDeleteMessage.UsedByBatches ->
                resources.getQuantityString(R.plurals.pots_container_in_use, prompt.links, prompt.links) + photoWarning
        }
    }

    /** The error message for a validation key from PotsLibraryForm.errors. */
    fun error(key: String) = resources.getString(when (key) {
        "NotANumber" -> R.string.plant_form_err_not_number
        "PotNeedsNameContainer" -> R.string.pots_pot_needs_name_container
        "PotNeedsOne" -> R.string.pots_pot_needs_one
        "PotMeasurement" -> R.string.pots_pot_measurement
        "PotBottomWider" -> R.string.pots_pot_bottom_wider
        "PotRimTooWide" -> R.string.pots_pot_rim_too_wide
        else -> R.string.pots_pot_measurement
    })
}
