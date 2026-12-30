package app.stikling.core.problems

import app.stikling.core.model.ProblemSign
import app.stikling.core.problems.SymptomCauseKind.*
import app.stikling.core.problems.SymptomSource.*

/** Which leaves show it. */
enum class WhichLeaves { NotSure, Older, Newest, AllOver }

/** How fast it came on. */
enum class HowFast { NotSure, FewDays, Weeks }

enum class SoilNow { NotSure, Wet, Damp, Dry }

/** The causes the check can list, in the order of docs/dev/symptom-check.md. Ties keep this order. */
enum class SymptomCauseKind {
    TooWet, TooDry, TooLittleLight, TooMuchSun, RecentChange, Cold, DryAir, Salts, Hungry, RootsFillPot, Pests, LeafSpot,
    Ageing, Rest,
}

/** Where a cause comes from. */
enum class SymptomSource(val url: String) {
    UcIpm("https://ipm.ucanr.edu/home-and-landscape/houseplant-problems/"),
    Rhs("https://www.rhs.org.uk/prevention-protection/leaf-damage-on-houseplants"),
    Caes("https://portal.ct.gov/-/media/caes/documents/publications/fact_sheets/plant_pathology_and_ecology/diagnosisofcommonhouseplantproblems0503rpdf.pdf"),
    Isu("https://yardandgarden.extension.iastate.edu/faq/what-causes-leaves-my-houseplant-turn-yellow-or-brown-and-drop"),
}

/** The numbers the ranking runs on, the same as `SymptomScoring` in the web app's Core. */
object SymptomScoring {
    /** Points for each sign a cause explains. */
    const val PER_SIGN = 2

    /** Added for each picked sign that this cause is the only one to explain. */
    const val PER_ONLY_CAUSE = 1

    /** Points for each fact or answer that moves a cause up, and taken off for each that moves it down. */
    const val PER_MOVE = 1

    /** A cause is listed from this many points. */
    const val LISTED_AT = 3

    /** At most this many causes are listed. More than this many tied at the top say nothing clear. */
    const val MAX_LISTED = 3

    /** A meter reading from this value on is in the wet part. */
    const val METER_WET_FROM = 7

    /** A meter reading up to this value is in the dry part, unless the plant has a watering level of its own. */
    const val METER_DRY_TO = 3

    /** A reading this recent fills in the soil answer. */
    const val METER_FILLS_SOIL_DAYS = 2

    /** A reading older than this says nothing about the soil now. */
    const val METER_FRESH_DAYS = 7

    /** Arrived, repotted or moved within this many days counts as a recent change. */
    const val RECENT_CHANGE_DAYS = 28

    /** Watered within this many days counts as watered recently. */
    const val WATERED_RECENTLY_DAYS = 2

    /** Fed within this many days counts as fed in the last month. */
    const val FED_LAST_MONTH_DAYS = 30

    /** The feeding is counted over this many days, which is 3 months. */
    const val FEEDING_WINDOW_DAYS = 91

    /** Fed on more days than this in the feeding window counts as fed often. */
    const val FED_OFTEN_ABOVE = 3

    /** Not repotted for this many years counts as long ago. */
    const val NOT_REPOTTED_YEARS = 2
}

/** [because] is the facts that moved it up, and [sources] those that name it for the signs picked. */
data class SymptomCause(
    val kind: SymptomCauseKind, val points: Int, val because: List<SymptomFactKind>, val sources: List<SymptomSource>,
)

/**
 * Ranks the likely causes of what someone sees on a plant, as `SymptomCheck` in the web app's Core does. Both follow
 * docs/dev/symptom-check.md: a change to one is a change to the others. A cause is only considered for a sign a source gives
 * it for, and what the app knows only moves it up or down. It never says what to do.
 */
object SymptomCheck {
    private class Explains(
        val cause: SymptomCauseKind, val sign: ProblemSign, val needs: WhichLeaves?, vararg val sources: SymptomSource,
    )

