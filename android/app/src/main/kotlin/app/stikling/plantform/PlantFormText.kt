package app.stikling.plantform

import android.content.res.Resources
import app.stikling.R
import app.stikling.core.model.GrowingMedium
import app.stikling.core.plantform.FormField
import app.stikling.core.plantform.FormProblem
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.core.plantform.PlantFormError
import app.stikling.core.plantform.PlantFormProblem
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.propagations.PotChoice
import app.stikling.core.today.GoodMonthKind
import app.stikling.propagations.PropagationText
import app.stikling.propagations.potName
import app.stikling.propagations.potsBySize
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.Month
import java.time.format.TextStyle

/** The words on the plant form for what a record has as a name. */
internal open class PlantFormText(protected val resources: Resources, val danish: Boolean, units: PlantFormUnits) {
    /** The units as the person types them, with the language's marks for a price. */
    val units = units.copy(danish = danish)
    private val locale = resources.configuration.locales[0]
    private val numbers = DecimalFormat("0.##", DecimalFormatSymbols.getInstance(
        // The language of the texts, which is not the phone's when the app has no texts in that
        java.util.Locale.forLanguageTag(resources.getString(R.string.today_language)))).apply { roundingMode = RoundingMode.HALF_UP }
    protected val propagations = PropagationText(resources)
    fun text(id: Int, vararg args: Any) = resources.getString(id, *args)

    val lengthUnit = if (units.inches) text(R.string.plant_form_unit_inch) else "cm"
    val weightUnit = if (units.inches) text(R.string.plant_form_unit_ounce) else "g"
    val degrees = if (units.fahrenheit) "°F" else "°C"

    fun medium(value: GrowingMedium) = propagations.medium(value)
    fun batchDay(day: kotlinx.datetime.LocalDate?) = day?.let(propagations::date).orEmpty()
    fun litres(value: Double) = text(R.string.act_potup_litres, numbers.format(value))
    fun pot(pot: PotChoice) = potName(pot, units.inches, resources)

    /** The pots by id in the order the picker shows them. */
    fun pots(pots: List<PotChoice>) = potsBySize(pots, units.inches, resources).map { (pot, name) -> pot.id to name }

    fun mediumHelp(value: GrowingMedium): String? = when (value) {
        GrowingMedium.Leca -> R.string.plant_form_explain_leca
        GrowingMedium.Pon -> R.string.plant_form_explain_pon
        GrowingMedium.Sphagnum -> R.string.plant_form_explain_sphagnum
        GrowingMedium.CormRiser -> R.string.plant_form_explain_corm_riser
        else -> null
    }?.let { text(it) }

    fun length(cm: Double) = "${numbers.format(if (units.inches) cm / 2.54 else cm)} $lengthUnit"

    /** A number box as it is typed, or what is stored with the language's own sign for the decimals. */
    fun box(draft: PlantFormDraft, key: String) = draft.typed[key] ?: units.boxed(key, draft.values[key])

    fun monthShort(month: Int): String = Month.of(month).getDisplayName(TextStyle.SHORT, locale)
    fun monthName(month: Int): String = Month.of(month).getDisplayName(TextStyle.FULL_STANDALONE, locale)

    /** `GoodMonthsText.Months`: three or more in a row are a range, also across New Year. */
    fun months(picked: List<Int>): String {
        if (picked.isEmpty()) return text(R.string.plant_form_not_set)
        if (picked.size == 12) return text(R.string.plant_form_months_all)
        fun before(month: Int) = if (month == 1) 12 else month - 1
        val start = picked.indexOfFirst { before(it) !in picked }
        val runs = mutableListOf<MutableList<Int>>()
        for (month in picked.drop(start) + picked.take(start)) {
            val run = runs.lastOrNull()
            if (run != null && run.last() == before(month)) run += month else runs += mutableListOf(month)
        }
        return runs.joinToString(", ") { run ->
            if (run.size >= 3) text(R.string.plant_form_months_range, monthShort(run.first()), monthShort(run.last()))
            else run.joinToString(", ", transform = ::monthShort)
        }
    }

    fun months(kind: GoodMonthKind) = text(when (kind) {
        GoodMonthKind.Cuttings -> R.string.plant_form_month_cuttings
        GoodMonthKind.Repotting -> R.string.plant_form_month_repotting
        GoodMonthKind.Pruning -> R.string.plant_form_month_pruning
        GoodMonthKind.Dividing -> R.string.plant_form_month_dividing
    })

