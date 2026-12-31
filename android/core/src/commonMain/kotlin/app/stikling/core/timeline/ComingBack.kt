package app.stikling.core.timeline

import app.stikling.core.care.SubjectType
import app.stikling.core.care.TimelineEntry
import app.stikling.core.care.TimelineKind
import app.stikling.core.model.RecordReader
import app.stikling.core.model.Subject
import app.stikling.core.storage.RawRecord
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.TodayData
import app.stikling.core.today.displayName
import app.stikling.core.today.sortName
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.serialization.Serializable

/** A note with a day to come back that isn't ticked off yet. */
val TimelineEntry.isWaiting: Boolean
    get() = !isDeleted && kind == TimelineKind.Note && comesBackOn != null && cameBackDoneOn == null

/** The next time [day] comes round after [today], counted a year at a time as the web does. */
fun nextYear(day: LocalDate, today: LocalDate): LocalDate {
    var next = day
    do {
        next = next.plus(1, DateTimeUnit.YEAR)
    } while (next <= today)
    return next
}

enum class BringBack { No, SameDayNextYear, OnADay }

/** What a note's sheet holds about bringing it back. [picked] is the day of "On a day". */
@Serializable
data class BringBackChoice(val mode: BringBack = BringBack.No, val picked: LocalDate? = null) {
    /** The day the note comes back, for a note from [noteDay]. */
    fun resolve(noteDay: LocalDate, today: LocalDate): LocalDate? = when (mode) {
        BringBack.No -> null
        BringBack.SameDayNextYear -> nextYear(noteDay, today)
        BringBack.OnADay -> picked
    }

    /** A new day lies after today. The day already [stored] stays, also when it has passed. */
    fun isValid(noteDay: LocalDate, today: LocalDate, stored: LocalDate? = null): Boolean =
        mode == BringBack.No || resolve(noteDay, today)?.let { it > today || it == stored } == true

    /** Another way is picked. "On a day" starts from the same day next year. */
    fun picking(other: BringBack, noteDay: LocalDate, today: LocalDate): BringBackChoice = BringBackChoice(
        other, picked ?: if (other == BringBack.OnADay) nextYear(noteDay, today) else null,
    )

    /** What was picked and not the day it gives, which is another after midnight. For the id of a note sent again. */
    val typed: String get() = "${mode.name}|$picked"

    companion object {
        /** The choice a note already stored opens with. */
        fun of(comesBackOn: LocalDate?): BringBackChoice =
            comesBackOn?.let { BringBackChoice(BringBack.OnADay, it) } ?: BringBackChoice()
    }
}

/** A note that is back on Today, and the plant or propagation it is about. */
data class ComingNote(val entry: TimelineEntry, val subject: Subject)

/** NotesComingBack.For: the notes whose day has come, about plants and propagations that are still here. */
fun TodayData.notesComingBack(today: LocalDate, language: String): List<ComingNote> {
    val named = activePlants.associate { (SubjectType.Plant to it.id) to (it as Subject to it.displayName(language)) } +
        activeCuttings.associate { (SubjectType.Propagation to it.id) to (it as Subject to it.displayName(language, list = true)) }
    return comingBack.asSequence()
        .filter { it.isWaiting && checkNotNull(it.comesBackOn) <= today }
        .mapNotNull { entry -> named[entry.subjectType to entry.subjectId]?.let { (subject, name) ->
            ComingNote(entry, subject) to name.sortName(language)
        } }
        .sortedWith(compareBy({ it.first.entry.comesBackOn }, { it.second }, { it.first.entry.occurredAt }, { it.first.entry.id }))
        .map { it.first }
        .toList()
}

/**
 * Done, or "Again next year" when [again], for the day Today showed. Nothing is written when the note no longer
 * waits for that day, as after a second tap or an answer on another device. The web doesn't check this, and can
 * tick off a day the person never saw.
 */
fun HistoryWrites.answerComingBack(row: RawRecord, zone: TimeZone, shown: LocalDate, again: Boolean): List<RecordWrite> {
    val entry = RecordReader(zone).decode<TimelineEntry>(row.data) ?: return emptyList()
    if (!entry.isWaiting || entry.comesBackOn != shown) return emptyList()
    return if (again) bringBackAgain(row) else markCameBackDone(row)
}