    // The document names no source for the leaf drop of ageing, or for any of the signs of rest
    private val signs = listOf(
        Explains(TooWet, ProblemSign.YellowLeaves, null, UcIpm, Rhs, Isu),
        Explains(TooWet, ProblemSign.Drooping, null, UcIpm, Caes),
        Explains(TooWet, ProblemSign.LeafDrop, null, UcIpm, Caes),
        Explains(TooWet, ProblemSign.RootRot, null, UcIpm),
        Explains(TooWet, ProblemSign.MushyStem, null, UcIpm),
        Explains(TooWet, ProblemSign.Edema, null, Rhs),
        Explains(TooWet, ProblemSign.Spots, null, Caes, UcIpm),
        Explains(TooWet, ProblemSign.BrownTips, null, UcIpm, Rhs),

        Explains(TooDry, ProblemSign.Drooping, null, UcIpm),
        Explains(TooDry, ProblemSign.BrownTips, null, UcIpm, Rhs),
        Explains(TooDry, ProblemSign.LeafDrop, null, UcIpm, Caes),
        Explains(TooDry, ProblemSign.YellowLeaves, null, Rhs, Isu),
        Explains(TooDry, ProblemSign.PaleNewGrowth, null, Caes),

        Explains(TooLittleLight, ProblemSign.Leggy, null, UcIpm),
        Explains(TooLittleLight, ProblemSign.YellowLeaves, WhichLeaves.Older, UcIpm, Rhs),
        Explains(TooLittleLight, ProblemSign.LeafDrop, null, UcIpm, Isu),
        Explains(TooLittleLight, ProblemSign.LostVariegation, null, Rhs),
        Explains(TooLittleLight, ProblemSign.PaleNewGrowth, null, Caes),

        Explains(TooMuchSun, ProblemSign.Sunburn, null, UcIpm),
        Explains(TooMuchSun, ProblemSign.Spots, null, Rhs, UcIpm),
        Explains(TooMuchSun, ProblemSign.BrownTips, null, UcIpm),
        Explains(TooMuchSun, ProblemSign.YellowLeaves, WhichLeaves.AllOver, UcIpm),
        Explains(TooMuchSun, ProblemSign.Drooping, null, UcIpm),

        Explains(RecentChange, ProblemSign.LeafDrop, null, UcIpm, Caes),
        Explains(RecentChange, ProblemSign.Drooping, null, UcIpm),
        Explains(RecentChange, ProblemSign.YellowLeaves, null, Isu),

        Explains(Cold, ProblemSign.LeafDrop, null, Caes, Isu),
        Explains(Cold, ProblemSign.YellowLeaves, null, Rhs, Isu),
        Explains(Cold, ProblemSign.Spots, null, UcIpm),
        Explains(Cold, ProblemSign.Drooping, null, Caes),

        Explains(DryAir, ProblemSign.BrownTips, null, UcIpm, Rhs, Caes, Isu),

        Explains(Salts, ProblemSign.BrownTips, null, UcIpm, Caes),
        Explains(Salts, ProblemSign.Drooping, null, Caes),

        Explains(Hungry, ProblemSign.YellowLeaves, WhichLeaves.Older, UcIpm),
        Explains(Hungry, ProblemSign.PaleNewGrowth, null, Caes),
        Explains(Hungry, ProblemSign.PaleLeaves, null, Caes),

        Explains(RootsFillPot, ProblemSign.YellowLeaves, WhichLeaves.Older, UcIpm),
        Explains(RootsFillPot, ProblemSign.LeafDrop, null, UcIpm),
        Explains(RootsFillPot, ProblemSign.Drooping, null, UcIpm),

        Explains(Pests, ProblemSign.Speckled, null, UcIpm),
        Explains(Pests, ProblemSign.Sticky, null, UcIpm),
        Explains(Pests, ProblemSign.Curled, null, Caes),
        Explains(Pests, ProblemSign.YellowLeaves, null, UcIpm),
        Explains(Pests, ProblemSign.LeafDrop, null, UcIpm),

        Explains(LeafSpot, ProblemSign.Spots, null, UcIpm, Rhs, Caes),

        Explains(Ageing, ProblemSign.YellowLeaves, null, Rhs, Isu),

        Explains(Rest, ProblemSign.YellowLeaves, null),
        Explains(Rest, ProblemSign.LeafDrop, null),
        Explains(Rest, ProblemSign.Drooping, null),
    )

    /**
     * The up to three likeliest causes for the signs, best first. Empty when nothing reaches the bar or more than three tie at
     * the top, and then the general checks are shown instead.
     */
    fun rank(
        signs: Collection<ProblemSign>, leaves: WhichLeaves, speed: HowFast, soil: SoilNow, facts: SymptomFacts,
    ): List<SymptomCause> {
        val scored = SymptomCauseKind.entries.mapNotNull { cause ->
            if (!isListable(cause, leaves, speed, facts)) return@mapNotNull null
            val explained = this.signs.filter { it.cause == cause && it.sign in signs && (it.needs == null || it.needs == leaves) }
            if (explained.isEmpty()) return@mapNotNull null
            // A sign that no other cause explains, like sticky leaves, is enough to list this one on its own
            val onlyCause = explained.count { mine -> this.signs.none { it.sign == mine.sign && it.cause != cause } }
            val tally = Tally(explained.size * SymptomScoring.PER_SIGN + onlyCause * SymptomScoring.PER_ONLY_CAUSE)
            tally.adjust(cause, leaves, speed, soil, facts)
            if (tally.points < SymptomScoring.LISTED_AT) return@mapNotNull null
            SymptomCause(cause, tally.points, tally.because.toList(), explained.flatMap { it.sources.toList() }.distinct().sorted())
        }
        val best = scored.maxOfOrNull { it.points } ?: return emptyList()
        if (scored.count { it.points == best } > SymptomScoring.MAX_LISTED) return emptyList()
        // The sort is stable, so equal points stay in the order of the causes
        return scored.sortedByDescending { it.points }.take(SymptomScoring.MAX_LISTED)
    }

