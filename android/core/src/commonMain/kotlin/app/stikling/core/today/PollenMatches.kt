package app.stikling.core.today

import app.stikling.core.model.*
import kotlin.math.round
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

/** One side of a cross as it reads now: the plant when it is in the app, else the name kept or typed, else a line saying it is gone. */
class ParentRef(val plant: Plant?, val name: String, val known: Boolean) {
    companion object {
        fun of(plantId: String?, typed: String?, plants: Map<String, Plant>, language: String): ParentRef {
            plantId?.let { plants[it] }?.let { return ParentRef(it, it.displayName(language), true) }
            typed?.takeIf { !it.all(DotNetText::isWhiteSpace) }?.let { return ParentRef(null, DotNetText.trim(it), true) }
            return ParentRef(null, TodayStrings.format(language, "ParentGone"), false)
        }
    }
}

/** A piece of pollen with where it came from resolved. */
class PollenView(val pollen: Pollen, val from: ParentRef) {
    val title get() = from.name
}

/** The words for stored pollen: how long ago it was collected and where it is kept, and nothing about how long it lasts. */
object PollenText {
    /** "Collected 3 weeks ago". Days up to two weeks, then weeks up to two months, then months. */
    fun age(collected: LocalDate, today: LocalDate, language: String): String {
        val days = maxOf(0, collected.daysUntil(today))
        if (days == 0) return TodayStrings.format(language, "PollenAgeToday")
        if (days <= 14) return TodayStrings.format(language, if (days == 1) "PollenAgeDays_One" else "PollenAgeDays_Other", days)
        if (days < 60) return TodayStrings.format(language, "PollenAgeWeeks_Other", days / 7)
        // Math.Round rounds halves to even, like round here
        val months = maxOf(2, round(days / 30.4).toInt())
        return if (months >= 24) TodayStrings.format(language, "PollenAgeYears_Other", months / 12)
        else TodayStrings.format(language, "PollenAgeMonths_Other", months)
    }

    /** "Collected 3 weeks ago · freezer". What was recorded, with no advice. */
    fun line(item: Pollen, today: LocalDate, language: String): String {
        val age = TodayStrings.format(language, "PollenCollected", age(item.collectedOn, today, language))
        val kept = item.keptIn ?: return age
        return "$age · ${where(kept, language)}"
    }

    fun where(kept: PollenStorage, language: String) = TodayStrings.format(language, when (kept) {
        PollenStorage.Freezer -> "KeptFreezer"
        PollenStorage.Fridge -> "KeptFridge"
        PollenStorage.Room -> "KeptRoom"
    })

    /** The sentence under a flowering plant on Today: "Pollen from Name. Collected 3 weeks ago". */
    fun todayLine(view: PollenView, today: LocalDate, language: String) =
        TodayStrings.format(language, "TodayPollenLine", view.title, line(view.pollen, today, language))
}

/** A plant coming into flower with the stored pollen of its genus from other plants. [since] is the day the flowering started. */
class FlowerMatch(val plant: Plant, val stage: FloweringStage, val since: LocalDate, val pollen: List<PollenView>) {
    val putOffKey get() = PutOffs.pollen(plant.id, since)
}

/**
 * Finds the plants in the collection whose newest flowering is open (buds or in flower, not done), together with the
 * pollen that isn't used up from other plants of the same genus.
 */
object PollenMatches {
    /** The pollen with its parent resolved, unused first and the newest collected first, as the pollen store lists it. */
    fun views(data: TodayData, language: String): List<PollenView> {
        val byId = data.plants.associateBy { it.id }
        return data.pollen.filterNot { it.isDeleted }
            .sortedWith(compareBy<Pollen> { it.isUsedUp }.thenByDescending { it.collectedOn })
            .map { PollenView(it, ParentRef.of(it.fromPlantId, it.fromName, byId, language)) }
    }

    fun forDay(data: TodayData, day: LocalDate, language: String = "en"): List<FlowerMatch> {
        val stored = views(data, language).filter { !it.pollen.isUsedUp }
        if (stored.isEmpty()) return emptyList()
        val crosses = data.crosses.filterNot { it.isDeleted }
        val result = mutableListOf<FlowerMatch>()
        for (plant in data.plants.filter { !it.isDeleted && it.inCollection && !isBlank(it.genus) }) {
            val now = FloweringNow.of(Flowerings.of(data.floweringMarks, plant.id, day), day)
            if (now == null || now.stale || now.stage == FloweringStage.Done) continue
            val since = now.period.start.start
            // A cross already recorded with this plant as pod parent in this flowering is what the card is for
            if (crosses.any { it.podParentPlantId == plant.id && it.pollinatedOn >= since }) continue
            val match = FlowerMatch(plant, now.stage, since, stored.filter {
                it.pollen.fromPlantId != plant.id && sameGenus(it.pollen.genus ?: it.from.plant?.genus, plant.genus)
            }.sortedByDescending { it.pollen.collectedOn })
            if (match.pollen.isEmpty() || data.putOffs.isPutOff(match.putOffKey, day)) continue
            result.add(match)
        }
        return result.sortedBy { it.plant.sortName(language) }
    }

    private fun isBlank(text: String?) = text == null || text.all(DotNetText::isWhiteSpace)

    // string.Equals(.., CurrentCultureIgnoreCase) on the trimmed names. The Danish collator on the JVM keeps
    // telling upper and lower case apart, so the English one decides whether two names are the same.
    private fun sameGenus(a: String?, b: String?) =
        !isBlank(a) && b != null && compareNames(DotNetText.trim(a!!), DotNetText.trim(b), false) == 0
}
