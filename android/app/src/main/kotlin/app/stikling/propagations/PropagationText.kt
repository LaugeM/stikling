package app.stikling.propagations

import app.stikling.displayFormats
import android.content.res.Resources
import app.stikling.R
import app.stikling.core.care.TimelineKind
import app.stikling.core.model.*
import app.stikling.core.propagations.*
import app.stikling.plants.DiaryText
import app.stikling.plants.historyLabels
import kotlinx.datetime.daysUntil
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toJavaLocalDate
import kotlinx.serialization.json.*

internal class PropagationText(private val resources: Resources, inches: Boolean = false) {
    // The history also has lines that plants and propagations share
    val diary = DiaryText(resources, resources.getString(R.string.today_language), inches)
    private val format = displayFormats.fullDate(resources.configuration.locales[0])

    fun comparisonCaution(factors: List<ExperimentFactor>): String {
        val words = factors.map { f -> text(when (f) {
            ExperimentFactor.Medium -> R.string.plant_stats_thing_medium
            ExperimentFactor.Type -> R.string.plant_stats_thing_type
            ExperimentFactor.Plant -> R.string.plant_stats_thing_plant
            ExperimentFactor.StartMonth -> R.string.plant_stats_thing_start_month
            ExperimentFactor.RootingAids -> R.string.plant_stats_thing_rooting_aids
            ExperimentFactor.Drying -> R.string.plant_stats_thing_drying
            ExperimentFactor.Place -> R.string.plant_stats_thing_place
        }) }
        return text(R.string.prop_experiment_differences, words.joinToString(", "))
    }

    fun experimentLabel(group: BatchExperiment, row: Batch): String {
        val medium = medium(row.propagation.medium)
        if (group.eachHasOwnMedium) return medium
        val difference = when (group.distinguishingFactor(row)) {
            ExperimentFactor.Place -> row.place
            ExperimentFactor.Type -> typeName(row.propagation.type)
            ExperimentFactor.RootingAids -> row.experimentAids?.mapNotNull { historyLabels["RootingAid.$it"]?.let { label -> text(label) } }?.joinToString(", ")
            ExperimentFactor.Drying -> row.dryingHours?.takeIf { it > 0 }?.let { hours ->
                if (hours >= 24 && hours % 24 == 0) diary.days(hours / 24)
                else resources.getQuantityString(R.plurals.batch_form_hours, hours, hours.toString())
            } ?: text(R.string.prop_experiment_no_drying)
            ExperimentFactor.StartMonth -> row.propagation.startedOn.toJavaLocalDate().month.getDisplayName(
                java.time.format.TextStyle.FULL_STANDALONE, resources.configuration.locales[0])
            else -> row.displayName
        }?.ifBlank { null } ?: return medium
        return if (group.oneMedium) "$difference · $medium" else "$medium · $difference"
    }

    fun experimentMilestones(row: Batch): String? = buildList {
        row.cormSizeMm?.toBigDecimalOrNull()?.let { add(text(R.string.prop_experiment_corm, diary.cormSize(it))) }
        row.firstRootDay?.let { add(text(R.string.prop_experiment_first_root, it)) }
        row.firstLeafDay?.let { add(text(R.string.prop_experiment_first_leaf, it)) }
    }.joinToString(" · ").takeIf(String::isNotEmpty)?.replaceFirstChar(Char::uppercaseChar)

    fun date(day: LocalDate): String = day.toJavaLocalDate().format(format)
    private fun text(id: Int, vararg args: Any) = resources.getString(id, *args)

    fun stage(value: PropagationStage?, seed: Boolean = false) = text(when (value) {
        PropagationStage.Started -> if (seed) R.string.prop_stage_sown else R.string.prop_stage_started
        PropagationStage.Rooting -> if (seed) R.string.prop_stage_germinating else R.string.prop_stage_rooting
        PropagationStage.Rooted -> if (seed) R.string.prop_stage_sprouted else R.string.prop_stage_rooted
        PropagationStage.Done -> R.string.prop_stage_done
        PropagationStage.Failed -> R.string.prop_stage_failed
        null -> R.string.prop_unknown_stage
    })

