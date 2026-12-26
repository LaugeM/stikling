package app.stikling.supplies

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
import app.stikling.core.stock.ShoppingPageData
import app.stikling.core.stock.StockPageData
import app.stikling.core.stock.StockWords
import app.stikling.core.stock.SuppliesPageData
import app.stikling.core.storage.RecordSpace
import app.stikling.core.propagations.potChoice
import app.stikling.edits.FormQuestion
import app.stikling.propagations.potName
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

internal enum class SuppliesPage { Overview, Stock, Shopping }

/** What was read for the pages. A page that hasn't been open yet is null. */
internal data class SuppliesRead(
    val space: RecordSpace, val overview: SuppliesPageData? = null, val stock: StockPageData? = null, val shopping: ShoppingPageData? = null,
) {
    fun has(page: SuppliesPage) = when (page) {
        SuppliesPage.Overview -> overview
        SuppliesPage.Stock -> stock
        SuppliesPage.Shopping -> shopping
    } != null
}

/** A change that was not saved. [key] says which one, so it is told where it was asked for. */
internal data class StockProblem(val key: String, val gone: Boolean)

/**
 * Holds what the supply pages show through a turn of the phone. The reading and writing is in [StockSession]; this
 * connects it to the screen. One save runs at a time, so a second tap does nothing. A new revision of the collection
 * reads again without clearing what is on the screen.
 */
internal class SuppliesViewModel(application: Application) : AndroidViewModel(application) {
    private val app get() = getApplication<StiklingApplication>()

    var clock: Clock = Clock.System
    val zone: TimeZone = TimeZone.currentSystemDefault()

    private var read by mutableStateOf<SuppliesRead?>(null)
    var failed by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var problem by mutableStateOf<StockProblem?>(null)
        private set

    /** What is asked before the open sheet can be saved, and what was answered. */
    val question = FormQuestion()

    /** The key of the last change that was saved, so the sheet it came from can close. */
    var done by mutableStateOf<String?>(null)
        private set

    /** What the last change did, for a screen reader when what was tapped is no longer there. */
    var said by mutableStateOf<String?>(null)
        private set

    private var session: StockSession? = null
    private var owner: ActiveRecords? = null
    private var loading: Job? = null
    private var again: () -> Unit = {}
    private var broughtIntoView = false

    fun today() = clock.now().toLocalDateTime(zone).date

    val space get() = read?.space

    /** What was last read from [space], kept while a new read is under way. Never another collection's. */
    fun data(space: RecordSpace) = read?.takeIf { it.space == space }

    fun load(view: CollectionView, page: SuppliesPage, language: String, mixing: List<String>, pests: List<String>) {
        // For a moment after a change of collection the two can differ
        val active = app.sync.state.value.active?.takeIf { it.space == view.space } ?: return
        again = { load(view, page, language, mixing, pests) }
        // An older read that ends late would put back what a newer one has replaced
        loading?.cancel()
        loading = viewModelScope.launch {
            try {
                if (owner != active) {
                    session = StockSession(
                        app.records.open(), active, clock, zone,
                        isCurrent = { app.sync.state.value.active == active },
                        saved = { app.sync.localWrite(active) },
                    )
                    owner = active
                }
                val session = checkNotNull(session)
                val before = data(view.space) ?: SuppliesRead(view.space)
                read = withContext(Dispatchers.Default) {
                    val inches = session.usesInches()
                    val words = StockWords(mixing, pests) { pot -> potName(potChoice(pot.key.id, pot.data), inches, app.resources) }
                    when (page) {
                        SuppliesPage.Overview -> before.copy(overview = session.supplies(language, words))
                        SuppliesPage.Stock -> before.copy(stock = session.stock(language, words))
                        SuppliesPage.Shopping -> before.copy(shopping = session.shopping(language, words))
                    }
                }
                failed = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log(error)
                // What was read before stays, since the next revision reads the records again anyway
                failed = data(view.space)?.has(page) != true
            }
        }
    }

    /** Saves one [change]. [says] is read out when it has been. */
    fun save(key: String, says: String? = null, change: suspend StockSession.() -> Unit) {
        val session = session ?: return
        if (busy) return
        busy = true
        problem = null
        said = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.Default) { session.change() }
                if (question.form == key) question.clear()
                done = key
                said = says
                again()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (asked: AskFirst) {
                question.ask(asked.question)
                // The page behind the sheet shows what the question is about
                again()
            } catch (error: Exception) {
                question.hide()
                val gone = error is StockGoneException
                if (gone) again() else log(error)
                broughtIntoView = false
                problem = StockProblem(key, gone)
            } finally {
                busy = false
            }
        }
    }

    /** Forgets a change that was not saved, when a page or a sheet is opened. */
    fun clearProblem() {
        problem = null
        said = null
    }

    /** True once for each problem, so the list isn't moved again when its card comes back on screen. */
    fun shouldBringIntoView() = !broughtIntoView.also { broughtIntoView = true }

    // Only the type and where it was thrown: a message can quote a record.
    private fun log(error: Exception) {
        Log.e("Supplies", "The supplies failed: ${error.javaClass.name}\n${error.stackTrace.joinToString("\n")}")
    }

    companion object {
        val Factory = viewModelFactory {
            initializer { SuppliesViewModel(checkNotNull(this[APPLICATION_KEY])) }
        }
    }
}
