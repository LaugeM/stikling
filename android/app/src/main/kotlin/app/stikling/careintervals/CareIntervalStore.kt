package app.stikling.careintervals

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.stikling.ActiveRecords
import app.stikling.core.care.CareIntervalData
import app.stikling.core.care.CareIntervalInput
import app.stikling.core.care.CareIntervalProblem
import app.stikling.core.care.CareIntervalReader
import app.stikling.core.care.CareIntervalWrites
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.edits.EditQuestion
import app.stikling.core.edits.EditsDontFit
import app.stikling.core.model.CareInterval
import app.stikling.core.model.CareScope
import app.stikling.core.model.RecordReader
import app.stikling.core.plantform.PlaceFormWrites
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.edits.FormQuestion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlin.time.Clock
import kotlin.uuid.Uuid

/** Goes before the name of a room or spot that is made when the form is saved, where the id of one that exists goes. */
internal const val NEW_PLACE = "new:"

/** How a save or a delete ended. */
internal sealed interface IntervalResult

internal sealed interface SaveIntervalResult : IntervalResult {
    data object Saved : SaveIntervalResult
    data object Busy : SaveIntervalResult
    data class Invalid(val problems: List<CareIntervalProblem>) : SaveIntervalResult
    data object Failed : SaveIntervalResult

    /** Nothing was saved. The interval was changed or deleted somewhere else, and the person has to choose first. */
    data class Asked(val question: EditQuestion) : SaveIntervalResult
}

internal sealed interface DeleteIntervalResult : IntervalResult {
    data object Deleted : DeleteIntervalResult
    data object Busy : DeleteIntervalResult
    data object Failed : DeleteIntervalResult
}

/** The interval a form was opened on, and the form as it was filled in from it. */
internal data class OpenedInterval(val record: RawRecord, val draft: CareIntervalDraft)

/** A write that has ended, for the form that asked for it. */
internal data class IntervalDone(val request: String, val result: IntervalResult)

/**
 * Runs one save or delete at a time. It outlives the screen being turned, so a write that was started is finished, its
 * answer reaches the form, and a second tap can't add the same interval twice.
 */
internal class CareIntervalWriter : ViewModel() {
    /** What the open form asks. */
    val question = FormQuestion()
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