    /** `Labels.Short`: a longer text on one line. */
    fun short(text: String): String {
        val line = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        return if (line.length <= 50) line else line.take(50).trimEnd() + "…"
    }

    /** [number] is the one the text names, when it names one. */
    open fun problem(problem: FormProblem, number: Int? = null): String = when (problem as PlantFormProblem) {
        PlantFormProblem.NameNeeded -> text(R.string.plant_form_err_name)
        PlantFormProblem.QualifierNeedsSpecies -> text(R.string.plant_form_err_needs_species)
        PlantFormProblem.QualifierNeedsGenus -> text(R.string.plant_form_err_needs_genus)
        PlantFormProblem.OwnParent -> text(R.string.plant_form_err_own_parent)
        PlantFormProblem.NumberNotValid -> text(R.string.plant_form_err_number)
        PlantFormProblem.ReservoirFill -> text(R.string.plant_form_err_fill)
        PlantFormProblem.PriceNegative -> text(R.string.plant_form_err_price)
        PlantFormProblem.SoldPriceNegative -> text(R.string.plant_form_err_sold_price)
        PlantFormProblem.AcquiredFuture -> text(R.string.plant_form_err_acquired)
        PlantFormProblem.SamePot -> text(R.string.plant_form_err_same_pot)
        PlantFormProblem.QuarantineFuture -> text(R.string.plant_form_err_quarantine_future)
        PlantFormProblem.QuarantineDays -> text(R.string.plant_form_err_quarantine_days)
        PlantFormProblem.DormantFuture -> text(R.string.plant_form_err_dormant)
        PlantFormProblem.TransitionFuture -> text(R.string.plant_form_err_transition)
        PlantFormProblem.StepFuture -> text(R.string.plant_form_err_step)
        PlantFormProblem.StepBeforeStart -> text(R.string.plant_form_err_step_before)
        PlantFormProblem.CheckWeeks -> text(R.string.plant_form_err_check_weeks)
        PlantFormProblem.WaterAt -> text(R.string.plant_form_err_water_at)
        PlantFormProblem.Count -> text(R.string.plant_form_err_count)
        PlantFormProblem.PottedSelf -> text(R.string.plant_form_err_potted_self)
        PlantFormProblem.WeightRange -> text(R.string.plant_form_err_weight)
        PlantFormProblem.DryBelowWatered -> text(R.string.plant_form_err_dry)
        PlantFormProblem.PotsTaken -> text(R.string.plant_form_err_pots_taken)
        PlantFormProblem.LowestTemperature -> text(R.string.plant_form_err_lowest,
            temperature(-60), temperature(40))
        PlantFormProblem.NotANumber -> text(R.string.plant_form_err_not_number)
        PlantFormProblem.NotADate -> text(R.string.plant_form_err_not_date)
        PlantFormProblem.TextTooLong -> text(R.string.plant_form_err_text_long, "200")
        PlantFormProblem.PlaceGone -> text(R.string.plant_form_err_place)
        PlantFormProblem.WishNoLongerOpen -> text(R.string.wish_acquisition_closed)
        PlantFormProblem.WishNotUpdated -> text(R.string.wish_acquisition_failed)
    }

    private fun temperature(celsius: Int) = "${if (units.fahrenheit) celsius * 9 / 5 + 32 else celsius} $degrees"

    /** An error in the list on top. One that could be about any box says which. */
    fun problem(error: PlantFormError, fields: List<FormField>): String {
        val vague = error.problem in setOf(PlantFormProblem.NotANumber, PlantFormProblem.NotADate, PlantFormProblem.TextTooLong)
        val box = if (vague) fields.firstOrNull { it.id == error.field }?.name ?: numberName(error.field) else null
        return listOfNotNull(box?.let { "$it:" }, problem(error.problem, error.number)).joinToString(" ")
    }

    protected open fun numberName(key: String?): String? = when (key) {
        "pricePaid" -> text(R.string.plant_form_price)
        "lowestTemperature" -> text(R.string.plant_form_lowest)
        "count" -> text(R.string.plant_form_count)
        "reservoirFillCm" -> text(R.string.plant_form_fill, lengthUnit)
        "waterAt" -> text(R.string.plant_form_water_at)
        "dryWeightGrams" -> text(R.string.plant_form_weight_dry, weightUnit)
        "wateredWeightGrams" -> text(R.string.plant_form_weight_wet, weightUnit)
        "quarantineDays" -> text(R.string.plant_form_quarantine_length)
        else -> null
    }

