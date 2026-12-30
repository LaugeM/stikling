package app.stikling.growing

import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.edits.AskFirst
import app.stikling.core.flowering.FlowerStage
import app.stikling.core.storage.RecordSpace
import app.stikling.edits.FormQuestion
import app.stikling.plants.SaveProblem
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

/** What was tapped, for the sheets to act on once it is saved. */
internal sealed interface GrowingAction {
    data class Mark(val stage: FlowerStage) : GrowingAction
    data object Still : GrowingAction
    data object Past : GrowingAction
    data object RemoveMark : GrowingAction
    data object SaveLeaf : GrowingAction
    data object RemoveLeaf : GrowingAction
}

/**
 * Holds the flowerings and leaves of one plant or propagation through a turn of the phone. The reading and writing is in
 * [GrowingSession]. One write runs at a time, so a second tap does nothing.
 */
internal class GrowingViewModel(application: Application) : AndroidViewModel(application) {
    private val app get() = getApplication<StiklingApplication>()
    private val clock: Clock = Clock.System
    val zone: TimeZone = TimeZone.currentSystemDefault()

    private var read by mutableStateOf<Pair<RecordSpace, GrowingRead>?>(null)
    var busy by mutableStateOf(false)
        private set

    /** What didn't work, and why. */
    var problem by mutableStateOf<Pair<GrowingAction, SaveProblem>?>(null)
        private set

    /** What was saved last, until the sheets have acted on it. */
    var done by mutableStateOf<GrowingAction?>(null)
        private set

    /** The sheet a menu asks for. The page under the menu opens it. */
    var requested by mutableStateOf<String?>(null)

    /** What the form of a leaf asks before it can be saved. */
    val question = FormQuestion()

    private var session: GrowingSession? = null
    private var owner: ActiveRecords? = null
    private var loading: Job? = null
    private var again: () -> Unit = {}

    fun data(space: RecordSpace): GrowingRead? = read?.takeIf { it.first == space }?.second

    fun load(view: CollectionView, type: SubjectType, subjectId: String) {
        // For a moment after a change of collection the two can differ
        val active = app.sync.state.value.active?.takeIf { it.space == view.space } ?: return
        again = { load(view, type, subjectId) }
        // An older read that ends late would put back what a newer one has replaced
        loading?.cancel()
        loading = viewModelScope.launch {
            try {
                if (owner != active) {
                    session = GrowingSession(
                        app.records.open(), active, clock, zone,
                        isCurrent = { app.sync.state.value.active == active },
                        saved = { app.sync.localWrite(active) },
                        saveWithPhotos = { target, id, plan -> app.photos.saveWith(target, active, savedAs = id, plan = plan) },
                    )
                    owner = active
                }
                val session = checkNotNull(session)
                read = view.space to withContext(Dispatchers.Default) { session.read(type, subjectId) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // What was read before stays, since the next revision reads the records again anyway
                log(error)
            }
        }
    }

    /** Runs one write and keeps how it went. */
    fun write(action: GrowingAction, work: suspend GrowingSession.() -> Unit) {
        val session = session ?: return
        if (busy || done != null) return
        busy = true
        problem = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { session.work() }
                done = action
                again()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (ask: AskFirst) {
                question.ask(ask.question)
            } catch (_: GrowingGoneException) {
                problem = action to SaveProblem.Gone
                again()
            } catch (_: GrowingRefusedException) {
                problem = action to SaveProblem.Refused
            } catch (error: Exception) {
                log(error)
                problem = action to SaveProblem.Failed
            } finally {
                busy = false
            }
        }
    }

    fun clearDone() {
        done = null
    }

    /** For a sheet that opens or closes. */
    fun clearProblem() {
        problem = null
        question.clear()
    }

    // Only the type and where it was thrown: a message can quote a record
    private fun log(error: Exception) {
        Log.e("Growing", "The flowerings and leaves failed: ${error.javaClass.name}\n${error.stackTrace.joinToString("\n")}")
    }

    companion object {
        /** The page and the menus over it find the same one by its key. */
        fun key(type: SubjectType, subjectId: String, space: RecordSpace) = "growing|$type|$subjectId|${space.id}"

        fun factory(app: Application) = viewModelFactory { initializer { GrowingViewModel(app) } }
    }
}
