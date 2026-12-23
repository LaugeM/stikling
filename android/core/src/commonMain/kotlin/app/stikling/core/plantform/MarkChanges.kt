package app.stikling.core.plantform

import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The flag on a plant or a propagation as it is stored, and the day it was raised. */
internal class StoredFlag(data: JsonObject) {
    val flag: PlantFlag?
    val since: LocalDate?

    init {
        val stored = data["attention"] as? JsonObject
        val raised = (stored?.get("since") as? JsonPrimitive)?.contentOrNull
        val later = data["attentionLater"] as? JsonObject
        since = raised?.let(::looseStart)
        flag = stored?.let {
            // A later only counts for the flag it was set for
            val from = (later?.get("from") as? JsonPrimitive)?.contentOrNull.takeIf { (later?.get("flagSince") as? JsonPrimitive)?.contentOrNull == raised }
            PlantFlag((it["reason"] as? JsonPrimitive)?.contentOrNull.orEmpty(), from)
        }
    }

    /** The month or the day the flag waits for, or null when it counts already. */
    fun waitsFor(today: LocalDate): String? = flag?.from?.takeIf { stillAhead(it, today) }
}

/**
 * What to store when a flag or a verdict was changed on a sheet, and maybe on another device since the sheet opened. Null
 * when the other device's has to be shown before it is replaced. Plants and propagations both follow it.
 */
internal object MarkChanges {
    fun verdict(was: PlantVerdict, now: PlantVerdict, stored: PlantVerdict): PlantVerdict? {
        // What was typed belongs to the answer it was typed for
        val answers = listOf(was.verdict, now.verdict)
        // Taking the answer away takes its reason too, whatever that says
        val reworded = now.verdict != null && (bothChanged(formText(was.reason), formText(now.reason), formText(stored.reason)) ||
            bothChanged(was.rating, now.rating, stored.rating))
        if (stored.verdict !in answers || reworded) return null
        return PlantVerdict(pick(was.verdict, now.verdict, stored.verdict),
            pick(formText(was.reason), formText(now.reason), stored.reason), pick(was.rating, now.rating, stored.rating))
    }

    /** [since] is the day the flag that was changed had been raised. */
    fun flag(was: PlantFlag?, now: PlantFlag, since: LocalDate?, stored: StoredFlag, today: LocalDate): PlantFlag? {
        val flag = stored.flag
        // The flag that was changed is gone, or another device raised another one since
        val another = (was == null) != (flag == null) || was != null && stored.since != since
        // A day that has come counts as none on every side, as the sheet shows it
        fun waits(from: String?) = from?.takeIf { stillAhead(it, today) }
        val reworded = was != null && (bothChanged(formText(was.reason), formText(now.reason), formText(flag?.reason)) ||
            bothChanged(waits(was.from), waits(now.from), waits(flag?.from)))
        val reason = pick(was?.reason?.let(::formText), formText(now.reason), flag?.reason)
        if (reason == null || another || reworded) return null
        return PlantFlag(reason, if (waits(now.from) == waits(was?.from)) flag?.from else now.from)
    }

    /** Whether the day it went dormant can be written: it is as the sheet showed it, or already what was picked. */
    fun rests(was: LocalDate?, now: LocalDate, stored: LocalDate?) = stored == was || stored == now

    /** Whether the flag that is stored is the one that was marked done, with the same words. */
    fun isShown(since: LocalDate?, reason: String, stored: StoredFlag) = stored.since == since && formText(stored.flag?.reason) == formText(reason)

    /** What the person changed it to, or what is stored when they left it. */
    private fun <T> pick(was: T, now: T, stored: T) = if (now == was) stored else now

    /** Changed both here and on another device since it was opened, and not to the same. */
    private fun <T> bothChanged(was: T, now: T, stored: T) = now != was && stored != was && now != stored
}