    fun origin(name: String) = text(when (name) {
        "Purchased" -> R.string.plant_form_origin_purchased
        "Propagated" -> R.string.plant_form_origin_propagated
        "GrownFromSeed" -> R.string.plant_form_origin_seed
        "Gift" -> R.string.plant_form_origin_gift
        "Swap" -> R.string.plant_form_origin_swap
        else -> R.string.plant_form_origin_unknown
    })

    /** The label of a choice the record has as [name]. One from a newer version is shown as it is stored. */
    fun choice(key: String, name: String): String = when (key to name) {
        "nameQualifier" to "Cf" -> R.string.plant_form_sure_cf
        "nameQualifier" to "Aff" -> R.string.plant_form_sure_aff
        "nameQualifier" to "Sp" -> R.string.plant_form_sure_sp
        "nameQualifier" to "Unknown" -> R.string.plant_form_sure_lost
        "raisedAs" to "NurseryGrown" -> R.string.plant_form_raised_nursery
        "raisedAs" to "TissueCulture" -> R.string.plant_form_raised_tissue
        "raisedAs" to "Seed" -> R.string.plant_form_raised_seed
        "raisedAs" to "Cutting" -> R.string.plant_form_raised_cutting
        "raisedAs" to "WildCollected" -> R.string.plant_form_raised_wild
        "light" to "Low", "likesLight" to "Low" -> R.string.plant_form_light_low
        "light" to "Medium", "likesLight" to "Medium" -> R.string.plant_form_light_medium
        "light" to "BrightIndirect", "likesLight" to "BrightIndirect" -> R.string.plant_form_light_bright
        "light" to "DirectSun", "likesLight" to "DirectSun" -> R.string.plant_form_light_direct
        "likesWater" to "DryOut" -> R.string.plant_form_water_dry_out
        "likesWater" to "DryPartly" -> R.string.plant_form_water_dry_partly
        "likesWater" to "EvenlyMoist" -> R.string.plant_form_water_moist
        "likesHumidity" to "Low" -> R.string.plant_form_humidity_low
        "likesHumidity" to "Medium" -> R.string.plant_form_humidity_medium
        "likesHumidity" to "High" -> R.string.plant_form_humidity_high
        "growingSeason" to "NoRest" -> R.string.plant_form_season_all_year
        "growingSeason" to "Summer" -> R.string.plant_form_season_summer
        "growingSeason" to "Winter" -> R.string.plant_form_season_winter
        "restHow" to "Cooler" -> R.string.plant_form_rest_cooler
        "restHow" to "Drier" -> R.string.plant_form_rest_drier
        "restHow" to "CoolerAndDrier" -> R.string.plant_form_rest_both
        "restHow" to "DiesBack" -> R.string.plant_form_rest_dies_back
        "waterBy" to "Bottom" -> R.string.plant_form_method_bottom
        "waterBy" to "Top" -> R.string.plant_form_method_top
        "waterBy" to "Soak" -> R.string.plant_form_method_soak
        "waterType" to "Tap" -> R.string.plant_form_water_tap
        "waterType" to "Demineralised" -> R.string.plant_form_water_demineralised
        "waterType" to "Rain" -> R.string.plant_form_water_rain
        "spare" to "CuttingsToSpare" -> R.string.plant_form_swap_cuttings
        "spare" to "UpForSwap" -> R.string.plant_form_swap_plant
        "arrivedIn" to "Good" -> R.string.plant_form_arrival_good
        "arrivedIn" to "Ok" -> R.string.plant_form_arrival_ok
        "arrivedIn" to "Poor" -> R.string.plant_form_arrival_poor
        "arrivalProblems" to "Pests" -> R.string.plant_form_arrival_pests
        "arrivalProblems" to "Damaged" -> R.string.plant_form_arrival_damaged
        "arrivalProblems" to "RootRot" -> R.string.plant_form_arrival_root_rot
        "arrivalProblems" to "WrongPlant" -> R.string.plant_form_arrival_wrong_plant
        "arrivalProblems" to "SmallerThanShown" -> R.string.plant_form_arrival_smaller
        else -> null
    }?.let { text(it) } ?: name