    private fun type(value: PropagationType) = typeName(value).lowercase()

    fun typeName(value: PropagationType) = text(when (value) {
        PropagationType.Cutting -> R.string.prop_type_cutting
        PropagationType.Corm -> R.string.prop_type_corm
        PropagationType.Offset -> R.string.prop_type_offset
        PropagationType.Seed -> R.string.prop_type_seed
        PropagationType.Division -> R.string.prop_type_division
        PropagationType.AirLayer -> R.string.prop_type_air_layer
        PropagationType.Leaf -> R.string.prop_type_leaf
        PropagationType.Other -> R.string.prop_type_other
    })

    fun medium(value: GrowingMedium) = text(when (value) {
        GrowingMedium.Soil -> R.string.prop_medium_soil
        GrowingMedium.OrchidBark -> R.string.prop_medium_orchid_bark
        GrowingMedium.Leca -> R.string.prop_medium_leca
        GrowingMedium.Pon -> R.string.prop_medium_pon
        GrowingMedium.Perlite -> R.string.prop_medium_perlite
        GrowingMedium.Sphagnum -> R.string.prop_medium_sphagnum
        GrowingMedium.Water -> R.string.prop_medium_water
        GrowingMedium.CormRiser -> R.string.prop_medium_corm_riser
        GrowingMedium.Other -> R.string.prop_medium_other
    })

    fun summary(batch: Batch) = with(batch.propagation) {
        buildList {
            add(text(R.string.prop_propagation_summary, startedCount, type(type), medium(medium)))
            if (isActive) {
                if (remainingCount != startedCount) add(text(R.string.prop_card_left, remainingCount))
                if (dormantSince != null) add(text(R.string.prop_card_dormant))
                if (batch.spareAvailable > 0) add(text(R.string.prop_card_to_swap, batch.spareAvailable))
            } else {
                add(outcome(this@with).ifEmpty { text(R.string.prop_outcome_nothing_yet) })
            }
            batch.daysToRoot?.let {
                add(text(if (it == 1) R.string.prop_card_rooted_in_one else R.string.prop_card_rooted_in_other, it))
            }
        }.joinToString(" · ")
    }

    private fun outcome(p: Propagation) = outcome(p.pottedUpCount, p.givenAwayCount, p.failedCount)

    fun outcome(pottedUp: Int, givenAway: Int, failed: Int) = buildList {
        if (pottedUp > 0) add(text(R.string.prop_det_count_potted, pottedUp))
        if (givenAway > 0) add(text(R.string.prop_det_count_given, givenAway))
        if (failed > 0) add(text(R.string.prop_det_count_failed, failed))
    }.joinToString(", ")

    fun details(batch: Batch) = with(batch.propagation) {
        val counts = buildList {
            add(text(R.string.prop_det_count_started, initialCount))
            outcome(this@with).takeIf { it.isNotEmpty() }?.let { add(it) }
            if (splitOffCount > 0) add(text(R.string.prop_det_count_split, splitOffCount))
            if (isActive && remainingCount != initialCount) add(text(R.string.prop_card_left, remainingCount))

        }
        buildList {
            fun row(label: Int, value: String?) {
                if (value != null) add(text(label) to value)
            }
            row(R.string.prop_det_count, counts.joinToString(", "))
            row(R.string.prop_det_started, batch.started?.let(::date))
            if (type == PropagationType.Seed) batch.germinated?.let { up ->
                val count = if (initialCount <= 0) text(R.string.prop_det_seeds_up, up, initialCount)
                    else text(R.string.cutting_setup_seeds_rate, up, initialCount,
                        kotlin.math.round(up.toDouble() / initialCount * 100).toInt())
                row(R.string.cutting_seed_count, count)
                row(R.string.prop_det_first_seedling_up, batch.firstSeedling?.let(::date))
            }
            row(R.string.prop_stage_rooted, batch.rooted?.let(::date))
            row(R.string.prop_finished, finishedOn?.let(::date))
            row(R.string.prop_dormant, dormantSince?.let { start ->
                if (start == batch.today) text(R.string.cutting_dormant_since_today)
                else text(R.string.cutting_dormant_since, date(start), diary.days(start.daysUntil(batch.today).coerceAtLeast(0)))
            })
            batch.cormSizeMm?.toBigDecimalOrNull()?.let { row(R.string.cutting_setup_corm_size, diary.cormSize(it)) }
            batch.dryingHours?.let { hours ->
                row(R.string.cutting_setup_dried, if (hours >= 24 && hours % 24 == 0) diary.days(hours / 24)
                    else resources.getQuantityString(R.plurals.batch_form_hours, hours, hours.toString()))
            }
        }
    }

