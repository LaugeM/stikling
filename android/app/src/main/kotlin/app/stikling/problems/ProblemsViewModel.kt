package app.stikling.problems

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.edits.AskFirst
import app.stikling.core.problems.ProblemBook
import app.stikling.edits.FormQuestion
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

/** Where the screen goes after a write was saved. */
internal sealed interface After {
    data class CaseNotice(val text: Int, val detail: String? = null, val leave: Boolean = false) : After
    data class KeptEnding(val result: ProblemsSession.KeptEnding) : After
    data class NeighbourNotice(val text: Int, val plant: String) : After
    /** Stays where it is. */
    data object Stay : After

    /** Leaves the form. */
    data object Back : After

    /** The form is replaced by the page of what was made. */
    data class Open(val page: String) : After

    /** Open the treatment log only if the refreshed case can still be treated. */
    data class TreatIfActive(val caseId: String) : After
}

internal data class ProblemsUi(
    /** Null until the records are read, and while they can't be. */
    val book: ProblemBook? = null,
    val loadFailed: Boolean = false,
    val canEdit: Boolean = false,
    val busy: Boolean = false,
    val saveFailed: Boolean = false,
    val placeGone: Boolean = false,
    /** Set when a write was saved, until the screen has acted on it: the page it came from, and what then. */
    val after: Pair<String, After>? = null,
)

/**
 * The pest and problem screens of one collection. A write runs here, so it finishes when the phone is turned, and a
 * second tap while it runs does nothing.
 */
internal class ProblemsViewModel(
    application: Application,
    private val open: suspend () -> ProblemsSession,
) : AndroidViewModel(application) {
    private val mutableState = MutableStateFlow(ProblemsUi())
    val state: StateFlow<ProblemsUi> = mutableState.asStateFlow()

    /** What the open form asks before it can be saved. */
    val question = FormQuestion()

    @Volatile
    private var session: ProblemsSession? = null
    private var reading = 0

    /** Reads the records again. An older read that finishes late is dropped. */
    fun load() {
        val turn = ++reading
        viewModelScope.launch {
            try {
                val current = session ?: open().also { session = it }
                val book = withContext(Dispatchers.Default) { current.load() }
                if (turn == reading) mutableState.update { it.copy(book = book, loadFailed = false, canEdit = current.canEdit) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(e)
                // Nothing is shown from half the records
                if (turn == reading) mutableState.update { it.copy(book = null, loadFailed = true) }
            }
        }
    }

    fun write(page: String, after: After, block: suspend ProblemsSession.() -> Any?) {
        val current = session ?: return
        if (mutableState.value.busy || mutableState.value.after?.first == page) return
        mutableState.update { it.copy(busy = true, saveFailed = false, placeGone = false, after = null) }
        val asker = question.form
        viewModelScope.launch {
            var next: Pair<String, After>? = null
            var failed = false
            var placeGone = false
            try {
                val made = withContext(Dispatchers.Default) { current.block() }
                next = page to when {
                    made is ProblemsSession.KeptEnding -> After.KeptEnding(made)
                    after is After.CaseNotice && made is List<*> && made.isEmpty() -> if (after.leave) After.Back else After.Stay
                    after is After.Open && made is String -> After.Open(after.page + made)
                    else -> after
                }
                if (question.form == asker) question.clear()
            } catch (e: CancellationException) {
                throw e
            } catch (_: CasePlaceGone) {
                placeGone = true
            } catch (e: AskFirst) {
                if (question.form == asker) question.ask(e.question)
            } catch (e: Exception) {
                log(e)
                failed = true
            }
            // The records are read again before the screen moves on or takes another tap, also after a save that
            // stopped partway
            var book: ProblemBook? = null
            try {
                book = withContext(Dispatchers.Default) { current.load() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(e)
            }
            reading++
            mutableState.update {
                it.copy(book = book, loadFailed = book == null, busy = false, saveFailed = failed, placeGone = placeGone, after = next)
            }
        }
    }

    fun done() = mutableState.update { it.copy(after = null) }

    fun clearFailure() = mutableState.update { it.copy(saveFailed = false, placeGone = false) }

    private fun log(e: Exception) {
        // Only the type and where it was thrown: a message can quote a record.
        Log.e(TAG, "Pests and problems failed: ${e.javaClass.name}\n${e.stackTrace.joinToString("\n")}")
    }

    companion object {
        private const val TAG = "ProblemsViewModel"

        fun factory(active: ActiveRecords): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) as StiklingApplication
                ProblemsViewModel(app) {
                    ProblemsSession(
                        app.records.open(), active, Clock.System, TimeZone.currentSystemDefault(),
                        app.resources.getString(R.string.today_language),
                        isCurrent = { app.sync.state.value.active == active },
                        saved = { app.sync.localWrite(active) },
                        saveWithPhotos = { target, plantId, plan -> app.photos.saveWith(target, active, savedAs = plantId, plan = plan) },
                    )
                }
            }
        }
    }
}
