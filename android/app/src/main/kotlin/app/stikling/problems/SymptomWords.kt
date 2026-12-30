package app.stikling.problems

import app.stikling.R
import app.stikling.core.problems.HowFast
import app.stikling.core.problems.SoilNow
import app.stikling.core.problems.SymptomCauseKind
import app.stikling.core.problems.SymptomFactKind
import app.stikling.core.problems.SymptomFactLine
import app.stikling.core.problems.SymptomSource
import app.stikling.core.problems.WhichLeaves

/** The words of the symptom check, `SymptomText` on the web. They say what to look at and never what to do. */
internal object SymptomWords {
    val leaves = listOf(
        WhichLeaves.Older to R.string.symptoms_leaves_older, WhichLeaves.Newest to R.string.symptoms_leaves_newest,
        WhichLeaves.AllOver to R.string.symptoms_leaves_all_over, WhichLeaves.NotSure to R.string.symptoms_not_sure,
    )
    val speeds = listOf(
        HowFast.FewDays to R.string.symptoms_fast_few_days, HowFast.Weeks to R.string.symptoms_fast_weeks,
        HowFast.NotSure to R.string.symptoms_not_sure,
    )
    val soils = listOf(
        SoilNow.Wet to R.string.symptoms_soil_wet, SoilNow.Damp to R.string.symptoms_soil_damp,
        SoilNow.Dry to R.string.symptoms_soil_dry, SoilNow.NotSure to R.string.symptoms_not_sure,
    )

    /** What is worth a look whatever it is, when the answers don't point to one cause. */
    val general = listOf(
        R.string.symptoms_general_soil, R.string.symptoms_general_roots, R.string.symptoms_general_light, R.string.symptoms_general_leaves,
    )

    fun name(cause: SymptomCauseKind) = when (cause) {
        SymptomCauseKind.TooWet -> R.string.symptoms_cause_too_wet
        SymptomCauseKind.TooDry -> R.string.symptoms_cause_too_dry
        SymptomCauseKind.TooLittleLight -> R.string.symptoms_cause_too_little_light
        SymptomCauseKind.TooMuchSun -> R.string.symptoms_cause_too_much_sun
        SymptomCauseKind.RecentChange -> R.string.symptoms_cause_recent_change
        SymptomCauseKind.Cold -> R.string.symptoms_cause_cold
        SymptomCauseKind.DryAir -> R.string.symptoms_cause_dry_air
        SymptomCauseKind.Salts -> R.string.symptoms_cause_salts
        SymptomCauseKind.Hungry -> R.string.symptoms_cause_hungry
        SymptomCauseKind.RootsFillPot -> R.string.symptoms_cause_roots_fill_pot
        SymptomCauseKind.Pests -> R.string.symptoms_cause_pests
        SymptomCauseKind.LeafSpot -> R.string.symptoms_cause_leaf_spot
        SymptomCauseKind.Ageing -> R.string.symptoms_cause_ageing
        SymptomCauseKind.Rest -> R.string.symptoms_cause_rest
    }

