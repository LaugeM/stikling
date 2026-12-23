package app.stikling.promises

import app.stikling.ActiveRecords
import app.stikling.core.model.PromiseOf
import app.stikling.core.promises.PromiseCard
import app.stikling.core.promises.PromiseCardDraft
import app.stikling.core.promises.PromiseCardLoader
import app.stikling.core.promises.PromiseCardRow
import app.stikling.core.promises.PromiseRecords
import app.stikling.core.promises.PromiseWrites
import app.stikling.core.settings.saveSettingUnlessChosen
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.settingsReady
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.storage.saveWrites
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonNull

/** A record a write was going to change is not stored any more. */
internal class PromiseGoneException : Exception()

/**
 * The reads and writes of the promises card for one collection. Every write reads the promises and the
 * subjects again under the pull lock, makes a fresh writer from them and saves what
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
    /** Runs what follows a saved promise, without the save or the next write waiting for it. */
    private val later: (suspend () -> Unit) -> Unit,
    private val newId: () -> String = { Uuid.random().toString() },
    private val recheck: (suspend () -> Unit)? = null,
    /** Says why "promises on Today" was not turned on, with nothing from a record in it. */
    private val skipped: (String) -> Unit = {},
) {
    private val space = active.space
    private val role = if (active.canEdit) CollectionRole.Editor else active.role ?: CollectionRole.Viewer

    private fun context(id: String? = null) =
        WriteContext(space, clock.now(), zone, createdBy = active.personId, newId = if (id == null) newId else ({ id }))
    private fun today() = clock.now().toLocalDateTime(zone).date

    /** The card for one plant, propagation, seed lot or pollen. */
    suspend fun load(of: PromiseOf, subjectId: String, asksCount: Boolean, showWhenEmpty: Boolean): PromiseCard =
        PromiseCardLoader.load(store, space, zone, role, of, subjectId, asksCount, showWhenEmpty)

    /**
     * Saves a new promise or an edit of one. [card] is the card the row came from. A new promise gets [id], so
     * a second save of the same form, after Android stopped the app during the first, makes no other one. What
     * was changed in between is saved as an edit of it.
     */
    suspend fun save(card: PromiseCard, draft: PromiseCardDraft, row: PromiseCardRow?, id: String? = null) {
        val made = write(id) { writes, promises ->
            val again = id?.takeIf { row == null && promises.any { promise -> promise.key.id == id } }
            // Saving a form whose promise was deleted in the meantime brings it back, which counts as new
            val restores = row != null && promises.any {
                it.key.id == row.promise.id && (it.data.entries.lastOrNull { field -> field.key.equals("deletedAt", ignoreCase = true) }?.value ?: JsonNull) != JsonNull
            }
            card.save(writes, draft, today(), row, again) to (row == null || restores)
        }.second
        if (made) later { showOnToday() }
    }

    /**
     * A new promise turns promises on for Today, unless that has been chosen. It is the person's own setting, so
     * it is saved the way the settings page saves a choice: not until the settings have been read from the
     * server, so a new record never replaces them at the next sync. The promise is saved whatever happens here,
     * and the next new one tries again.
     */
    private suspend fun showOnToday() {
        try {
            check(isCurrent()) { "The collection was closed." }
            val person = active.person
            if (!store.settingsReady(person)) return skipped("The settings are not read yet.")
            val context = WriteContext(person, clock.now(), zone, createdBy = active.personId, newId = newId)
            val changed = store.saveSettingUnlessChosen(context, recheck, "promisesOnToday") { setPromisesOnToday(true) }
            if (changed) saved()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            skipped(error.javaClass.name)
        }
    }

    /** Hands a promise over. Returns true when the subject could not be changed and the card must say so. */
    suspend fun handOver(card: PromiseCard, row: PromiseCardRow, paid: Boolean): Boolean =
        write { writes, _ ->
            val result = card.handOver(writes, row, paid)
            result.writes to result.subjectFailed
        }.second

    /** Drops a promise, so it no longer holds anything back. */
    suspend fun drop(card: PromiseCard, row: PromiseCardRow) {
        write { writes, _ -> card.drop(writes, row) to Unit }
    }

    /** Deletes a promise, when [confirmedId] is the id of the row. */
    suspend fun remove(card: PromiseCard, row: PromiseCardRow, confirmedId: String?) {
        write { writes, _ -> card.remove(writes, row, confirmedId) to Unit }
    }

    /**
     * Reads the promises and the subjects again under the pull lock, makes a fresh writer from them, and saves
     * what [build] returns in one transaction.
     */
    private suspend fun <T> write(
        id: String? = null, build: (PromiseWrites, List<RawRecord>) -> Pair<List<RecordWrite>, T>,
    ): Pair<List<RecordWrite>, T> =
        store.saveWrites(isCurrent, saved, ::PromiseGoneException) {
            val promises = store.list(space, RecordKinds.promises.name)
            val subjects = listOf(
                RecordKinds.plants, RecordKinds.propagations, RecordKinds.seedLots, RecordKinds.pollen,
            ).flatMap { store.list(space, it.name) }
            build(PromiseWrites(context(id), role, PromiseRecords(promises, subjects)), promises)
        }
}
