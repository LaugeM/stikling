package app.stikling.careintervals

import androidx.compose.runtime.Immutable
import app.stikling.ActiveRecords
import app.stikling.core.care.CareIntervalLogWrites
import app.stikling.core.care.CareLog
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.today.CareGroupUi
import app.stikling.today.CareItemUi
import app.stikling.today.SectionUi
import app.stikling.today.TodayUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.uuid.Uuid

internal enum class TodayCareError { LogFailed, UndoFailed }

/** One logged tap on a Today care group, kept in memory so Undo stays available on screen. */
@Immutable
internal data class DoneCareAction(
    val all: Boolean,
    val entryIds: List<String>,
    val items: List<CareItemUi>,
    val groupKey: String,
    val coming: Boolean,
    val groupSnapshot: CareGroupUi,
)

/** The tick or Undo that just went through, for a screen reader to hear and for focus to follow. */
@Immutable
internal data class CareMove(
    val id: String,
    val undone: Boolean,
    val action: DoneCareAction,
    /** Until the screen has moved focus, so it doesn't move it again when it is turned or opened again. */
    val focus: Boolean = true,
)

@Immutable
internal data class TodayCareState(
    val done: Map<Pair<String, String>, DoneCareAction> = emptyMap(),
    val busy: Boolean = false,
    val error: TodayCareError? = null,
    val move: CareMove? = null,
)

internal interface TodayCareActions {
    val canLog: Boolean
    val careState: TodayCareState
    fun logCare(group: CareGroupUi, items: List<CareItemUi>, all: Boolean)
    fun undoCare(action: DoneCareAction)
    fun careFocused(id: String) {}
}

/**
 * Pure session for logging and undoing care interval groups on Today.
 * Guards double taps, collection changes, roles and database errors.
 */