    /** What to look at for a cause, one line each. */
    fun checks(cause: SymptomCauseKind) = when (cause) {
        SymptomCauseKind.TooWet ->
            listOf(R.string.symptoms_check_too_wet_1, R.string.symptoms_check_too_wet_2, R.string.symptoms_check_too_wet_3)
        SymptomCauseKind.TooDry -> listOf(R.string.symptoms_check_too_dry_1, R.string.symptoms_check_too_dry_2)
        SymptomCauseKind.TooLittleLight -> listOf(R.string.symptoms_check_too_little_light_1, R.string.symptoms_check_too_little_light_2)
        SymptomCauseKind.TooMuchSun -> listOf(R.string.symptoms_check_too_much_sun_1, R.string.symptoms_check_too_much_sun_2)
        SymptomCauseKind.RecentChange -> listOf(R.string.symptoms_check_recent_change_1, R.string.symptoms_check_recent_change_2)
        SymptomCauseKind.Cold -> listOf(R.string.symptoms_check_cold_1)
        SymptomCauseKind.DryAir -> listOf(R.string.symptoms_check_dry_air_1, R.string.symptoms_check_dry_air_2)
        SymptomCauseKind.Salts -> listOf(R.string.symptoms_check_salts_1, R.string.symptoms_check_salts_2)
        SymptomCauseKind.Hungry -> listOf(R.string.symptoms_check_hungry_1, R.string.symptoms_check_hungry_2)
        SymptomCauseKind.RootsFillPot -> listOf(R.string.symptoms_check_roots_fill_pot_1, R.string.symptoms_check_roots_fill_pot_2)
        SymptomCauseKind.Pests -> listOf(R.string.symptoms_check_pests_1, R.string.symptoms_check_pests_2)
        SymptomCauseKind.LeafSpot -> listOf(R.string.symptoms_check_leaf_spot_1, R.string.symptoms_check_leaf_spot_2)
        SymptomCauseKind.Ageing -> listOf(R.string.symptoms_check_ageing_1)
        SymptomCauseKind.Rest -> listOf(R.string.symptoms_check_rest_1, R.string.symptoms_check_rest_2)
    }

    fun title(source: SymptomSource) = when (source) {
        SymptomSource.UcIpm -> R.string.symptoms_source_uc_ipm
        SymptomSource.Rhs -> R.string.symptoms_source_rhs
        SymptomSource.Caes -> R.string.symptoms_source_caes
        SymptomSource.Isu -> R.string.symptoms_source_isu
    }

    /** A fact in words, like "Moved 5 days ago". */
    fun fact(words: ProblemWords, line: SymptomFactLine): String {
        fun ago(days: Int) =
            if (days <= 0) words.text(R.string.symptoms_fact_today) else words.text(R.string.symptoms_fact_ago, words.duration(days))
        val numbers = line.numbers
        return when (line.kind) {
            SymptomFactKind.Arrived -> words.text(R.string.symptoms_fact_arrived, ago(numbers[0]))
            SymptomFactKind.Repotted -> words.text(R.string.symptoms_fact_repotted, ago(numbers[0]))
            SymptomFactKind.Moved -> words.text(R.string.symptoms_fact_moved, ago(numbers[0]))
            SymptomFactKind.MeterReading -> words.text(R.string.symptoms_fact_meter, numbers[0].toString(), ago(numbers[1]))
            SymptomFactKind.WateredRecently -> words.text(R.string.symptoms_fact_watered_recently, ago(numbers[0]))
            SymptomFactKind.LongerThanUsual ->
                words.text(R.string.symptoms_fact_longer_than_usual, words.duration(numbers[0]), words.duration(numbers[1]))
            SymptomFactKind.FedOften -> words.text(R.string.symptoms_fact_fed_often, numbers[0].toString())
            SymptomFactKind.DarkerThanItLikes -> words.text(R.string.symptoms_fact_darker)
            SymptomFactKind.BrighterThanItLikes -> words.text(R.string.symptoms_fact_brighter)
            SymptomFactKind.LikesDryOut -> words.text(R.string.symptoms_fact_likes_dry_out)
            SymptomFactKind.LikesHumidity -> words.text(R.string.symptoms_fact_likes_humidity)
            SymptomFactKind.FedLastMonth -> words.text(R.string.symptoms_fact_fed_last_month)
            SymptomFactKind.NotFed -> words.text(R.string.symptoms_fact_not_fed)
            SymptomFactKind.NotRepotted -> words.text(R.string.symptoms_fact_not_repotted)
            SymptomFactKind.PestCase -> words.text(R.string.symptoms_fact_pest_case)
            SymptomFactKind.Resting -> words.text(if (line.dormant) R.string.symptoms_fact_dormant else R.string.symptoms_fact_resting)
            SymptomFactKind.WaterCulture -> words.text(R.string.symptoms_fact_water_culture)
            SymptomFactKind.DarkerHalf -> words.text(R.string.symptoms_fact_darker_half)
            SymptomFactKind.HeatingHalf -> words.text(R.string.symptoms_fact_heating_half)
        }
    }
}
