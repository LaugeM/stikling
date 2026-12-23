package app.stikling.promises

import app.stikling.ActiveRecords
import app.stikling.core.model.PromiseOf
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.promises.PromiseCard
import app.stikling.core.promises.PromiseCardDraft
import app.stikling.core.promises.PromiseCardLoader
import app.stikling.core.promises.PromiseCardRow
import app.stikling.core.promises.PromiseRecords
import app.stikling.core.promises.PromiseWrites
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.storage.saveWrites
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** A record a write was going to change is not stored any more. */
internal class PromiseGoneException : Exception()

/**
 * The reads and writes of the promises card for one collection. Every write reads the promises, the
 * subjects and the settings again under the pull lock, makes a fresh writer from them and saves what
 * the card returns in one transaction, only while the same sign-in and collection are still open.
 * It holds no Android and no texts, so it is tested with the in-memory store.
 */
internal class PromisesSession(
    private val store: RecordStore,
    private val active: ActiveRecords,
    private val clock: Clock,
    private val zone: TimeZone,
    private val isCurrent: () -> Boolean,
    private val saved: () -> Unit,
    private val newId: () -> String = { Uuid.random().toString() },
) {
    private val space = active.space
    private val role = if (active.canEdit) CollectionRole.Editor else active.role ?: CollectionRole.Viewer

    private fun context() = WriteContext(space, clock.now(), zone, createdBy = active.personId, newId = newId)
    private fun today() = clock.now().toLocalDateTime(zone).date

    /** The card for one plant, propagation, seed lot or pollen. */
    suspend fun load(of: PromiseOf, subjectId: String, asksCount: Boolean, showWhenEmpty: Boolean): PromiseCard =
        PromiseCardLoader.load(store, space, zone, role, of, subjectId, asksCount, showWhenEmpty)

    /** Saves a new promise or an edit of one. [card] is the card the row came from. */
    suspend fun save(card: PromiseCard, draft: PromiseCardDraft, row: PromiseCardRow?) {
        write { writes -> card.save(writes, draft, today(), row) to Unit }
    }

    /** Hands a promise over. Returns true when the subject could not be changed and the card must say so. */
    suspend fun handOver(card: PromiseCard, row: PromiseCardRow, paid: Boolean): Boolean =
        write { writes ->
            val result = card.handOver(writes, row, paid)
            result.writes to result.subjectFailed
        }.second

    /** Drops a promise, so it no longer holds anything back. */
    suspend fun drop(card: PromiseCard, row: PromiseCardRow) {
        write { writes -> card.drop(writes, row) to Unit }
    }

    /** Deletes a promise, when [confirmedId] is the id of the row. */
    suspend fun remove(card: PromiseCard, row: PromiseCardRow, confirmedId: String?) {
        write { writes -> card.remove(writes, row, confirmedId) to Unit }
    }

    /**
     * Reads the promises, the subjects and the settings again under the pull lock, makes a fresh
     * writer from them, and saves what [build] returns in one transaction.
     */
    private suspend fun <T> write(build: (PromiseWrites) -> Pair<List<RecordWrite>, T>): Pair<List<RecordWrite>, T> =
        store.saveWrites(isCurrent, saved, ::PromiseGoneException) {
            val promises = store.list(space, RecordKinds.promises.name)
            val subjects = listOf(
                RecordKinds.plants, RecordKinds.propagations, RecordKinds.seedLots, RecordKinds.pollen,
            ).flatMap { store.list(space, it.name) }
            val settings = store.find(RecordKey(active.person, RecordKinds.settings.name, SETTINGS_ID))
            val writes = PromiseWrites(context(), role, PromiseRecords(promises, subjects, settings))
            build(writes)
        }
}
