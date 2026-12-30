package app.stikling.orders

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.edits.AskFirst
import app.stikling.core.names.NameSuggester
import app.stikling.core.photos.covers
import app.stikling.core.sync.FileRules
import app.stikling.core.model.Plant
import app.stikling.core.model.Propagation
import app.stikling.core.orders.OpenOrder
import app.stikling.core.orders.OrderPageData
import app.stikling.core.orders.ParcelChoice
import app.stikling.core.storage.RecordStore
import app.stikling.edits.FormQuestion
import app.stikling.edits.sheetOwner
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

internal enum class OrderWork { Save, Delete, Unpack, RenameFile }

internal enum class OrderWorkState { Busy, Done, Failed, Gone }

/** The newest write, and the form or sheet it is [from], which has an id of its own each time it is opened. */
internal data class OrderJob(
    val from: String, val work: OrderWork, val state: OrderWorkState, val skipped: Int = 0,
    /** The order that was unpacked, so its page can say that it failed when the box isn't open any more. */
    val box: String? = null,
)

/**
 * Holds the orders of one sign-in and collection while the phone is turned. The work is in [OrderSession]. One write runs at
 * a time, so a second tap does nothing.
 */
internal class OrdersViewModel(
    private val app: StiklingApplication, private val active: ActiveRecords, private val language: String, private val clock: Clock = Clock.System,
    private val zone: () -> TimeZone = { TimeZone.currentSystemDefault() },
    private val open: suspend () -> RecordStore = { app.records.open() },
    private val currentRecords: () -> ActiveRecords? = { app.sync.state.value.active },
) : ViewModel() {
    internal val fileCopies = OrderFileCopies()
    internal val fileOwner get() = active.sheetOwner
    internal val media get() = app.media
    internal fun current() = currentRecords() == active
    internal suspend fun files() = OrderFiles(open(), media, active, ::current, { app.sync.localWrite(active) }, language)
    internal suspend fun fetchFile(id: String) = app.sync.fetchOrderFile(active, id)

    internal suspend fun covers(plants: List<String>, cuttings: List<String> = emptyList()): Map<String, String> {
        val subjects = plants.map { Plant(it) } + cuttings.map { Propagation(it) }
        return if (subjects.isEmpty()) emptyMap() else open().covers(space, subjects, zone(), ::log)
    }

    var revision by mutableStateOf(0L)
        private set
    var addingTo by mutableStateOf<String?>(null)
        private set
    var addError by mutableStateOf<Pair<String, Int>?>(null)
        private set

    /** The picker can return several files. Keep the whole selection through a rotation. */
    fun addFiles(order: String, chosen: List<android.net.Uri>) {
        if (addingTo != null || chosen.isEmpty() || !active.canEdit || !current()) return
        addingTo = order
        addError = null
        viewModelScope.launch {
            try {
                for (uri in chosen.distinct()) {
                    if (!current()) break
                    try {
                        val full = withContext(Dispatchers.IO) {
                            val files = files()
                            val noRoom = files.list(order).size >= FileRules.MAX_FILES_PER_RECORD
                            if (!noRoom) addFile(app, files, order, uri)
                            noRoom
                        }
                        if (full) {
                            addError = order to R.string.order_file_full
                            break
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        addError = order to R.string.order_file_failed
                    }
                }
            } finally {
                addingTo = null
            }
        }
    }

    fun clearAddError() { addError = null }

    val space get() = active.space
    var data by mutableStateOf<OrderPageData?>(null)
        private set
    /** Comes after the orders, and is only a help. */
    var names by mutableStateOf<NameSuggester?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    var today by mutableStateOf(clock.now().toLocalDateTime(zone()).date)
        private set
    var job by mutableStateOf<OrderJob?>(null)
        private set

    /** What the form that is open asks before it can be saved. */
    val question = FormQuestion()

    private var session: OrderSession? = null
    private var loading: Job? = null

    fun refresh() {
        // An older read that ends late would put back what a newer one has replaced
        loading?.cancel()
        loading = viewModelScope.launch {
            try {
                read()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(e)
                // A form that waits for latest() has to keep its way to try again
                failed = data == null || failed
            }
        }
    }

    /** What is stored now, or null when it can't be read, and then the page says so. */
    suspend fun latest(): OrderPageData? = try {
        val session = session()
        val read = withContext(Dispatchers.Default) { session.load() }
        today = clock.now().toLocalDateTime(zone()).date
        read
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log(e)
        failed = true
        null
    }

    fun opened(from: String) = question.opened(from)

    fun save(from: String, form: OpenOrder) {
        val answers = question.answers
        run(from, OrderWork.Save) { it.save(form, answers); 0 }
    }

    fun renameFile(from: String, order: String, file: String, openedName: String, draft: String) {
        val answers = question.answers
        run(from, OrderWork.RenameFile) { files().rename(order, file, openedName, draft, answers); 0 }
    }

    fun delete(from: String, id: String) = run(from, OrderWork.Delete) { it.delete(id); 0 }

    fun unpack(from: String, id: String, choices: List<ParcelChoice>, day: LocalDate, place: String?) =
        run(from, OrderWork.Unpack, id) { it.unpack(id, choices, day, place) }

    /** The box that was saved [from] showed that it failed, so the page doesn't say it too. */
    fun seen(from: String) {
        if (job?.from == from && job?.state == OrderWorkState.Failed) job = null
    }

    private fun run(from: String, work: OrderWork, box: String? = null, write: suspend (OrderSession) -> Int) {
        // One that is done stays done, so a tap while its form closes doesn't run it again
        if (job?.state == OrderWorkState.Busy || job?.from == from && job?.state == OrderWorkState.Done) return
        val started = OrderJob(from, work, OrderWorkState.Busy, box = box)
        job = started
        viewModelScope.launch {
            val done = try {
                val skipped = withContext(Dispatchers.Default) { write(session()) }
                started.copy(state = OrderWorkState.Done, skipped = skipped)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AskFirst) {
                job = null
                question.ask(e.question)
                return@launch
            } catch (_: OrderGoneException) {
                started.copy(state = OrderWorkState.Gone)
            } catch (e: Exception) {
                log(e)
                started.copy(state = OrderWorkState.Failed)
            }
            if (done.state == OrderWorkState.Gone) job = done
            if (done.state == OrderWorkState.Done && (work == OrderWork.Save || work == OrderWork.RenameFile)) question.clear()
            // The page behind the form shows what was saved as soon as the form is gone
            if (done.state != OrderWorkState.Failed) {
                loading?.cancel()
                try {
                    read()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log(e)
                }
            }
            job = done
        }
    }

    private suspend fun read() {
        val session = session()
        val read = withContext(Dispatchers.Default) { session.load() }
        today = clock.now().toLocalDateTime(zone()).date
        data = read
        revision++
        failed = false
        if (!read.canEdit) return
        viewModelScope.launch {
            val words = app.names.dictionary()
            val index = app.names.searchIndex(language)
            names = withContext(Dispatchers.Default) { NameSuggester(words, read.names, index) }
        }
    }

    private suspend fun session(): OrderSession = session ?: OrderSession(
        open(), active, clock, zone, language, isCurrent = ::current,
        saved = { app.sync.localWrite(active) },
    ).also { session = it }

    private fun log(e: Exception) {
        // Only the type and where it was thrown: a message can quote a record.
        Log.e("Orders", "An order failed: ${e.javaClass.name}\n${e.stackTrace.joinToString("\n")}")
    }
}

/** The same one for the list, an order and its form. Another person, role or collection gets one of its own. */
@Composable
internal fun ordersModel(app: StiklingApplication, active: ActiveRecords, revision: Long): OrdersViewModel {
    val language = stringResource(R.string.today_language)
    val model: OrdersViewModel = viewModel(key = "orders|${active.space.id}|${active.hashCode()}|$language",
        factory = viewModelFactory { initializer { OrdersViewModel(app, active, language) } })
    LifecycleStartEffect(model, revision) {
        model.refresh()
        onStopOrDispose {}
    }
    return model
}