    /** Saves the form. [opened] is what it was opened on, null for a new interval. */
    suspend fun save(
        opened: OpenedInterval?, draft: CareIntervalDraft, language: String, answers: EditAnswers = EditAnswers(),
    ): SaveIntervalResult {
        if (!writeLock.tryLock()) return SaveIntervalResult.Busy
        return try {
            withContext(Dispatchers.Default) {
                if (!active.canEdit || !isCurrent()) return@withContext SaveIntervalResult.Failed
                val store = openStore()
                store.withPullLock {
                    if (!active.canEdit || !isCurrent()) return@withPullLock SaveIntervalResult.Failed
                    applyWrites(store, saveWrites(store, opened, draft, language, answers))
                    SaveIntervalResult.Saved
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: AskFirst) {
            SaveIntervalResult.Asked(e.question)
        } catch (e: NotValid) {
            SaveIntervalResult.Invalid(e.problems)
        } catch (e: EditsDontFit) {
            SaveIntervalResult.Invalid(e.reasons.filterIsInstance<CareIntervalProblem>())
        } catch (e: Exception) {
            failed(e)
            SaveIntervalResult.Failed
        } finally {
            writeLock.unlock()
        }
    }

    private class NotValid(val problems: List<CareIntervalProblem>) : Exception()

    private suspend fun saveWrites(
        store: RecordStore, opened: OpenedInterval?, draft: CareIntervalDraft, language: String, answers: EditAnswers,
    ): List<RecordWrite> {
        val data = CareIntervalReader(store, active.space, zone).load(language)
        val ctx = WriteContext(active.space, clock.now(), zone, active.personId, newId)

        // Check what is typed first, so a form that can't be saved never creates a room or asks anything
        val hasRoomName = !draft.roomText.isNullOrBlank() && draft.roomText.split('/').any { it.trim().isNotEmpty() }
        val problems = CareIntervalWrites.validate(CareIntervalWrites.clean(draft.toInput(if (hasRoomName) NEW_PLACE else null)))
        if (problems.isNotEmpty()) throw NotValid(problems)

        fun read(record: RawRecord) = checkNotNull(RecordReader(zone).decode<CareInterval>(record.data)) { "The interval is deleted." }
        fun placeNow(id: String?) = id?.let { data.places.find(it)?.id ?: it }
        fun isGone(placeId: String?) = placeId != null && data.places.find(placeId) == null

        val base = opened?.let { EditBase.of(store.find(it.record.key), it.record, answers, ctx) }
        val openedPlace = opened?.let { placeNow(read(it.record).placeId) }
        // A room that was renamed since the form opened is still the same room
        val untouched = openedPlace != null && draft.roomText == opened?.draft?.roomText
        // One that was deleted since isn't made again just because the form still shows its name. That takes picking it again.
        val sameRoom = untouched && !(draft.roomPickedAgain && isGone(openedPlace))
        val place = if (draft.scope != CareScope.Room || sameRoom) null
            else PlaceFormWrites.placeId(draft.roomText, openedPlace, data.places, role, ctx)
        // A new room gets another id each time the form is saved, so until then it goes by its name
        val newPlace = place?.takeIf { it.writes.isNotEmpty() }?.let { NEW_PLACE + draft.roomText }
        val mine = CareIntervalWrites.clean(draft.toInput(newPlace ?: if (sameRoom) openedPlace else place?.id))

        val merged = if (opened == null || base == null) mine else {
            val before = CareIntervalWrites.clean(opened.draft.toInput(openedPlace))
            val row = read(base.row)
            val newer = CareIntervalWrites.clean(CareIntervalDraft.from(row, data.places).toInput(placeNow(row.placeId)))
            // Once the form has asked for another room than one that is gone, there is nothing left to choose there
            val asked = draft.roomPickedAgain && isGone(newer.placeId)
            CareIntervalWrites.merge(before, mine, if (asked) newer.covering(before) else newer, answers)
        }
        val usesNew = newPlace != null && merged.placeId == newPlace
        if (!usesNew && merged.scope == CareScope.Room && isGone(merged.placeId)) throw NotValid(listOf(CareIntervalProblem.PickRoom))
        val input = if (usesNew) merged.copy(placeId = place?.id) else merged
        val wrong = CareIntervalWrites.validate(CareIntervalWrites.clean(input))
        if (wrong.isNotEmpty()) throw NotValid(wrong)

        val writes = if (base == null) listOf(CareIntervalWrites.create(input, ctx, role, data.rawOwnKinds))
            else base.writes(listOf(CareIntervalWrites.edit(base.row, input, ctx, role, data.rawOwnKinds)), ctx)
        return if (usesNew) place?.writes.orEmpty() + writes else writes
    }

    /** Covers what [other] does. */
    private fun CareIntervalInput.covering(other: CareIntervalInput) = copy(
        scope = other.scope, onlySemiHydro = other.onlySemiHydro, placeId = other.placeId, tag = other.tag, plantIds = other.plantIds,
    )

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

    /** Saves all of [writes] or none, so a new room isn't left behind when the interval it is for can't be saved. */
    private suspend fun applyWrites(store: RecordStore, writes: List<RecordWrite>) {
        val changed = linkedMapOf<RecordKey, RawRecord>()
        for (write in writes) when (write) {
            is RecordWrite.New -> changed[write.record.key] = write.record
            is RecordWrite.Edit -> changed[write.key] = checkNotNull(changed[write.key] ?: store.find(write.key)).editToSave(write.edits)
        }
        if (changed.isEmpty()) return
        check(active.canEdit && isCurrent())
        store.saveLocal(changed.values.toList())
        saved()
    }
}
