package app.stikling.core.today

import app.stikling.core.model.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

/**
 * One flowering of a plant, worked out from its marks. One that was never marked done because a later one began
 * is closed with [endUnknown], and a done with nothing before it is kept as a flowering of its own.
 */
class FloweringPeriod(
    val buds: LooseDate?,
    val inFlower: LooseDate?,
    val done: LooseDate?,
    val endUnknown: Boolean,
    val marks: List<FloweringMark>,
) {
    /** When it began: the buds, else the flowers, else (for a lone done) the end. */
    val start: LooseDate get() = buds ?: inFlower ?: done!!
    val hasStart get() = buds != null || inFlower != null
    val currentStage
        get() = if (done != null) FloweringStage.Done else if (inFlower != null) FloweringStage.InFlower else FloweringStage.Buds
    val isOpen get() = done == null && !endUnknown

    /** The most recent mark, as entered. Marks are ordered by their date and then creation time. */
    val lastMarkedOn: LooseDate get() = marks.last().on!!

    /** The first known day of that mark, used for age and calendar calculations only. */
    val lastMarked: LocalDate get() = lastMarkedOn.start
}

/** Only for marks that are part of a flowering, which all have one. */
private val FloweringMark.day: LocalDate get() = on!!.start

/** Works out a plant's flowerings from its marks. */
object Flowerings {
    /** After this many days without a mark, an open flowering is taken as one whose end wasn't written down. */
    const val FORGOTTEN_AFTER_DAYS = 365

    private class Builder(var buds: LooseDate? = null, var inFlower: LooseDate? = null, var done: LooseDate? = null) {
        var endUnknown = false
        val marks = mutableListOf<FloweringMark>()
    }

    /**
     * The plant's flowerings, oldest first. Deleted marks and ones with an unknown stage or no day are ignored. With [today],
     * an open flowering forgotten by then is closed too.
     */
    fun of(marks: List<FloweringMark>, plantId: String, today: LocalDate? = null): List<FloweringPeriod> {
        val sorted = marks.filter { !it.isDeleted && it.plantId == plantId && it.stage != null && it.on != null }
            .sortedWith(compareBy({ it.day }, { it.createdAt }))
        val all = mutableListOf<Builder>()
        var open: Builder? = null
        for (mark in sorted) {
            if (open != null && forgotten(open, mark.day)) {
                open.endUnknown = true
                open = null
            }
            when (mark.stage) {
                FloweringStage.Buds -> {
                    if (open != null && open.inFlower == null) {
                        // Buds again only confirms them
                        open.marks.add(mark)
                    } else {
                        open?.endUnknown = true
                        open = Builder(buds = mark.on).also { it.marks.add(mark) }
                        all.add(open)
                    }
                }
                FloweringStage.InFlower -> {
                    if (open == null) {
                        open = Builder(inFlower = mark.on)
                        all.add(open)
                    } else if (open.inFlower == null) {
                        open.inFlower = mark.on
                    }
                    open.marks.add(mark)
                }
                FloweringStage.Done -> {
                    val last = all.lastOrNull()?.done
                    if (open != null) {
                        open.done = mark.on
                        open.marks.add(mark)
                        open = null
                    } else if (last != null && last.start == mark.day) {
                        // The same done from two devices
                        all.last().marks.add(mark)
                    } else {
                        all.add(Builder(done = mark.on).also { it.marks.add(mark) })
                    }
                }
                null -> {}
            }
        }
        if (open != null && today != null && forgotten(open, today)) open.endUnknown = true
        return all.map { FloweringPeriod(it.buds, it.inFlower, it.done, it.endUnknown, it.marks) }
    }

    private fun forgotten(open: Builder, day: LocalDate) =
        open.marks.maxOf { it.day }.daysUntil(day) > FORGOTTEN_AFTER_DAYS
}

/**
 * Where a plant is in flower now. There is none unless its newest flowering is still open. One not confirmed for a
 * long time is [stale]: it gets no badge.
 */
class FloweringNow(val stage: FloweringStage, val stale: Boolean, val period: FloweringPeriod) {
    companion object {
        const val STALE_AFTER_DAYS = 120

        fun of(flowerings: List<FloweringPeriod>, today: LocalDate): FloweringNow? {
            val newest = flowerings.lastOrNull()?.takeIf { it.isOpen } ?: return null
            return FloweringNow(newest.currentStage, newest.lastMarked.daysUntil(today) > STALE_AFTER_DAYS, newest)
        }
    }
}
