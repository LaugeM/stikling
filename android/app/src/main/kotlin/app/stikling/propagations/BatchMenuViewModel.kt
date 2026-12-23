package app.stikling.propagations

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.propagations.BatchAction
import app.stikling.core.propagations.BatchStanding
import app.stikling.core.storage.RecordStore
import app.stikling.plants.SaveProblem
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** [Unreadable] is one that a newer version of the app wrote so that this one can't change it. */
internal enum class BatchReading { Loading, Ready, Unreadable, Failed, Gone }

internal data class BatchMenuState(
    val today: LocalDate,
    val reading: BatchReading = BatchReading.Loading,
    val standing: BatchStanding? = null,
    val busy: Boolean = false,
    /** What went through last, until it has been said. */
    val saved: BatchAction? = null,
    val problem: SaveProblem? = null,
    /** Another one for each save that was refused because the propagation was changed, and null when that isn't the [problem]. */
    val refusal: String? = null,
    /** How many saves went through, so a screen that comes back knows about one it missed. */
    val writes: Int = 0,
)

/** Keeps how one propagation stands, and what is being done with it, while the phone is turned. One save runs at a time. */
internal class BatchMenuViewModel(
    private val app: StiklingApplication, private val batchId: String, private val active: ActiveRecords, private val clock: Clock = Clock.System,
    private val open: suspend () -> RecordStore = { app.records.open() },
) : ViewModel() {
    private val zone = TimeZone.currentSystemDefault()
    private val mutableState = MutableStateFlow(BatchMenuState(today()))
    val state: StateFlow<BatchMenuState> = mutableState.asStateFlow()

    private var session: PropagationSession? = null
    private var loading: Job? = null
    private var isStale = false

    private fun today() = clock.now().toLocalDateTime(zone).date

    /** Reads it again, for a new revision of the collection or after an error. */
    fun refresh() {
        // Read after the save that is under way, so what it found is shown together with how it went
        isStale = state.value.busy
        if (isStale) return
        loading?.cancel()
        loading = viewModelScope.launch {
            val found = read()
            mutableState.update { it.with(found) }
        }
    }

    fun act(action: BatchAction) {
        // After it was deleted the page is only waiting to be left
        if (state.value.busy || state.value.saved == BatchAction.Delete) return
        loading?.cancel()
        mutableState.update { it.copy(busy = true, saved = null, problem = null, refusal = null) }
        viewModelScope.launch {
            var problem: SaveProblem? = null
            try {
                withContext(Dispatchers.Default) { session().act(batchId, action) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(e)
                problem = when (e) {
                    is BatchChangedException -> SaveProblem.BatchChanged
                    is BatchGoneException -> SaveProblem.BatchGone
                    is IllegalArgumentException -> SaveProblem.Refused
                    else -> SaveProblem.Failed
                }
            }
            // The sheet goes on from what is stored now, so that is known before it hears that something changed
            val found = if (problem == null && action == BatchAction.Delete) null else read()
            val refusal = if (problem == SaveProblem.BatchChanged) Uuid.random().toString() else null
            mutableState.update {
                if (problem != null) it.with(found).copy(busy = false, problem = problem, refusal = refusal)
                else it.with(found).copy(busy = false, saved = action, writes = it.writes + 1)
            }
            if (isStale && state.value.saved != BatchAction.Delete) refresh()
        }
    }

    /** That it was deleted is not forgotten, since the page is left because of it. */
    fun messageSeen() = mutableState.update { it.copy(saved = it.saved.takeIf { saved -> saved == BatchAction.Delete }, problem = null, refusal = null) }

    /** The page was left. When it was deleted here, that is forgotten, or the page would close again if it came back. */
    fun left() {
        if (state.value.saved == BatchAction.Delete) mutableState.value = BatchMenuState(today())
    }

    private class Found(val reading: BatchReading, val standing: BatchStanding? = null)

    private fun BatchMenuState.with(found: Found?) = when {
        found == null -> this
        // What was read before stays, since a save reads the record again anyway
        found.reading == BatchReading.Failed && standing != null -> this
        else -> copy(today = today(), reading = found.reading, standing = found.standing)
    }

    private suspend fun read(): Found = try {
        Found(BatchReading.Ready, withContext(Dispatchers.Default) { session().standing(batchId) })
    } catch (e: CancellationException) {
        throw e
    } catch (_: BatchGoneException) {
        Found(BatchReading.Gone)
    } catch (e: IllegalArgumentException) {
        log(e)
        Found(BatchReading.Unreadable)
    } catch (e: Exception) {
        log(e)
        Found(BatchReading.Failed)
    }

    private suspend fun session() = session ?: PropagationSession(
        open(), active, clock, zone, app.getString(R.string.today_language),
        isCurrent = { app.sync.state.value.active == active },
        saved = { app.sync.localWrite(active) },
    ).also { session = it }

    // Only the type and where it was thrown: a message can quote a record.
    private fun log(error: Exception) {
        Log.e("BatchMenu", "The menu failed: ${error.javaClass.name}\n${error.stackTrace.joinToString("\n")}")
    }
}
