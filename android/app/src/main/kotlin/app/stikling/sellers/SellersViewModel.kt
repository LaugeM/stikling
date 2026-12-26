package app.stikling.sellers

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
import app.stikling.core.edits.AskFirst
import app.stikling.core.sellers.SellerKind
import app.stikling.core.sellers.SellerPages
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.edits.FormQuestion
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

/** What a save, merge or delete did, for the screen that is shown to act on once and clear. */
internal enum class SellerAction { Saved, Merged, Deleted }

/** [targetId] is the seller to open, when that is another one: the one it was merged into, by the person or by another device. */
internal data class SellerDone(val sellerId: String, val action: SellerAction, val targetId: String? = null)

/** A change that was not saved. [sellerId] says which seller, and [action] which button was tapped. */
internal data class SellerProblem(
    val sellerId: String, val gone: Boolean, val action: SellerAction,
    /** The seller picked to merge into is gone. */
    val targetGone: Boolean = false,
)

/** What was read for the pages, and which seller the detail is for. */
internal data class SellersRead(val space: RecordSpace, val sellerId: String?, val pages: SellerPages)

/**
 * Holds what the sellers pages show through a turn of the phone. The reading and writing is in
 * [SellersSession]; this connects it to the screen. One save runs at a time, so a second tap does
 * nothing. A new revision of the collection reads again without clearing what is on the screen.
 */
internal class SellersViewModel(application: Application) : AndroidViewModel(application) {
    private val app get() = getApplication<StiklingApplication>()

    var clock: Clock = Clock.System
    var openStore: suspend () -> RecordStore = { app.records.open() }
    val zone: TimeZone = TimeZone.currentSystemDefault()

    private var read by mutableStateOf<SellersRead?>(null)
    var failed by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var problem by mutableStateOf<SellerProblem?>(null)
        private set

    /** The result of the last save, merge or delete, cleared by the form or screen that acts on it. */
    var done by mutableStateOf<SellerDone?>(null)
        private set

    /** What is asked before the edit form can be saved, and what was answered. */
    val question = FormQuestion()

    private var session: SellersSession? = null
    private var owner: ActiveRecords? = null
    private var loading: Job? = null
    /** Goes up with each read, so one that ends after a newer one is thrown away. */
    private var generation = 0
    /** The read that is on the screen. */
    private var shown = 0
    private var again: () -> Unit = {}

    /** What was last read from [space] for [sellerId], kept while a new read is under way. */
    fun data(space: RecordSpace, sellerId: String?): SellerPages? =
        read?.takeIf { it.space == space && it.sellerId == sellerId }?.pages

    fun load(view: CollectionView, language: String, sellerId: String?) {
        // For a moment after a change of collection the two can differ
        val active = app.sync.state.value.active?.takeIf { it.space == view.space } ?: return
        again = { load(view, language, sellerId) }
        // An older read that ends late would put back what a newer one has replaced
        loading?.cancel()
        val gen = ++generation
        loading = viewModelScope.launch {
            try {
                if (owner != active) {
                    session = SellersSession(
                        openStore(), active, clock, zone,
                        isCurrent = { app.sync.state.value.active == active },
                        saved = { app.sync.localWrite(active) },
                    )
                    owner = active
                }
                val session = checkNotNull(session)
                val pages = withContext(Dispatchers.Default) { session.load(language, sellerId) }
                if (gen != generation) return@launch
                read = SellersRead(view.space, sellerId, pages)
                shown = gen
                failed = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (gen != generation) return@launch
                log(error)
                // What was read before stays, since the next revision reads the records again anyway
                failed = data(view.space, sellerId) == null
            }
        }
    }

    /** Saves an edit. [opened] is the seller as the form started, so only what changed is written. */
    fun save(view: CollectionView, sellerId: String, name: String?, kind: SellerKind, notes: String?, opened: OpenedSeller) {
        val session = session ?: return
        if (busy) return
        busy = true
        problem = null
        done = null
        viewModelScope.launch {
            try {
                val answers = question.answers
                val savedTo = withContext(Dispatchers.Default) { session.save(sellerId, name, kind, notes, opened, answers) }
                question.clear()
                if (savedTo != sellerId) {
                    // The screen opens that one, which reads it
                    done = SellerDone(sellerId, SellerAction.Saved, savedTo)
                    return@launch
                }
                // Still busy until what is stored is on the screen, for the form to start again from
                if (!readAgain()) {
                    // What was read is from before the save, so the message for a failed reading takes its place
                    read = null
                    failed = true
                }
                done = SellerDone(sellerId, SellerAction.Saved)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (asked: AskFirst) {
                question.ask(asked.question)
            } catch (error: Exception) {
                val gone = error is SellerGoneException
                if (gone) again() else log(error)
                problem = SellerProblem(sellerId, gone, SellerAction.Saved)
            } finally {
                busy = false
            }
        }
    }

    /** Merges the seller into [target]. The target opens when it is done. */
    fun merge(view: CollectionView, sellerId: String, target: String) {
        val session = session ?: return
        if (busy) return
        busy = true
        problem = null
        done = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { session.merge(sellerId, target) }
                // The screen opens the target, which reads it
                done = SellerDone(sellerId, SellerAction.Merged, target)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val gone = error is SellerGoneException
                val targetGone = error is SellerTargetGoneException
                if (gone || targetGone) again() else log(error)
                problem = SellerProblem(sellerId, gone, SellerAction.Merged, targetGone)
            } finally {
                busy = false
            }
        }
    }

    /** Deletes the seller. The list opens when it is done. */
    fun remove(view: CollectionView, sellerId: String, confirmedId: String?) {
        val session = session ?: return
        if (busy) return
        busy = true
        problem = null
        done = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { session.remove(sellerId, confirmedId) }
                done = SellerDone(sellerId, SellerAction.Deleted)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val gone = error is SellerGoneException
                if (gone) again() else log(error)
                problem = SellerProblem(sellerId, gone, SellerAction.Deleted)
            } finally {
                busy = false
            }
        }
    }

    /** Reads again and waits for it. False when the reading failed. */
    private suspend fun readAgain(): Boolean {
        again()
        // A newer read can take over while this one is under way
        do {
            val job = loading
            job?.join()
        } while (job !== loading)
        return shown == generation
    }

    /** [done] has been acted on, so it is cleared. */
    fun clearDone() {
        done = null
    }

    /** Forgets a change that was not saved, when a page is opened. */
    fun clearProblem() {
        problem = null
    }

    // Only the type and where it was thrown: a message can quote a record.
    private fun log(error: Exception) {
        Log.e("Sellers", "The sellers failed: ${error.javaClass.name}\n${error.stackTrace.joinToString("\n")}")
    }

    companion object {
        val Factory = viewModelFactory {
            initializer { SellersViewModel(checkNotNull(this[APPLICATION_KEY])) }
        }
    }
}