    fun aids(names: List<String>) = names.mapNotNull { name ->
        historyLabels["RootingAid.$name"]?.let { text(it) }
    }.joinToString(", ")

    fun poorArrival(setup: CuttingSetup): String? {
        if (!setup.poorArrival) return null
        val words = app.stikling.sellers.SellersText(resources, text(R.string.today_language))
        return if (setup.arrivalProblems.isEmpty()) text(R.string.promises_sellers_arrived_poor)
            else text(R.string.promises_sellers_arrived_poor_with, setup.arrivalProblems.joinToString(", ") { words.problem(it) })
    }

    fun care(log: BatchCare) = care(log.kind, log.feed, log.moisture)

    fun care(kind: PropagationCareKind?, feed: String?, moisture: Int?) = when (kind) {
        PropagationCareKind.Watered -> feed?.let { text(R.string.prop_care_watered_with, it) }
            ?: text(R.string.prop_care_watered)
        PropagationCareKind.ChangedWater -> feed?.let { text(R.string.prop_care_changed_water_with, it) }
            ?: text(R.string.prop_care_changed_water)
        PropagationCareKind.MoistureReading -> moisture?.let { text(R.string.prop_care_moisture, it) }
            ?: text(R.string.prop_care)
        null -> text(R.string.prop_care)
    }

    fun title(entry: BatchEntry) = text(when (entry.event) {
        TimelineEvent.PottedUp -> R.string.prop_tl_kind_potted_up
        TimelineEvent.Failed -> R.string.prop_tl_kind_failed
        TimelineEvent.GaveAway -> R.string.prop_tl_kind_gave_away
        TimelineEvent.LookedOver -> R.string.prop_tl_kind_looked_over
        TimelineEvent.Flowering -> R.string.prop_tl_kind_flowering
        TimelineEvent.Arrived -> R.string.prop_tl_kind_arrived
        TimelineEvent.Problem -> R.string.prop_tl_kind_problem
        TimelineEvent.Identified -> R.string.prop_tl_kind_identified
        TimelineEvent.NewLeaf -> R.string.prop_tl_kind_new_leaf
        TimelineEvent.Pest -> R.string.prop_tl_kind_pest
        TimelineEvent.Measured -> R.string.prop_measured
        TimelineEvent.MovedHouse -> R.string.prop_moved
        null -> when (entry.kind) {
            TimelineKind.Note -> R.string.prop_tl_kind_note
            TimelineKind.Photo -> R.string.prop_tl_kind_photo
            TimelineKind.Created -> R.string.prop_tl_kind_added
            TimelineKind.Propagated -> R.string.prop_tl_kind_propagated
            else -> R.string.prop_tl_kind_updated
        }
    })

    // The web saves the English text alongside the lines. Keep it when a line is newer than this reader.
    fun body(entry: BatchEntry): String? {
        if (entry.kind == TimelineKind.Note) return entry.text
        return lines(entry.text, entry.lines, entry.kind, entry.event)
    }

