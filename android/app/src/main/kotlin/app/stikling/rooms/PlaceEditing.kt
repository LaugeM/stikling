package app.stikling.rooms

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.stikling.ActiveRecords
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditQuestion
import app.stikling.core.moving.MovingWrites
import app.stikling.core.rooms.PlaceRefused
import app.stikling.core.rooms.PlaceTwin
import app.stikling.core.rooms.PlaceWrites
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.edits.FormQuestion
import app.stikling.storage.saveWrites
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

/** Who the rooms are changed as: the collection that was open when the screen was, and whether it still is. */
internal class RoomsAccess(
    val active: ActiveRecords,
    val isCurrent: () -> Boolean,
    val saved: () -> Unit,
)

/** What a change led to. */
internal sealed interface PlaceOutcome {
    data object Saved : PlaceOutcome

    /** A room was added, so its page is opened. */
    data class Added(val id: String) : PlaceOutcome

    /** The name is in use. Nothing was written. */
    data class Existed(val name: String) : PlaceOutcome

    /** The name is another place's, so the two would become one. Nothing was written until that is answered. */
    data class Twin(val twin: PlaceTwin) : PlaceOutcome

    data class Refused(val why: PlaceRefused) : PlaceOutcome

    /** The place was changed or deleted somewhere else meanwhile. Nothing was written until that is answered. */
    data class Asks(val question: EditQuestion) : PlaceOutcome

    data object Failed : PlaceOutcome
}

/**
 * One change to the rooms of the open collection. It reads the stored records and saves what `PlaceWrites` makes of
 * them in one transaction, while no pulled record can come in between. Nothing is saved once another collection is
 * open or the sign-in has ended.
 */
internal class PlaceSession(
    private val store: RecordStore,
    private val access: RoomsAccess,
    private val clock: Clock = Clock.System,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
    private val newId: () -> String = { Uuid.random().toString() },
) {
    private val space = access.active.space

    suspend fun add(name: String, roomId: String?): PlaceOutcome {
        var outcome: PlaceOutcome = PlaceOutcome.Failed
        save {
            val added = it.add(name, roomId)
            outcome = when {
                added.existed -> PlaceOutcome.Existed(added.name)
                roomId == null -> PlaceOutcome.Added(added.id)
                else -> PlaceOutcome.Saved
            }
            added.writes
        }
        return outcome
    }

    /**
     * Renames the place the form read as [opened]. [mergeWith] is the place the person has agreed to put this one into. Any
     * other one is asked about first.
     */
    suspend fun rename(opened: RawRecord, name: String, mergeWith: String?, answers: EditAnswers): PlaceOutcome {
        var outcome: PlaceOutcome = PlaceOutcome.Saved
        save {
            val writes = it.onto(opened, answers)
            val id = opened.key.id
            val kept = writes.nameOver(opened, name, answers)
            if (writes === it && it.isNamed(id, kept)) return@save emptyList()
            val twin = writes.mergesWith(id, kept)
            if (twin != null && twin.id != mergeWith) {
                outcome = PlaceOutcome.Twin(twin)
                emptyList()
            } else {
                if (twin != null) outcome = PlaceOutcome.Added(twin.id)
                writes.rename(id, kept)
            }
        }
        return outcome
    }

    /** Saves the note of the place the form read as [opened]. */
    suspend fun setNotes(opened: RawRecord, text: String, answers: EditAnswers): PlaceOutcome =
        change { onto(opened, answers).setNotes(opened, text, answers) }

    suspend fun change(edit: PlaceWrites.() -> List<RawRecord>): PlaceOutcome {
        save { it.edit() }
        return PlaceOutcome.Saved
    }

    suspend fun remove(id: String): PlaceOutcome {
        // Read inside the same transaction as the places, so a plant pulled just now counts
        save {
            it.remove(id, store.list(space, RecordKinds.plants.name), store.list(space, RecordKinds.propagations.name))
        }
        return PlaceOutcome.Saved
    }

    suspend fun useAgain(id: String): PlaceOutcome {
        savePlaces { rows, context -> MovingWrites(context, CollectionRole.Editor).useAgain(rows, id) }
        return PlaceOutcome.Saved
    }

    private suspend fun save(block: suspend (PlaceWrites) -> List<RawRecord>) {
        savePlaces { rows, context ->
            block(PlaceWrites(rows, CollectionRole.Editor, context)).map { RecordWrite.New(it) }
        }
    }

    private suspend fun savePlaces(block: suspend (List<RawRecord>, WriteContext) -> List<RecordWrite>) {
        store.saveWrites({ access.active.canEdit && access.isCurrent() }, access.saved) {
            val context = WriteContext(space, clock.now(), zone, createdBy = access.active.personId, newId = newId)
            block(store.list(space, RecordKinds.places.name), context) to Unit
        }
    }
}

/** A change that has ended, for the screen that asked for it. */
internal data class PlaceDone(val request: String, val outcome: PlaceOutcome)

/**
 * Runs one change at a time. It outlives the screen being turned, so a change that was started is finished and its
 * answer reaches the screen. A tap while one runs does nothing.
 */
internal class PlaceWriter : ViewModel() {
    var busy by mutableStateOf(false)
        private set
    var done by mutableStateOf<PlaceDone?>(null)
        private set

    /** What is asked before a form on this place can save, and what was answered. */
    val orderQuestion = FormQuestion()
    val lightQuestion = FormQuestion()
    val noteQuestion = FormQuestion()
    val nameQuestion = FormQuestion()

    /** False when a change already runs, and this one was not started. */
    fun run(request: String, change: suspend () -> PlaceOutcome): Boolean {
        if (busy) return false
        busy = true
        done = null
        viewModelScope.launch {
            try {
                val outcome = try {
                    withContext(Dispatchers.Default) { change() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AskFirst) {
                    PlaceOutcome.Asks(e.question)
                } catch (e: PlaceRefused) {
                    PlaceOutcome.Refused(e)
                } catch (e: Exception) {
                    // Only the type: a message can quote a record
                    Log.e("PlaceWriter", "Changing a room failed: ${e.javaClass.name}")
                    PlaceOutcome.Failed
                }
                done = PlaceDone(request, outcome)
            } finally {
                busy = false
            }
        }
        return true
    }

    fun taken() {
        done = null
    }
}
