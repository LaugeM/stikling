package app.stikling.promises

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
import app.stikling.core.edits.AskFirst
import app.stikling.core.model.PromiseOf
import app.stikling.core.promises.PromiseCard
import app.stikling.core.promises.PromiseCardDraft
import app.stikling.core.promises.PromiseCardRow
import app.stikling.core.promises.PromiseRefused
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.edits.FormQuestion
import app.stikling.reminders.reminderScope
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

/** What a write did, for the sheets that act on it once and clear it. */
internal enum class PromiseAction { Saved, HandedOver, Dropped, Deleted }

/** A write that was refused, with the reason the rules gave, for the text the card shows. */
internal data class PromiseProblem(val action: PromiseAction, val refused: PromiseRefused?)

/** What was read for the card, and which subject it is for. */
internal data class PromisesRead(val space: RecordSpace, val subjectId: String, val card: PromiseCard)

/**
 * Holds what one subject's promises card shows through a turn of the phone. The reading and writing
 * is in [PromisesSession]; this connects it to the screen. One write runs at a time, so a second tap
 * does nothing. A new revision of the collection reads the card again without clearing what is typed.
 */
internal class PromisesViewModel(application: Application) : AndroidViewModel(application) {
    private val app get() = getApplication<StiklingApplication>()

    var clock: Clock = Clock.System
    var openStore: suspend () -> RecordStore = { app.records.open() }
    val zone: TimeZone = TimeZone.currentSystemDefault()

    private var read by mutableStateOf<PromisesRead?>(null)
    var busy by mutableStateOf(false)
        private set
    var problem by mutableStateOf<PromiseProblem?>(null)
        private set

    /** What the open form asks before it can be saved. */
    val question = FormQuestion()

    /** The result of the last write, cleared by the card that acts on it. */
    var done by mutableStateOf<PromiseAction?>(null)
        private set

    /** Who the promise was to when a hand over saved it but not its subject. Stays until the next one or the page is left. */
    var partly by mutableStateOf<String?>(null)
        private set

    /** Set when the menu asks for the form, so the card opens it. Cleared by the card. */
    var formRequested by mutableStateOf(false)
        private set

    /** True when nothing could be read, so there is no card to open the form on. */
    var unread by mutableStateOf(false)
        private set

    /** The plant's menu asks for the form for a new promise. */
    fun requestForm() {
        formRequested = true
        // A read that failed earlier is tried again first
        if (unread) {
            unread = false
            again()
        }
    }

    /** The card has opened the form, so the request is cleared. */
    fun clearFormRequest() {
        formRequested = false
    }

    private var session: PromisesSession? = null
    private var owner: ActiveRecords? = null
    private var loading: Job? = null
    /** Goes up with each read, so one that ends after a newer one is thrown away. */
    private var generation = 0
    private var again: () -> Unit = {}

    /** What was last read from [space] for [subjectId], kept while a new read is under way. */
    fun data(space: RecordSpace, subjectId: String): PromiseCard? =
        read?.takeIf { it.space == space && it.subjectId == subjectId }?.card

    fun load(view: CollectionView, of: PromiseOf, subjectId: String, asksCount: Boolean, showWhenEmpty: Boolean) {
        // For a moment after a change of collection the two can differ
        val active = app.sync.state.value.active?.takeIf { it.space == view.space } ?: return
        again = { load(view, of, subjectId, asksCount, showWhenEmpty) }
        // An older read that ends late would put back what a newer one has replaced
        loading?.cancel()
        val gen = ++generation
        loading = viewModelScope.launch {
            try {
                if (owner != active) {
                    session = PromisesSession(
                        openStore(), active, clock, zone,
                        isCurrent = { app.sync.state.value.active == active },
                        saved = { app.sync.localWrite(active) },
                        // The server can be slow to answer. The sheet doesn't wait, and leaving the page doesn't end it.
                        later = { work -> reminderScope.launch(Dispatchers.Default) { work() } },
                        recheck = { app.sync.recheckSettings(active) },
                        skipped = { Log.w("Promises", "Promises on Today was not turned on: $it") },
                    )
                    owner = active
                }
                val session = checkNotNull(session)
                val card = withContext(Dispatchers.Default) { session.load(of, subjectId, asksCount, showWhenEmpty) }
                if (gen != generation) return@launch
                read = PromisesRead(view.space, subjectId, card)
                unread = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // What was read before stays, since the next revision reads the records again anyway
                log(error)
                if (gen == generation && data(view.space, subjectId) == null) unread = true
            }
        }
    }

    /** Saves a new promise or an edit of one. [card] and [row] are as the form was opened on them. */
    fun save(card: PromiseCard, draft: PromiseCardDraft, row: PromiseCardRow?, id: String? = null) {
        val answers = question.answers
        write(PromiseAction.Saved) { save(card, draft, row, id, answers) }
    }

    /** Hands a promise over. [card] and [row] are as the sheet was opened on them. */
    fun handOver(card: PromiseCard, row: PromiseCardRow, paid: Boolean): Unit =
        write(PromiseAction.HandedOver) {
            if (handOver(card, row, paid)) partly = row.promise.to.orEmpty()
        }

    /** Drops a promise. [card] and [row] are from the last read. */
    fun drop(card: PromiseCard, row: PromiseCardRow): Unit =
        write(PromiseAction.Dropped) { drop(card, row) }

    /** Deletes a promise. [card] and [row] are as the question was opened on them. */
    fun remove(card: PromiseCard, row: PromiseCardRow, confirmedId: String?): Unit =
        write(PromiseAction.Deleted) { remove(card, row, confirmedId) }

    /**
     * Runs one write and keeps its result as state. A second tap while one runs, or before the sheet
     * it came from has closed, does nothing.
     */
    private fun write(action: PromiseAction, work: suspend PromisesSession.() -> Unit) {
        val session = session ?: return
        if (busy || done != null) return
        busy = true
        problem = null
        if (action != PromiseAction.Saved) partly = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { session.work() }
                done = action
                again()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (ask: AskFirst) {
                question.ask(ask.question)
                again()
            } catch (error: Exception) {
                val refused = error as? PromiseRefused
                if (refused == null) log(error)
                problem = PromiseProblem(action, refused)
                if (refused != null) again()
            } finally {
                busy = false
            }
        }
    }

    /** The sheets have acted on [done], so it is cleared. */
    fun clearDone() {
        done = null
    }

    /** Forgets a write that was refused and what was asked, when a sheet is opened or closed. */
    fun clearProblem() {
        problem = null
        question.clear()
    }

    /** A refused drop and a partly saved hand over were said on the card, so they end with the visit to the page. */
    fun leftPage() {
        partly = null
        if (problem?.action == PromiseAction.Dropped) problem = null
    }

    // Only the type and where it was thrown: a message can quote a record.
    private fun log(error: Exception) {
        Log.e("Promises", "The promises failed: ${error.javaClass.name}\n${error.stackTrace.joinToString("\n")}")
    }

    companion object {
        /** Takes the app, since not every place a page is shown from hands one to a view model. */
        fun factory(app: Application) = viewModelFactory { initializer { PromisesViewModel(app) } }
    }
}
