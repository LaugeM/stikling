package app.stikling.core.search

import app.stikling.core.care.CareKind
import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.Pest
import app.stikling.core.model.PropagationCareKind

/**
 * Exact search strings from Stikling.Core/Resources/Shared, Care and Stikling.Web/Resources/Labels
 * (.resx and .da.resx).
 */
internal object SearchStrings {
    private val texts = mapOf(
        "SearchUnnamedMix" to ("Unnamed mix" to "Blanding uden navn"),
        "SearchUnnamedFeed" to ("Unnamed feed" to "Gødning uden navn"),
        "SearchUnnamedProduct" to ("Unnamed product" to "Produkt uden navn"),
        "SearchUnnamedRecipe" to ("Unnamed recipe" to "Blanding uden navn"),
        "SearchInNotes" to ("in the notes" to "i noterne"),
        "SearchTag" to ("tag {0}" to "tag {0}"),
        "SearchTagPlants_One" to ("{0} plant" to "{0} plante"),
        "SearchTagPlants_Other" to ("{0} plants" to "{0} planter"),
        "SearchNumber" to ("number {0}" to "nummer {0}"),
        "SearchMedium" to ("Medium: {0}" to "Vækstmedie: {0}"),
        "SearchLivesWith" to ("lives with {0}" to "bor hos {0}"),
        "SearchNotYours" to ("not yours" to "ikke din"),
        "SearchSpot" to ("Spot" to "Plads"),
        "SearchRoom" to ("Room" to "Rum"),
        "SearchSpotIn" to ("Spot in {0}" to "Plads i {0}"),
        "SearchLabelNote" to ("Note" to "Note"),
        "SearchLabelUpdate" to ("Update" to "Opdatering"),
        "SearchLabelProblem" to ("Problem" to "Problem"),
        "SearchLabelPests" to ("Pests" to "Skadedyr"),
        "SearchPest" to ("Pest: {0}" to "Skadedyr: {0}"),
        "WishUnnamed" to ("Unnamed wish" to "Ønske uden navn"),
        "WishNameUnknown" to ("Name unknown" to "Navn ukendt"),
        "LabelCare" to ("Care" to "Pleje"),
        "ReservoirReadingName" to ("Reservoir level" to "Vandstand"),
        "ReservoirReadingNamed" to ("Reservoir: {0}" to "Reservoir: {0}"),
        "ReservoirEmpty" to ("Empty" to "Tom"),
        "ReservoirLow" to ("Low" to "Lav"),
        "ReservoirHalf" to ("Half" to "Halv"),
        "ReservoirFull" to ("Full" to "Fuld"),
    )

    private val placeholder = Regex("""\{([01])\}""")

    fun format(language: String, key: String, vararg args: Any): String {
        val pair = texts.getValue(key)
        val template = if (isDanish(language)) pair.second else pair.first
        return placeholder.replace(template) { args[it.groupValues[1].toInt()].toString() }
    }

    fun medium(language: String, medium: GrowingMedium): String = when (medium) {
        GrowingMedium.Soil -> if (isDanish(language)) "Jord" else "Soil"
        GrowingMedium.OrchidBark -> if (isDanish(language)) "Orkidébark" else "Orchid bark"
        GrowingMedium.Leca -> "LECA"
        GrowingMedium.Pon -> "PON"
        GrowingMedium.Perlite -> "Perlite"
        GrowingMedium.Sphagnum -> if (isDanish(language)) "Sphagnummos" else "Sphagnum moss"
        GrowingMedium.Water -> if (isDanish(language)) "Vand" else "Water"
        GrowingMedium.CormRiser -> if (isDanish(language)) "Knoldstativ" else "Corm riser"
        GrowingMedium.Other -> if (isDanish(language)) "Andet" else "Other"
    }

    fun careKind(language: String, kind: CareKind): String = when (kind) {
        CareKind.Watered -> if (isDanish(language)) "Vandet" else "Watered"
        CareKind.Fertilised -> if (isDanish(language)) "Gødet" else "Fertilised"
        CareKind.ToppedUp -> if (isDanish(language)) "Fyldt op" else "Topped up"
        CareKind.Flushed -> if (isDanish(language)) "Skyllet igennem" else "Flushed"
        CareKind.Repotted -> if (isDanish(language)) "Ompottet" else "Repotted"
        CareKind.Pruned -> if (isDanish(language)) "Beskåret" else "Pruned"
        CareKind.Rotated -> if (isDanish(language)) "Drejet" else "Rotated"
        CareKind.LeavesCleaned -> if (isDanish(language)) "Blade renset" else "Leaves cleaned"
        CareKind.Harvested -> if (isDanish(language)) "Høstet" else "Harvested"
        CareKind.MoistureReading -> if (isDanish(language)) "Fugtmåling" else "Moisture reading"
    }

    fun propagationCareKind(language: String, kind: PropagationCareKind): String = when (kind) {
        PropagationCareKind.Watered -> if (isDanish(language)) "Vandet" else "Watered"
        PropagationCareKind.ChangedWater -> if (isDanish(language)) "Skiftede vandet" else "Changed the water"
        PropagationCareKind.MoistureReading -> if (isDanish(language)) "Fugtmåling" else "Moisture reading"
    }

    fun pest(language: String, pest: Pest): String = when (pest) {
        Pest.SpiderMites -> if (isDanish(language)) "Spindemider" else "Spider mites"
        Pest.Thrips -> if (isDanish(language)) "Trips" else "Thrips"
        Pest.FungusGnats -> if (isDanish(language)) "Sørgemyg" else "Fungus gnats"
        Pest.Mealybugs -> if (isDanish(language)) "Uldlus" else "Mealybugs"
        Pest.Scale -> if (isDanish(language)) "Skjoldlus" else "Scale"
        Pest.Aphids -> if (isDanish(language)) "Bladlus" else "Aphids"
        Pest.Whitefly -> if (isDanish(language)) "Hvide fluer" else "Whitefly"
        Pest.Other -> if (isDanish(language)) "Andet" else "Other"
    }

    fun reservoirLevel(language: String, level: Int): String = when {
        level <= 0 -> format(language, "ReservoirEmpty")
        level <= 37 -> format(language, "ReservoirLow")
        level <= 75 -> format(language, "ReservoirHalf")
        else -> format(language, "ReservoirFull")
    }

    private fun isDanish(language: String) = language.substringBefore('-').equals("da", ignoreCase = true)
}