    /** The soil answer a meter reading fills in. */
    fun soilFromMeter(reading: Int, dryAt: Int = SymptomScoring.METER_DRY_TO) = when {
        reading >= SymptomScoring.METER_WET_FROM -> SoilNow.Wet
        reading <= dryAt -> SoilNow.Dry
        else -> SoilNow.Damp
    }

    // Some causes are only worth listing when something else says so
    private fun isListable(cause: SymptomCauseKind, leaves: WhichLeaves, speed: HowFast, facts: SymptomFacts) = when (cause) {
        RecentChange -> facts.changes.isNotEmpty() || speed == HowFast.FewDays
        Ageing -> leaves == WhichLeaves.Older
        Rest -> facts.resting
        else -> true
    }

    private class Tally(var points: Int) {
        val because = linkedSetOf<SymptomFactKind>()

        fun up(moves: Boolean, vararg facts: SymptomFactKind) {
            if (!moves) return
            points += SymptomScoring.PER_MOVE
            because += facts
        }

        fun down(moves: Boolean) {
            if (moves) points -= SymptomScoring.PER_MOVE
        }

        fun adjust(cause: SymptomCauseKind, leaves: WhichLeaves, speed: HowFast, soil: SoilNow, f: SymptomFacts) {
            /** Moves it up when the fact is there, and gives it as the reason. */
            fun upFor(fact: SymptomFactKind) = up(f.has(fact), fact)
            when (cause) {
                TooWet -> {
                    up(soil == SoilNow.Wet)
                    up(f.meter != null && f.meter.value >= SymptomScoring.METER_WET_FROM, SymptomFactKind.MeterReading)
                    upFor(SymptomFactKind.LikesDryOut)
                    upFor(SymptomFactKind.Resting)
                    down(soil == SoilNow.Dry)
                    down(f.waterCulture)
                }
                TooDry -> {
                    up(soil == SoilNow.Dry)
                    up(f.meter != null && f.meter.value <= f.dryAt, SymptomFactKind.MeterReading)
                    upFor(SymptomFactKind.LongerThanUsual)
                    upFor(SymptomFactKind.NotRepotted)
                    down(soil == SoilNow.Wet)
                    down(f.wateredRecently)
                }
                TooLittleLight -> {
                    upFor(SymptomFactKind.DarkerThanItLikes)
                    upFor(SymptomFactKind.Moved)
                    upFor(SymptomFactKind.DarkerHalf)
                    down(f.light == LightFit.Brighter)
                }
                TooMuchSun -> {
                    upFor(SymptomFactKind.BrighterThanItLikes)
                    upFor(SymptomFactKind.Moved)
                    down(f.light == LightFit.Darker)
                }
                RecentChange -> {
                    up(f.changes.isNotEmpty(), *f.changes.map { it.kind.fact }.toTypedArray())
                    up(speed == HowFast.FewDays)
                }
                Cold -> {
                    up(speed == HowFast.FewDays)
                    upFor(SymptomFactKind.HeatingHalf)
                }
                DryAir -> {
                    upFor(SymptomFactKind.LikesHumidity)
                    upFor(SymptomFactKind.HeatingHalf)
                }
                Salts -> {
                    upFor(SymptomFactKind.FedOften)
                    upFor(SymptomFactKind.NotRepotted)
                }
                Hungry -> {
                    up(f.has(SymptomFactKind.NotFed) && !f.resting, SymptomFactKind.NotFed)
                    upFor(SymptomFactKind.NotRepotted)
                    down(f.fedLastMonth)
                    down(f.resting)
                }
                RootsFillPot -> upFor(SymptomFactKind.NotRepotted)
                Pests -> {
                    upFor(SymptomFactKind.PestCase)
                    upFor(SymptomFactKind.Arrived)
                }
                LeafSpot -> {
                    upFor(SymptomFactKind.Arrived)
                    up(soil == SoilNow.Wet)
                }
                // The document gives these two no moves of their own, only the condition for being listed. Without a point for it
                // they could never beat the causes that explain the same signs.
                Ageing -> up(leaves == WhichLeaves.Older)
                Rest -> upFor(SymptomFactKind.Resting)
            }
        }
    }
}