internal class TodayCareSession(
    private val openStore: suspend () -> RecordStore,
    private val clock: Clock = Clock.System,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
    private val newId: () -> String = { Uuid.random().toString() },
    private val failed: (Exception) -> Unit = {},
) {
    private val lock = Mutex()
    private var day: LocalDate? = null
    private var spaceId: String? = null
    private val doneByPair = linkedMapOf<Pair<String, String>, DoneCareAction>()
    private var busy = false
    private var error: TodayCareError? = null
    private var move: CareMove? = null

    /** The cards as they last stood, now and under Coming up, so a card done with stays in its place. */
    private val lastOrder = mutableMapOf<Boolean, List<String>>()

    private companion object {
        val AFTER_CARE = setOf("changeWater", "photoRound", "stocktake", "promises")
    }

    @Synchronized
    fun snapshot(): TodayCareState = TodayCareState(done = doneByPair.toMap(), busy = busy, error = error, move = move)

    @Synchronized
    fun focused(id: String) {
        if (move?.id == id) move = move?.copy(focus = false)
    }

    @Synchronized
    fun resetIfChanged(active: ActiveRecords, today: LocalDate) {
        if (spaceId != active.space.id || day != today) {
            doneByPair.clear()
            lastOrder.clear()
            error = null
            move = null
            spaceId = active.space.id
            day = today
        }
    }

    /**
     * Forgets the Done rows whose entries are gone, as after an Undo elsewhere. [live] gets the ids of
     * those entries and answers with the ones that are left. Only rows noted before it reads are looked
     * at, since a tick made while it reads isn't in what it returns.
     */
    suspend fun pruneDeleted(live: suspend (ids: Set<String>) -> Set<String>) {
        val known = noted()
        val ids = known.flatMapTo(mutableSetOf()) { it.entryIds }
        if (ids.isNotEmpty()) prune(known, live(ids))
    }

    @Synchronized
    private fun noted() = doneByPair.values.toSet()

    @Synchronized
    private fun prune(known: Set<DoneCareAction>, liveLogIds: Set<String>) {
        val stale = known.filter { action ->
            action.entryIds.isNotEmpty() && action.entryIds.none { it in liveLogIds }
        }.toSet()
        if (stale.isEmpty()) return
        doneByPair.entries.removeAll { it.value in stale }
    }

    /**
     * Merges in-session done items back into [ready] after a reload so done rows and collapsed
     * cards stay where they were with their Undo button, as on the web's Today page. Like the web,
     * it shows no care while away, on the day back or on an easy day.
     */
    @Synchronized
    fun mergeInto(ready: TodayUi.Ready, careHeading: String, comingHeading: String): TodayUi.Ready {
        if (ready.away != null || ready.back != null || ready.easyEnd != null) return ready
        val existing = ready.todo.firstOrNull { it.key == "care" }

        fun mergeGroups(current: List<CareGroupUi>, coming: Boolean): List<CareGroupUi> {
            val groups = current.associateByTo(linkedMapOf()) { it.key }
            val order = current.mapTo(mutableListOf()) { it.key }
            val before = lastOrder[coming].orEmpty()
            val done = doneByPair.entries.filter { it.value.coming == coming }.groupBy({ it.value.groupKey }, { it.toPair() })
            for ((key, entries) in done.entries.sortedBy { before.indexOf(it.key) }) {
                // The fullest copy of the card says what order its plants stood in
                val template = entries.map { it.second.groupSnapshot }.maxBy { it.items.size }
                val group = groups[key]
                val here = group?.items.orEmpty()
                val shown = here.mapTo(mutableSetOf()) { it.intervalId to it.plantId }
                val pairs = entries.mapTo(mutableSetOf()) { it.first }
                val gone = template.items.filter { (it.intervalId to it.plantId).let { pair -> pair in pairs && pair !in shown } }
                if (gone.isEmpty()) continue
                val places = template.items.withIndex().associate { (index, item) -> (item.intervalId to item.plantId) to index }
                val items = (here + gone).sortedBy { places[it.intervalId to it.plantId] ?: Int.MAX_VALUE }
                groups[key] = (group ?: template).copy(rows = items.map { it.row }, items = items)
                if (group == null) {
                    // Back after the card that stood above it
                    val above = before.take(before.indexOf(key).coerceAtLeast(0)).lastOrNull { it in order }
                    order.add(if (above == null) 0 else order.indexOf(above) + 1, key)
                }
            }
            lastOrder[coming] = order.toList()
            return order.mapNotNull(groups::get)
        }

        // An interval of a day or two is due again soon enough to be under Coming up right after
        // it is logged, where the Done row it already has would read as a second one
        val doneNow = doneByPair.filterValues { !it.coming }.keys
        val fresh = existing?.careComing.orEmpty().mapNotNull { group ->
            val items = group.items.filter { (it.intervalId to it.plantId) !in doneNow }
            if (items.isEmpty()) null else group.copy(rows = items.map { it.row }, items = items)
        }
        val now = mergeGroups(existing?.care.orEmpty(), coming = false)
        val coming = mergeGroups(fresh, coming = true)
        if (doneByPair.isEmpty()) return ready
        val section = (existing ?: SectionUi(key = "care", heading = careHeading)).copy(
            care = now,
            comingHeading = comingHeading.takeIf { coming.isNotEmpty() },
            careComing = coming,
        )
        if (existing != null) return ready.copy(todo = ready.todo.map { if (it.key == "care") section else it })
        // Where Today puts Care: after Water, and before the sections that follow it
        val water = ready.todo.indexOfFirst { it.key == "water" }
        val later = ready.todo.indexOfFirst { it.key in AFTER_CARE }
        val at = if (water >= 0) water + 1 else if (later >= 0) later else ready.todo.size
        return ready.copy(todo = ready.todo.toMutableList().apply { add(at, section) })
    }

    suspend fun log(
        active: ActiveRecords,
        group: CareGroupUi,
        items: List<CareItemUi>,
        all: Boolean,
        isCurrent: () -> Boolean,
        saved: () -> Unit,
        onState: (TodayCareState) -> Unit,
    ): Boolean {
        if (!lock.tryLock()) return false
        var wrote = false
        return try {
            val today = clock.now().toLocalDateTime(zone).date
            resetIfChanged(active, today)
            // A second tap can arrive before the card has turned to Done
            val due = notDone(items)
            if (due.isEmpty()) return false
            setBusy(true, clearError = true)
            onState(snapshot())
            withContext(Dispatchers.Default) {
                if (!active.canLog || !isCurrent()) {
                    setError(TodayCareError.LogFailed)
                    return@withContext false
                }
                val store = openStore()
                val role = active.role ?: CollectionRole.Editor
                val result = store.withPullLock {
                    if (!active.canLog || !isCurrent()) return@withPullLock null
                    val stored = loadSnapshot(store, active)
                    val ctx = WriteContext(active.space, clock.now(), zone, active.personId, newId)
                    val planned = CareIntervalLogWrites.log(
                        kind = group.kind,
                        ownKindId = group.ownKindId,
                        feedId = group.feedId,
                        plantIds = due.map { it.plantId },
                        stored = stored,
                        context = ctx,
                        role = role,
                    )
                    applyWrites(store, active, planned.writes, isCurrent) { wrote = true }
                    planned
                } ?: run {
                    setError(TodayCareError.LogFailed)
                    return@withContext false
                }
                recordDone(DoneCareAction(all, result.entryIds, due, group.key, group.coming, group))
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e)
            setError(TodayCareError.LogFailed)
            false
        } finally {
            setBusy(false, clearError = false)
            lock.unlock()
            onState(snapshot())
            // After the Done rows are noted, so the reload this starts keeps them
            if (wrote) saved()
        }
    }

    suspend fun undo(
        active: ActiveRecords,
        action: DoneCareAction,
        isCurrent: () -> Boolean,
        saved: () -> Unit,
        onState: (TodayCareState) -> Unit,
    ): Boolean {
        if (!lock.tryLock()) return false
        var wrote = false
        setBusy(true, clearError = true)
        onState(snapshot())
        return try {
            withContext(Dispatchers.Default) {
                if (!active.canLog || !isCurrent()) {
                    setError(TodayCareError.UndoFailed)
                    return@withContext false
                }
                val store = openStore()
                val role = active.role ?: CollectionRole.Editor
                val ok = store.withPullLock {
                    if (!active.canLog || !isCurrent()) return@withPullLock false
                    val ids = action.entryIds.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
                    val stored = if (ids.isEmpty()) emptyList() else store.findMany(active.space, RecordKinds.careLogs.name, ids)
                    val ctx = WriteContext(active.space, clock.now(), zone, active.personId, newId)
                    val writes = CareIntervalLogWrites.undo(action.entryIds, stored, ctx, role)
                    applyWrites(store, active, writes, isCurrent) { wrote = true }
                    true
                }
                if (!ok) {
                    setError(TodayCareError.UndoFailed)
                    return@withContext false
                }
                removeDone(action)
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e)
            setError(TodayCareError.UndoFailed)
            false
        } finally {
            setBusy(false, clearError = false)
            lock.unlock()
            onState(snapshot())
            if (wrote) saved()
        }
    }

    private suspend fun loadSnapshot(store: RecordStore, active: ActiveRecords) =
        listOf(
            RecordKinds.plants,
            RecordKinds.careLogs,
            RecordKinds.feeds,
            RecordKinds.products,
            RecordKinds.ownCareKinds,
        ).flatMap { kind -> store.list(active.space, kind.name) }

    private suspend fun applyWrites(
        store: RecordStore,
        active: ActiveRecords,
        writes: List<RecordWrite>,
        isCurrent: () -> Boolean,
        wrote: () -> Unit,
    ) {
        if (writes.isEmpty()) return
        val created = writes.filterIsInstance<RecordWrite.New>().map { it.record }
        check(active.canLog && isCurrent())
        if (created.isNotEmpty()) {
            store.saveLocal(created)
            wrote()
        }
        for (edit in writes.filterIsInstance<RecordWrite.Edit>()) {
            check(active.canLog && isCurrent())
            checkNotNull(store.edit(edit.key, edit.edits))
            wrote()
        }
    }

    @Synchronized
    private fun setBusy(value: Boolean, clearError: Boolean) {
        busy = value
        if (clearError) error = null
    }

    @Synchronized
    private fun setError(value: TodayCareError) {
        error = value
    }

    @Synchronized
    private fun notDone(items: List<CareItemUi>) = items.filter { (it.intervalId to it.plantId) !in doneByPair }

    @Synchronized
    private fun recordDone(action: DoneCareAction) {
        for (item in action.items) {
            doneByPair[item.intervalId to item.plantId] = action
        }
        move = CareMove(Uuid.random().toString(), undone = false, action)
    }

    @Synchronized
    private fun removeDone(action: DoneCareAction) {
        for (item in action.items) {
            val pair = item.intervalId to item.plantId
            if (doneByPair[pair] == action) doneByPair.remove(pair)
        }
        move = CareMove(Uuid.random().toString(), undone = true, action)
    }
}
