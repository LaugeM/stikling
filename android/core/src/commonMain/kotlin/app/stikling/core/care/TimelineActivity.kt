package app.stikling.core.care

import app.stikling.core.model.TimelineEvent
import kotlin.time.Instant

/** Which history entries count as someone having looked at a plant or propagation, as the web's `TimelineActivity`. */
object TimelineActivity {
    /**
     * True for an entry on a plant or propagation that isn't deleted and is a creation, a note, photos, a propagation
     * taken, a look over, or measurements. Care logs count too, but they aren't history entries.
     */
    fun counts(entry: TimelineEntry) = !entry.isDeleted &&
        (entry.subjectType == SubjectType.Plant || entry.subjectType == SubjectType.Propagation) && when (entry.kind) {
        TimelineKind.Created, TimelineKind.Note, TimelineKind.Photo, TimelineKind.Propagated -> true
        TimelineKind.Change -> entry.event == TimelineEvent.LookedOver || entry.event == TimelineEvent.Measured
    }

    /** For each subject, the newest moment before [before] of an entry that counts. */
    fun lastBefore(entries: Iterable<TimelineEntry>, before: Instant): Map<String, Instant> {
        val last = mutableMapOf<String, Instant>()
        for (entry in entries) {
            if (!counts(entry) || entry.occurredAt >= before) continue
            val seen = last[entry.subjectId]
            if (seen == null || entry.occurredAt > seen) last[entry.subjectId] = entry.occurredAt
        }
        return last
    }
}