    private fun likes(draft: PlantFormDraft): String = listOfNotNull(
        draft.choice("likesLight")?.let { choice("likesLight", it) },
        when (draft.choice("likesWater")) {
            "DryOut" -> text(R.string.plant_form_sum_dry_out)
            "DryPartly" -> text(R.string.plant_form_sum_dry_partly)
            "EvenlyMoist" -> text(R.string.plant_form_sum_moist)
            else -> null
        },
        when (draft.choice("likesHumidity")) {
            "Low" -> text(R.string.plant_form_sum_humidity_low)
            "Medium" -> text(R.string.plant_form_sum_humidity_medium)
            "High" -> text(R.string.plant_form_sum_humidity_high)
            else -> null
        },
        when (draft.choice("growingSeason")) {
            "Summer" -> text(R.string.plant_form_sum_rests_winter)
            "Winter" -> text(R.string.plant_form_sum_rests_summer)
            "NoRest" -> text(R.string.plant_form_sum_all_year)
            else -> null
        },
        box(draft, "lowestTemperature").ifBlank { null }?.let { text(R.string.plant_form_sum_down_to, "$it $degrees") },
        text(R.string.plant_form_good_months).takeIf { GoodMonthKind.entries.any { draft.goodMonths(it).isNotEmpty() } },
        text(R.string.plant_form_eats).takeIf { draft.flag("eatsIt") },
    ).joinToString(" · ")

    /** What a folded part says beside its title. Empty when there is nothing to say. */
    fun summary(fold: Fold, draft: PlantFormDraft, form: FormUi, hasCareOffer: Boolean = false): String = when (fold) {
        Fold.Light -> draft.choice("light")?.let { choice("light", it) }.orEmpty()
        Fold.Likes -> likes(draft).ifEmpty { if (hasCareOffer) text(R.string.species_care_suggestion_available) else "" }
        Fold.Pot -> listOfNotNull(medium(draft.medium), draft.choice("innerPotId")?.let(form::potName), draft.choice("outerPotId")?.let(form::potName),
            draft.choice("soilMixId")?.let { id -> form.choices.mixes.firstOrNull { it.id == id }?.name }).joinToString(" · ")
        Fold.Watering -> when {
            !draft.flag("wateringReminder") -> text(R.string.plant_form_no_reminder)
            form.topWatered && box(draft, "waterAt").isNotBlank() -> text(R.string.plant_form_water_at_summary, box(draft, "waterAt"))
            else -> ""
        }
        Fold.About -> short(draft.text("notes"))
        Fold.Sitter -> short(draft.text("sitterNote"))
        Fold.Swap -> draft.choice("spare")?.let { choice("spare", it) }.orEmpty()
        Fold.Tags -> draft.names("tags").joinToString(", ")
        Fold.Hand -> draft.names("needsAHand").joinToString(", ")
        Fold.Traits -> draft.names("traits").joinToString(", ")
        Fold.Quarantine -> if (!draft.inQuarantine) text(R.string.plant_form_quarantine_not)
            else (draft.whole("quarantineDays") ?: form.choices.settings.quarantineDays).let {
                resources.getQuantityString(R.plurals.plant_form_quarantine_summary, it, it.toString())
            }
        Fold.Fields -> if (form.choices.fields.isEmpty()) text(R.string.plant_form_fields_empty)
            else form.choices.fields.filter { draft.ownField(it.id).isNotBlank() }.joinToString(", ") { it.name }
                .ifEmpty { text(R.string.plant_form_fields_none) }
        Fold.Number -> draft.text("collectionNumber").trim()
        Fold.Arrival -> arrival(draft)
    }

    fun arrival(draft: PlantFormDraft) = (listOfNotNull(draft.choice("arrivedIn")?.let { choice("arrivedIn", it) }) +
        draft.names("arrivalProblems").map { choice("arrivalProblems", it) }).joinToString(" · ")
}

/** The parts that are folded away under More details, in their order. */
internal enum class Fold(val title: Int, /** The boxes in it, so an error in one of them opens it. */ val fields: Set<String> = emptySet()) {
    Light(R.string.plant_form_light_stands),
    Likes(R.string.plant_form_likes, setOf("lowestTemperature")),
    Pot(R.string.plant_form_pot_section, setOf("innerPotId", "outerPotId", "count")),
    Watering(R.string.plant_form_watering, setOf("reservoirFillCm", "waterAt", "dryWeightGrams", "wateredWeightGrams")),
    About(R.string.plant_form_about),
    Sitter(R.string.plant_form_sitter),
    Swap(R.string.plant_form_swap),
    Tags(R.string.plant_form_tags),
    Hand(R.string.plant_form_hand),
    Traits(R.string.plant_form_traits),
    Quarantine(R.string.plant_form_quarantine, setOf("quarantinedSince", "quarantineDays")),
    Fields(R.string.plant_form_fields),
    Number(R.string.plant_form_number, setOf("collectionNumber")),
    Arrival(R.string.plant_form_arrival),
}
