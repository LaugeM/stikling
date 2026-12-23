package app.stikling.batchform

import android.content.res.Resources
import app.stikling.R
import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.PropagationStage
import app.stikling.core.model.PropagationType
import app.stikling.core.plantform.FormProblem
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.propagations.BatchFormChoices
import app.stikling.core.propagations.BatchFormDraft
import app.stikling.core.propagations.BatchFormProblem
import app.stikling.core.propagations.BatchFormRules
import app.stikling.core.propagations.BatchReadyBy
import app.stikling.plantform.FormUi
import app.stikling.plantform.PlantFormText
import app.stikling.plants.DiaryText
import app.stikling.plants.historyLabels
import kotlinx.datetime.LocalDate
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** The words on the form for a propagation, on top of those it shares with a plant's. */
internal class BatchFormText(resources: Resources, danish: Boolean, units: PlantFormUnits, private val days: DiaryText) :
    PlantFormText(resources, danish, units) {
    val smallUnit = if (units.inches) lengthUnit else "mm"

    fun type(name: String?) = PropagationType.entries.firstOrNull { it.name == name }?.let { propagations.typeName(it) } ?: name.orEmpty()
    fun medium(name: String?) = GrowingMedium.entries.firstOrNull { it.name == name }?.let { medium(it) } ?: name.orEmpty()
    fun aid(name: String) = historyLabels["RootingAid.$name"]?.let { text(it) } ?: name
    fun stage(name: String?, seed: Boolean) = propagations.stage(PropagationStage.entries.firstOrNull { it.name == name }, seed)

    /** In the middle of a sentence, but not LECA or PON. */
    fun lower(text: String) = if (text.any { it.isLowerCase() }) text.replaceFirstChar { it.lowercase() } else text

    private fun count(plural: Int, count: Int, vararg more: Any) = resources.getQuantityString(plural, count, count.toString(), *more)

    private fun dried(hours: Int): String {
        val (amount, inDays) = BatchFormRules.drying(hours)
        return text(R.string.batch_form_dried, if (inDays) days.days(amount) else count(R.plurals.batch_form_hours, amount))
    }

    /** How a propagation was set up, on one line. */
    fun lastTime(row: JsonObject, container: String?): String {
        val read = BatchFormChoices.useLastTime(JsonObject(emptyMap()), row)
        fun word(key: String) = (read[key] as? JsonPrimitive)?.contentOrNull
        fun number(key: String) = (read[key] as? JsonPrimitive)?.intOrNull
        val medium = word("medium") ?: "Water"
        val aids = (read["rootingAids"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            .sortedBy { name -> BatchFormRules.rootingAids.indexOf(name).let { if (it < 0) Int.MAX_VALUE else it } }
        return listOfNotNull(
            text(R.string.batch_form_like_last_in, lower(type(word("type") ?: "Cutting")), lower(medium(medium))), container?.trim()?.ifEmpty { null },
            aids.joinToString(", ") { lower(aid(it)) }.ifEmpty { null },
            number("driedForHours")?.let(::dried),
            number("waterChangeDays")?.takeIf { takesWater(medium) }?.let { count(R.plurals.batch_form_water_change_summary, it) },
        ).joinToString(", ")
    }

    private fun takesWater(medium: String?) = medium == "Water" || medium == "CormRiser"

    /** The answer to when it has to be started. Empty while no day to come is picked. */
    fun readyBy(answer: BatchReadyBy, type: String, medium: String, today: LocalDate): List<String> {
        val usual = answer.usual
        val slowest = answer.slowest
        val start = answer.startBy
        val safe = answer.safeStartBy
        if (usual == null || slowest == null || start == null || safe == null)
            return listOf(text(R.string.batch_form_ready_too_few, answer.compared.toString(), "3"))
        if (start < today) return listOf(count(R.plurals.batch_form_ready_past, start.daysUntil(today), days.date(today.plus(usual, DateTimeUnit.DAY), today)))
        return listOfNotNull(
            count(R.plurals.batch_form_ready_start, usual, days.date(start, today), answer.compared.toString(), lower(type(type)), lower(medium(medium))),
            if (slowest > usual && safe >= today) count(R.plurals.batch_form_ready_safe, slowest, days.date(safe, today)) else null,
        )
    }

    override fun problem(problem: FormProblem, number: Int?): String = when (problem as? BatchFormProblem) {
        null -> super.problem(problem, number)
        BatchFormProblem.NameNeeded -> text(R.string.batch_form_err_name)
        BatchFormProblem.QualifierNeedsSpecies -> text(R.string.plant_form_err_needs_species)
        BatchFormProblem.QualifierNeedsGenus -> text(R.string.plant_form_err_needs_genus)
        BatchFormProblem.NumberNotValid -> text(R.string.plant_form_err_number)
        BatchFormProblem.CountsNegative -> text(R.string.batch_form_err_counts_negative)
        BatchFormProblem.StartWithOne -> text(R.string.batch_form_err_start_with_one)
        BatchFormProblem.CountBelowUsed -> text(R.string.batch_form_err_count_used, number.toString())
        BatchFormProblem.RootedBeforeStart -> text(R.string.batch_form_err_rooted_before)
        BatchFormProblem.SignBeforeStart -> text(R.string.batch_form_err_sign_before)
        BatchFormProblem.SignFuture -> text(R.string.batch_form_err_sign_future)
        BatchFormProblem.CameUpNegative -> text(R.string.batch_form_err_up_negative)
        BatchFormProblem.CameUpMoreThanSown -> text(R.string.batch_form_err_up_more)
        BatchFormProblem.SeedBeforeSown -> text(R.string.batch_form_err_seed_before)
        BatchFormProblem.SeedFuture -> text(R.string.batch_form_err_seed_future)
        BatchFormProblem.CormSize -> text(if (units.inches) R.string.batch_form_err_corm_inches else R.string.batch_form_err_corm)
        BatchFormProblem.DormantFuture -> text(R.string.batch_form_err_dormant)
        BatchFormProblem.SwapNegative -> text(R.string.batch_form_err_swap)
        BatchFormProblem.WaterChangeDays -> text(R.string.batch_form_err_water_change, number.toString())
        BatchFormProblem.DryTime -> text(R.string.batch_form_err_dry)
        BatchFormProblem.PottedUpBelowPlants -> count(R.plurals.batch_form_err_potted_below, number ?: 0)
    }

    override fun numberName(key: String?): String? = when (key) {
        "initialCount" -> text(R.string.batch_form_how_many)
        "waterChangeDays" -> text(R.string.batch_form_water_change)
        "cormSizeMm" -> text(R.string.batch_form_corm_size, smallUnit)
        "spareCount" -> text(R.string.batch_form_spare)
        "pottedUpCount" -> text(R.string.prop_tl_kind_potted_up)
        "givenAwayCount" -> text(R.string.prop_tl_kind_gave_away)
        "failedCount" -> text(R.string.prop_stage_failed)
        "seedsGerminated" -> text(R.string.batch_form_came_up)
        else -> null
    }

    /** What a folded part says beside its title. Empty when there is nothing to say. */
    fun summary(fold: BatchFold, draft: BatchFormDraft, ui: FormUi): String {
        val form = draft.form
        return when (fold) {
            BatchFold.Number -> form.text("collectionNumber").trim()
            BatchFold.Where -> (ui.records.places.nameOf(form.placeId) ?: form.newRoom.orEmpty().trim()).let { room ->
                listOf(room, form.newSpot.orEmpty().trim()).filter { it.isNotEmpty() }.joinToString(" · ")
            }
            BatchFold.Arrival -> arrival(form)
            BatchFold.Setup -> listOfNotNull(
                draft.container?.trim()?.ifEmpty { null },
                form.names("rootingAids").joinToString(", ", transform = ::aid).ifEmpty { null },
                draft.driedForHours?.let(::dried),
                form.whole("waterChangeDays")?.takeIf { it > 0 && draft.shows.waterChange }?.let { count(R.plurals.batch_form_water_change_summary, it) },
                form.text("experiment").trim().ifEmpty { null },
            ).joinToString(" · ")
            BatchFold.About -> short(form.text("notes"))
            BatchFold.Traits -> form.names("traits").joinToString(", ")
            BatchFold.Sitter -> short(form.text("sitterNote"))
            BatchFold.Swap -> spare(draft).takeIf { it > 0 }?.let { text(R.string.prop_card_to_swap, it) }.orEmpty()
            BatchFold.Progress -> listOfNotNull(
                stage(form.choice("stage") ?: "Started", form.choice("type") == "Seed"),
                form.day("firstRootOn")?.let { text(R.string.batch_form_sum_first_root, days.date(it, ui.today)) },
                form.day("firstLeafOn")?.let { text(R.string.batch_form_sum_first_leaf, days.date(it, ui.today)) },
                propagations.outcome(form.whole("pottedUpCount") ?: 0, form.whole("givenAwayCount") ?: 0, form.whole("failedCount") ?: 0).ifEmpty { null },
            ).joinToString(" · ")
        }
    }

    /** Never more for swap than there are left. */
    private fun spare(draft: BatchFormDraft): Int {
        fun count(key: String) = draft.form.whole(key) ?: 0
        val used = listOf("pottedUpCount", "givenAwayCount", "failedCount", "splitOffCount").sumOf(::count)
        return minOf(count("spareCount"), count("initialCount") - used)
    }
}
