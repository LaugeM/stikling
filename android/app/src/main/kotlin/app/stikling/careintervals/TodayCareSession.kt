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

@Immutable
internal data class TodayCareState(
    val done: Map<Pair<String, String>, DoneCareAction> = emptyMap(),
    val busy: Boolean = false,
    val error: TodayCareError? = null,
)

internal interface TodayCareActions {
    val canLog: Boolean
    val careState: TodayCareState
    fun logCare(group: CareGroupUi, items: List<CareItemUi>, all: Boolean)
    fun undoCare(action: DoneCareAction)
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

    @Synchronized
    fun snapshot(): TodayCareState = TodayCareState(done = doneByPair.toMap(), busy = busy, error = error)

    @Synchronized
    fun resetIfChanged(active: ActiveRecords, today: LocalDate) {
        if (spaceId != active.space.id || day != today) {
            doneByPair.clear()
            error = null
            spaceId = active.space.id
            day = today
        }
    }

    @Synchronized
    fun pruneDeleted(liveLogIds: Set<String>) {
        val stale = doneByPair.values.distinct().filter { action ->
            action.entryIds.isNotEmpty() && action.entryIds.none { it in liveLogIds }
        }.toSet()
        if (stale.isEmpty()) return
        doneByPair.entries.removeAll { it.value in stale }
    }

    /**
     * Merges in-session done items back into [ready] after a reload so done rows and collapsed
     * cards stay visible with their Undo button, as on the web's Today page.
     */
    @Synchronized
    fun mergeInto(ready: TodayUi.Ready, careHeading: String, comingHeading: String): TodayUi.Ready {
        if (doneByPair.isEmpty()) return ready
        val actions = doneByPair.values.distinct()
        val existingSection = ready.todo.firstOrNull { it.key == "care" }

        fun mergeGroups(current: List<CareGroupUi>, coming: Boolean): List<CareGroupUi> {
            val byKey = current.associateBy { it.key }.toMutableMap()
            val order = current.map { it.key }.toMutableList()
            for (action in actions.filter { it.coming == coming }) {
                val existing = byKey[action.groupKey]
                if (existing == null) {
                    byKey[action.groupKey] = action.groupSnapshot
                    order += action.groupKey
                } else {
                    val existingPairs = existing.items.mapTo(mutableSetOf()) { it.intervalId to it.plantId }
                    val missing = action.items.filter { (it.intervalId to it.plantId) !in existingPairs }
                    if (missing.isNotEmpty()) {
                        // Preserve original order from the snapshot where possible.
                        val combined = (existing.items + missing).distinctBy { it.intervalId to it.plantId }
                            .sortedBy { item ->
                                val idx = action.groupSnapshot.items.indexOfFirst {
                                    it.intervalId == item.intervalId && it.plantId == item.plantId
                                }
                                if (idx >= 0) idx else Int.MAX_VALUE
                            }
                        byKey[action.groupKey] = existing.copy(
                            rows = combined.map { it.row },
                            items = combined,
                        )
                    }
                }
            }
            return order.mapNotNull(byKey::get)
        }

        val mergedNow = mergeGroups(existingSection?.care.orEmpty(), coming = false)
        val mergedComing = mergeGroups(existingSection?.careComing.orEmpty(), coming = true)
        val updatedSection = (existingSection ?: SectionUi(key = "care", heading = careHeading)).copy(
            care = mergedNow,
            comingHeading = existingSection?.comingHeading ?: comingHeading.takeIf { mergedComing.isNotEmpty() },
            careComing = mergedComing,
        )
        val nextTodo = if (existingSection != null) {
            ready.todo.map { if (it.key == "care") updatedSection else it }
        } else {
            val waterIndex = ready.todo.indexOfFirst { it.key == "water" }
            if (waterIndex >= 0) {
                ready.todo.toMutableList().apply { add(waterIndex + 1, updatedSection) }
            } else {
                ready.todo + updatedSection
            }
        }
        return ready.copy(todo = nextTodo)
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
        val today = clock.now().toLocalDateTime(zone).date
        resetIfChanged(active, today)
        setBusy(true, clearError = true)
        onState(snapshot())
        return try {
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
                        plantIds = items.map { it.plantId },
                        stored = stored,
                        context = ctx,
                        role = role,
                    )
                    applyWrites(store, active, planned.writes, isCurrent, saved)
                    planned
                } ?: run {
                    setError(TodayCareError.LogFailed)
                    return@withContext false
                }
                val action = DoneCareAction(
                    all = all,
                    entryIds = result.entryIds,
                    items = items,
                    groupKey = group.key,
                    coming = group.coming,
                    groupSnapshot = group,
                )
                recordDone(action)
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
                    val stored = store.list(active.space, RecordKinds.careLogs.name)
                    val ctx = WriteContext(active.space, clock.now(), zone, active.personId, newId)
                    val writes = CareIntervalLogWrites.undo(action.entryIds, stored, ctx, role)
                    applyWrites(store, active, writes, isCurrent, saved)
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
        saved: () -> Unit,
    ) {
        if (writes.isEmpty()) return
        val created = writes.filterIsInstance<RecordWrite.New>().map { it.record }
        check(active.canLog && isCurrent())
        if (created.isNotEmpty()) {
            store.saveLocal(created)
            saved()
        }
        for (edit in writes.filterIsInstance<RecordWrite.Edit>()) {
            check(active.canLog && isCurrent())
            checkNotNull(store.edit(edit.key, edit.edits))
            saved()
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
    private fun recordDone(action: DoneCareAction) {
        for (item in action.items) {
            doneByPair[item.intervalId to item.plantId] = action
        }
    }

    @Synchronized
    private fun removeDone(action: DoneCareAction) {
        for (item in action.items) {
            val pair = item.intervalId to item.plantId
            if (doneByPair[pair] == action) doneByPair.remove(pair)
        }
    }
}
