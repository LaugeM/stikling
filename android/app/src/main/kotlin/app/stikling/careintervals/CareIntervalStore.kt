package app.stikling.careintervals

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.stikling.ActiveRecords
import app.stikling.core.care.CareIntervalData
import app.stikling.core.care.CareIntervalProblem
import app.stikling.core.care.CareIntervalReader
import app.stikling.core.care.CareIntervalWrites
import app.stikling.core.model.CareScope
import app.stikling.core.plantform.PlaceFormWrites
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlin.time.Clock
import kotlin.uuid.Uuid

/** How a save or a delete ended. */
internal sealed interface IntervalResult

internal sealed interface SaveIntervalResult : IntervalResult {
    data object Saved : SaveIntervalResult
    data object Busy : SaveIntervalResult
    data class Invalid(val problems: List<CareIntervalProblem>) : SaveIntervalResult
    data object Failed : SaveIntervalResult
}

internal sealed interface DeleteIntervalResult : IntervalResult {
    data object Deleted : DeleteIntervalResult
    data object Busy : DeleteIntervalResult
    data object Failed : DeleteIntervalResult
}

/** A write that has ended, for the form that asked for it. */
internal data class IntervalDone(val request: String, val result: IntervalResult)

/**
 * Runs one save or delete at a time. It outlives the screen being turned, so a write that was started is finished, its
 * answer reaches the form, and a second tap can't add the same interval twice.
 */
internal class CareIntervalWriter : ViewModel() {
    var busy by mutableStateOf(false)
        private set
    var done by mutableStateOf<IntervalDone?>(null)
        private set

    fun run(request: String, write: suspend () -> IntervalResult) {
        if (busy) return
        busy = true
        done = null
        viewModelScope.launch {
            val result = write()
            busy = false
            done = IntervalDone(request, result)
        }
    }

    fun taken() {
        done = null
    }
}

/**
 * Coordinates reads and writes for the care intervals list and form against one open collection.
 * Guards against double taps, non-editor roles, unreadable records, and collection switches mid-write.
 */
internal class CareIntervalController(
    private val openStore: suspend () -> RecordStore,
    private val active: ActiveRecords,
    private val clock: Clock = Clock.System,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
    private val isCurrent: () -> Boolean = { true },
    private val saved: () -> Unit = {},
    private val newId: () -> String = { Uuid.random().toString() },
    private val failed: (Exception) -> Unit = {},
) {
    private val writeLock = Mutex()
    private val role: CollectionRole get() = active.role ?: CollectionRole.Editor

    suspend fun load(language: String): CareIntervalData = withContext(Dispatchers.Default) {
        val store = openStore()
        CareIntervalReader(store, active.space, zone).load(language)
    }

    suspend fun save(editingId: String?, draft: CareIntervalDraft, language: String): SaveIntervalResult {
        if (!writeLock.tryLock()) return SaveIntervalResult.Busy
        return try {
            withContext(Dispatchers.Default) {
                if (!active.canEdit || !isCurrent()) return@withContext SaveIntervalResult.Failed
                val store = openStore()
                store.withPullLock {
                    if (!active.canEdit || !isCurrent()) return@withPullLock SaveIntervalResult.Failed
                    val data = CareIntervalReader(store, active.space, zone).load(language)
                    val existing = editingId?.let { id ->
                        store.find(RecordKey(active.space, RecordKinds.careIntervals.name, id))
                            ?: return@withPullLock SaveIntervalResult.Failed
                    }
                    val existingPlaceId = editingId?.let { id ->
                        data.intervals.firstOrNull { it.id == id }?.placeId
                    }
                    val ctx = WriteContext(active.space, clock.now(), zone, active.personId, newId)

                    // Check non-place rules first so a failed validation never creates an orphan room.
                    val hasRoomName = draft.scope == CareScope.Room &&
                        !draft.roomText.isNullOrBlank() &&
                        draft.roomText.split('/').any { it.trim().isNotEmpty() }
                    val prePlaceId = if (hasRoomName) DUMMY_GUID else null
                    val preProblems = CareIntervalWrites.validate(CareIntervalWrites.clean(draft.toInput(prePlaceId)))
                    if (preProblems.isNotEmpty()) return@withPullLock SaveIntervalResult.Invalid(preProblems)

                    val placeResult = if (draft.scope == CareScope.Room) {
                        PlaceFormWrites.placeId(draft.roomText, existingPlaceId, data.places, role, ctx)
                    } else null

                    val input = draft.toInput(placeResult?.id)
                    val problems = CareIntervalWrites.validate(CareIntervalWrites.clean(input))
                    if (problems.isNotEmpty()) return@withPullLock SaveIntervalResult.Invalid(problems)

                    val intervalWrite: RecordWrite = if (existing == null) {
                        CareIntervalWrites.create(input, ctx, role, data.rawOwnKinds)
                    } else {
                        CareIntervalWrites.edit(existing, input, ctx, role, data.rawOwnKinds)
                    }

                    val allWrites = placeResult?.writes.orEmpty() + intervalWrite
                    applyWrites(store, allWrites)
                    SaveIntervalResult.Saved
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e)
            SaveIntervalResult.Failed
        } finally {
            writeLock.unlock()
        }
    }

    suspend fun delete(id: String): DeleteIntervalResult {
        if (!writeLock.tryLock()) return DeleteIntervalResult.Busy
        return try {
            withContext(Dispatchers.Default) {
                if (!active.canEdit || !isCurrent()) return@withContext DeleteIntervalResult.Failed
                val store = openStore()
                store.withPullLock {
                    if (!active.canEdit || !isCurrent()) return@withPullLock DeleteIntervalResult.Failed
                    val existing = store.find(RecordKey(active.space, RecordKinds.careIntervals.name, id))
                        ?: return@withPullLock DeleteIntervalResult.Failed
                    val ctx = WriteContext(active.space, clock.now(), zone, active.personId, newId)
                    val writes = CareIntervalWrites.delete(existing, ctx, role)
                    applyWrites(store, writes)
                    DeleteIntervalResult.Deleted
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e)
            DeleteIntervalResult.Failed
        } finally {
            writeLock.unlock()
        }
    }

    private suspend fun applyWrites(store: RecordStore, writes: List<RecordWrite>) {
        if (writes.isEmpty()) return
        val created = writes.filterIsInstance<RecordWrite.New>().map { it.record }
        check(active.canEdit && isCurrent())
        if (created.isNotEmpty()) {
            store.saveLocal(created)
            saved()
        }
        for (edit in writes.filterIsInstance<RecordWrite.Edit>()) {
            check(active.canEdit && isCurrent())
            checkNotNull(store.edit(edit.key, edit.edits))
            saved()
        }
    }

    private companion object {
        const val DUMMY_GUID = "00000000-0000-4000-8000-000000000001"
    }
}
