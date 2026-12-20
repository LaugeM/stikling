package app.stikling.core.today

import app.stikling.core.care.AwayStretch
import app.stikling.core.care.AwayTime
import app.stikling.core.model.Plant
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * Just one plant: the one plant to look at on a day with little energy, as the web's `OnePlant`. A plant flagged
 * Needs attention comes first, the one flagged longest ago before the rest, and then the plant that has gone longest
 * since it was looked over. Nothing about it is stored.
 */
object OnePlant {
    /**
     * The plant to look at, or null when there is none to pick: during away or quiet time, when nothing is left, or
     * when every plant has been seen already. Dormant plants and plants that have left are left out.
     *
     * [lastLooked] is the newest moment per plant of a note, photos or a look over, up to the end of today (see
     * `TimelineActivity.lastBefore`). A plant with none counts as the longest ago, and the name decides between two
     * equals. A plant looked at today is left out. [seen] holds the plants already shown in this visit, so One more
     * never gives the same one twice.
     */
    fun pick(
        plants: List<Plant>,
        lastLooked: Map<String, Instant>,
        stretches: List<AwayStretch>,
        today: LocalDate,
        zone: TimeZone,
        language: String,
        seen: Set<String> = emptySet(),
    ): Plant? {
        if (AwayTime.current(stretches, today) != null) return null
        val candidates = plants.filter { plant ->
            !plant.isDeleted && plant.inCollection && !plant.isDormant && plant.id !in seen &&
                lastLooked[plant.id]?.toLocalDateTime(zone)?.date != today
        }
        val flagged = candidates.filter { plant ->
            val flag = plant.attention ?: return@filter false
            val from = plant.attentionLater?.takeIf { it.flagSince == flag.since }?.from
            from == null || from.start <= today
        }.sortedWith(compareBy({ it.attention!!.since }, { it.sortName(language) })).firstOrNull()
        if (flagged != null) return flagged
        return candidates.sortedWith(compareBy({ lastLooked[it.id] ?: Instant.DISTANT_PAST }, { it.sortName(language) }))
            .firstOrNull()
    }
}
