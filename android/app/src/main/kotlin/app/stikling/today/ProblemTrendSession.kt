package app.stikling.today

import app.stikling.ActiveRecords
import app.stikling.core.model.Problem
import app.stikling.core.model.ProblemUpdate
import app.stikling.core.model.RecordReader
import app.stikling.core.problems.ProblemReader
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.isDeleted
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.ProblemUpdateWrites
import app.stikling.core.today.UpdateForm
import app.stikling.core.today.UpdateTrend
import app.stikling.core.today.lookAgainDueOn
import app.stikling.problems.ProblemsSession
import kotlin.time.Clock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * Adds how a problem looks to its history, from the buttons on Today's Look again row. It uses the same write
 * as the problem's page, with the trend picked and the look again the problem already asked for, so the row
 * drops off until that day. Nothing else on the update is filled in, as on the web. It holds no Android and
 * no texts.
 */
internal class ProblemTrendSession(
    private val store: RecordStore,
    private val active: ActiveRecords,
    private val clock: Clock,
    private val zone: TimeZone,
    private val language: String,
    private val isCurrent: () -> Boolean,
    private val saved: () -> Unit,
) {
    /**
     * Saves [trend] on the problem [problemId] for today, which answers the look again [due] that the
     * person's row showed. False when the problem is no longer there, isn't open any more, or what is due
     * now is not [due], which is how a row answered a moment ago is refused when it is tapped again; then
     * nothing is written. Throws when the write is refused.
     */
    suspend fun rate(problemId: String, trend: UpdateTrend, due: LocalDate): Boolean {
        val row = store.find(RecordKey(active.space, RecordKinds.problems.name, problemId)) ?: return false
        val today = clock.now().toLocalDateTime(zone).date
        val book = ProblemReader(store, active.space, active.person, zone).load(today, language)
        val problem = book.problems.firstOrNull { it.id.equals(problemId, ignoreCase = true) } ?: return false
        if (!problem.isOpen) return false
        val gap = problem.lookAgainGap
        val form = UpdateForm(
            occurredOn = today, trend = trend.name, did = emptyList(), note = null,
            lookAgainOn = gap?.takeIf { it > 0 }?.let { ProblemUpdateWrites.lookAgainOn(today, it) },
        )
        // The check runs under the write's own lock, so nothing answers the same look again before the save
        val writes = ProblemsSession(store, active, clock, zone, language, isCurrent, saved)
            .addUpdate(row.json, form) { stillDue(problemId, due, today) }
        return writes.isNotEmpty()
    }

    /**
     * Whether the look again [due] is still the one due on [today], and the day is still [today], read as the
     * problem is stored now.
     */
    private suspend fun stillDue(problemId: String, due: LocalDate, today: LocalDate): Boolean {
        val reader = RecordReader(zone)
        val problem = store.find(RecordKey(active.space, RecordKinds.problems.name, problemId))
            ?.let { reader.decode<Problem>(it.data) }?.takeUnless { it.isDeleted } ?: return false
        if (problem.closedOn != null) return false
        if (clock.now().toLocalDateTime(zone).date != today) return false
        val updates = store.list(active.space, RecordKinds.problemUpdates.name)
            .filterNot { it.isDeleted() }.mapNotNull { reader.decode<ProblemUpdate>(it.data) }
            .filter { it.problemId.equals(problemId, ignoreCase = true) }
        return lookAgainDueOn(problem, updates, today) == due
    }
}
