package app.stikling.core.today

import app.stikling.core.model.*

/** A propagation at the stage where it can be handed over, with the promises still held back for someone from it. */
class RootedReservation(val propagation: Propagation, val promises: List<Promise>)

/** What is promised to someone, read out of the records. Nothing here changes a record. */
object PromiseRules {
    const val HEADING = "PromisesTodayHeading"

    /**
     * The promises of one plant, batch, seed lot or pollen: the open ones first, then the newest made first. A
     * promise with a kind this version doesn't know is left out.
     */
    fun forSubject(all: List<Promise>, of: PromiseOf, subjectId: String): List<Promise> =
        all.filter { !it.isDeleted && it.of == of && it.subjectId == subjectId }
            .sortedWith(compareByDescending<Promise> { it.isOpen }.thenByDescending { it.madeOn })

    /** Who the reserved promises of one thing are for, each name once however it was written, oldest promise first. */
    fun reservedNames(all: List<Promise>, of: PromiseOf, subjectId: String): List<String> {
        val names = all.filter { it.isReserved && it.of == of && it.subjectId == subjectId }
            .sortedBy { it.madeOn }
            .map { it.to?.let(DotNetText::trim) ?: "" }
            .filter { it.isNotEmpty() }
        // Distinct under CurrentCultureIgnoreCase. The English collator decides, as it does for genus names, but it
        // also joins a letter that stands for two, like the sharp s and "ss", which .NET keeps apart.
        return names.fold(mutableListOf<String>()) { kept, name ->
            if (kept.none { expansions(it) == expansions(name) && compareNames(it, name, false) == 0 }) kept.add(name)
            kept
        }
    }

    private fun expansions(text: String) = text.count { it in "\u00df\u1e9e\u00c6\u00e6\u0152\u0153\u0132\u0133" }

    /**
     * The batches that have rooted and still have something left, with the promises held back from them, by
     * name. This is what Today shows. The promises are only there when the line is on in the settings.
     */
    fun rootedReservations(data: TodayData, language: String = "en"): List<RootedReservation> {
        val reserved = data.promises.filter { it.isReserved && it.of == PromiseOf.Propagation }
        return data.propagations
            .filter { !it.isDeleted && it.isActive && it.stage == PropagationStage.Rooted && it.remainingCount > 0 }
            .sortedBy { it.sortName(language) }
            .map { RootedReservation(it, forSubject(reserved, PromiseOf.Propagation, it.id)) }
            .filter { it.promises.isNotEmpty() }
    }

    fun heading(language: String) = TodayStrings.format(language, HEADING)

    /** "Reserved for Anna, Ben, rooted, ready to hand over". */
    fun todayLine(item: RootedReservation, language: String) = TodayStrings.format(language, "PromisesTodayLine",
        reservedNames(item.promises, PromiseOf.Propagation, item.propagation.id).joinToString(", "))
}