    fun lines(saved: String?, lines: List<JsonObject>, kind: TimelineKind? = null, event: TimelineEvent? = null): String? =
        diary.lines(saved, lines, kind, event) { line(it) ?: diary.line(it) }

    private fun line(line: JsonObject): String? {
        val key = (line["key"] as? JsonPrimitive)?.content
        val id = when (key) {
            "Started" -> R.string.prop_started
            "StageChanged" -> R.string.prop_stage_changed
            "MediumChanged" -> R.string.prop_medium_changed
            "FirstRootOnDay" -> R.string.prop_first_root_on_day
            "FirstLeafOnDay" -> R.string.prop_first_leaf_on_day
            "SeedsCameUp" -> R.string.prop_seeds_came_up
            "NewSetup" -> R.string.prop_new_setup
            "CountChanged" -> R.string.prop_count_changed
            "PottedUpChanged" -> R.string.prop_potted_up_changed
            "FailedChanged" -> R.string.prop_failed_changed
            "GivenAwayChanged" -> R.string.prop_given_away_changed
            "IdentifiedAs" -> R.string.prop_identified_as
            "PottedUp" -> R.string.prop_potted_up
            "Failed" -> R.string.prop_failed
            "FailedWithNote" -> R.string.prop_failed_with_note
            "GaveAway" -> R.string.prop_gave_away
            "GaveToWho" -> R.string.prop_gave_to_who
            "SplitOff" -> R.string.prop_split_off
            "SplitOffFrom" -> R.string.prop_split_off_from
            "FirstRootCleared" -> R.string.prop_first_root_cleared
            "FirstLeafCleared" -> R.string.prop_first_leaf_cleared
            "SeedCountCleared" -> R.string.prop_seed_count_cleared
            "BatchOf" -> R.string.prop_batch_of
            "FailedWithReasonNote" -> R.string.prop_failed_with_reason_note
            "FailedWithReason" -> R.string.prop_failed_with_reason
            "FinishedAll" -> R.string.prop_finished_all
            "FinishedPottedGiven" -> R.string.prop_finished_potted_given
            "FinishedPottedFailed" -> R.string.prop_finished_potted_failed
            "FinishedGivenFailed" -> R.string.prop_finished_given_failed
            "FinishedPotted" -> R.string.prop_finished_potted
            "FinishedGiven" -> R.string.prop_finished_given
            "FinishedFailed" -> R.string.prop_finished_failed
            "FinishedNothing" -> R.string.prop_finished_nothing
            "SoldCuttings" -> R.string.prop_sold_cuttings
            "SoldToWho" -> R.string.prop_sold_to_who
            else -> return null
        }
        val args = line["args"] as? JsonArray ?: return null
        val values = args.map { item ->
            val arg = item as? JsonObject ?: return null
            fun field(key: String) = (arg[key] as? JsonPrimitive)?.contentOrNull
            field("text") ?: field("number")?.let(diary::number) ?: field("enum")?.let { token ->
                val name = token.substringAfter('.')
                when (token.substringBefore('.')) {
                    "PropagationStage" -> stage(PropagationStage.entries.find { it.name == name } ?: return null)
                    "GrowingMedium" -> medium(GrowingMedium.entries.find { it.name == name } ?: return null)
                    "PropagationType" -> type(PropagationType.entries.find { it.name == name } ?: return null)
                    "FailReason" -> text(when (name) {
                        "Rotted" -> R.string.prop_fail_reason_rotted
                        "DriedOut" -> R.string.prop_fail_reason_dried_out
                        "Pests" -> R.string.prop_fail_reason_pests
                        "Mould" -> R.string.prop_fail_reason_mould
                        "NeverRooted" -> R.string.prop_fail_reason_never_rooted
                        "DontKnow" -> R.string.prop_fail_reason_dont_know
                        else -> return null
                    })
                    else -> return null
                }
            } ?: return null
        }
        return try { text(id, *values.toTypedArray()) } catch (_: java.util.IllegalFormatException) { null }
    }
}
