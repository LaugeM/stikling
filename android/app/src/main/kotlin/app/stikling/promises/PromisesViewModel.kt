package app.stikling.promises

import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.StiklingApplication
import app.stikling.core.model.PromiseOf
import app.stikling.core.promises.PromiseCard
import app.stikling.core.promises.PromiseCardDraft
import app.stikling.core.promises.PromiseCardRow
import app.stikling.core.promises.PromiseRefused
import app.stikling.core.storage.RecordSpace
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

/** What a write did, for the card that acts on it once and clears it. */
internal enum class PromiseAction { Saved, HandedOver, Dropped, Deleted }

/** The result of the last write: which promise and which action. */
internal data class PromiseDone(val promiseId: String, val action: PromiseAction, val partlySaved: Boolean = false)

/** A write that was refused, with the reason the rules gave, for the text the card shows. */
internal data class PromiseProblem(val promiseId: String?, val action: PromiseAction, val refused: PromiseRefused?)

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
    val zone: TimeZone = TimeZone.currentSystemDefault()

    private var read by mutableStateOf<PromisesRead?>(null)
    var failed by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var problem by mutableStateOf<PromiseProblem?>(null)
        private set

    /** The result of the last write, cleared by the card that acts on it. */
    var done by mutableStateOf<PromiseDone?>(null)
        private set

    /** Set when the menu asks for the form, so the card opens it. Cleared by the card. */
    var formRequested by mutableStateOf(false)
        private set

    /** The plant's menu asks for the form for a new promise. */
    fun requestForm() {
        formRequested = true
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
                        app.records.open(), active, clock, zone,
                        isCurrent = { app.sync.state.value.active == active },
                        saved = { app.sync.localWrite(active) },
                    )
                    owner = active
                }
                val session = checkNotNull(session)
                val card = withContext(Dispatchers.Default) { session.load(of, subjectId, asksCount, showWhenEmpty) }
                if (gen != generation) return@launch
                read = PromisesRead(view.space, subjectId, card)
                failed = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (gen != generation) return@launch
                log(error)
                // What was read before stays, since the next revision reads the records again anyway
                failed = data(view.space, subjectId) == null
            }
        }
    }

    /** Saves a new promise or an edit of one. [card] and [row] are from the last read. */
    fun save(view: CollectionView, card: PromiseCard, draft: PromiseCardDraft, row: PromiseCardRow?) {
        val session = session ?: return
        if (busy) return
        busy = true
        problem = null
        done = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { session.save(card, draft, row) }
                done = PromiseDone(row?.promise?.id ?: "", PromiseAction.Saved)
                again()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val refused = error as? PromiseRefused
                if (refused == null) log(error)
                problem = PromiseProblem(row?.promise?.id, PromiseAction.Saved, refused)
                if (refused != null) again()
            } finally {
                busy = false
            }
        }
    }

    /** Hands a promise over. [card] and [row] are from the last read. */
    fun handOver(view: CollectionView, card: PromiseCard, row: PromiseCardRow, paid: Boolean) {
        val session = session ?: return
        if (busy) return
        busy = true
        problem = null
        done = null
        viewModelScope.launch {
            try {
                val partlySaved = withContext(Dispatchers.Default) { session.handOver(card, row, paid) }
                done = PromiseDone(row.promise.id, PromiseAction.HandedOver, partlySaved)
                again()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val refused = error as? PromiseRefused
                if (refused == null) log(error)
                problem = PromiseProblem(row.promise.id, PromiseAction.HandedOver, refused)
                if (refused != null) again()
            } finally {
                busy = false
            }
        }
    }

    /** Drops a promise. [card] and [row] are from the last read. */
    fun drop(view: CollectionView, card: PromiseCard, row: PromiseCardRow) {
        val session = session ?: return
        if (busy) return
        busy = true
        problem = null
        done = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { session.drop(card, row) }
                done = PromiseDone(row.promise.id, PromiseAction.Dropped)
                again()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val refused = error as? PromiseRefused
                if (refused == null) log(error)
                problem = PromiseProblem(row.promise.id, PromiseAction.Dropped, refused)
                if (refused != null) again()
            } finally {
                busy = false
            }
        }
    }

    /** Deletes a promise. [card] and [row] are from the last read. */
    fun remove(view: CollectionView, card: PromiseCard, row: PromiseCardRow, confirmedId: String?) {
        val session = session ?: return
        if (busy) return
        busy = true
        problem = null
        done = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { session.remove(card, row, confirmedId) }
                done = PromiseDone(row.promise.id, PromiseAction.Deleted)
                again()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val refused = error as? PromiseRefused
                if (refused == null) log(error)
                problem = PromiseProblem(row.promise.id, PromiseAction.Deleted, refused)
                if (refused != null) again()
            } finally {
                busy = false
            }
        }
    }

    /** The card has acted on [done], so it is cleared. */
    fun clearDone() {
        done = null
    }

    /** Forgets a write that was refused, when a sheet is opened or closed. */
    fun clearProblem() {
        problem = null
    }

    // Only the type and where it was thrown: a message can quote a record.
    private fun log(error: Exception) {
        Log.e("Promises", "The promises failed: ${error.javaClass.name}\n${error.stackTrace.joinToString("\n")}")
    }

    companion object {
        val Factory = viewModelFactory {
            initializer { PromisesViewModel(checkNotNull(this[APPLICATION_KEY])) }
        }
    }
}
