package app.stikling.core.care

import kotlinx.datetime.LocalDate

/**
 * How much the plants in the collection speed up or slow down in a month compared with their own
 * usual pace, so a plant with little history can borrow from the others. Only plants without a
 * grow light belong in it, since a light takes the seasons away.
 */
object WateringSeasonFactor {
    private const val GAPS_PER_PLANT = 6
    private const val RATIOS_NEEDED = 8
    private const val PLANTS_NEEDED = 2

    /**
     * Above 1 means the gaps run longer than usual that month. Null unless at least
     * [RATIOS_NEEDED] gaps from at least [PLANTS_NEEDED] plants say something, where a plant only
     * counts once it has [GAPS_PER_PLANT] gaps to find its own usual from.
     *
     * [unlitPlants] is each plant with its gaps, from [WateringGuess.gaps].
     */
    fun forMonth(
        unlitPlants: Iterable<Pair<PlantCareSubject, List<Pair<LocalDate, Int>>>>,
        month: Int,
    ): Double? {
        val ratios = mutableListOf<Double>()
        var plants = 0

        for ((_, gaps) in unlitPlants) {
            if (gaps.size < GAPS_PER_PLANT) continue

            val usual = gaps.map { it.second }.sorted()[gaps.size / 2]
            val these = gaps
                .filter { it.first.month.ordinal + 1 == month }
                .map { it.second.toDouble() / usual }
            if (these.isEmpty()) continue

            ratios.addAll(these)
            plants++
        }

        if (ratios.size < RATIOS_NEEDED || plants < PLANTS_NEEDED) return null

        ratios.sort()
        val middle = ratios.size / 2
        return if (ratios.size % 2 == 1) {
            ratios[middle]
        } else {
            (ratios[middle - 1] + ratios[middle]) / 2
        }
    }
}
