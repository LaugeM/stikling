package app.stikling.orders

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.edits.AskFirst
import app.stikling.core.moving.FileSubject
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.FileRules
import app.stikling.photos.PhotoException
import app.stikling.photos.PhotoProblem
import app.stikling.edits.FormQuestion
import app.stikling.edits.sheetOwner
import kotlinx.coroutines.*
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

internal data class AddedFiles(val added: Int = 0, val unsupported: Int = 0, val tooLarge: Int = 0, val noRoom: Int = 0)

/** One attachment controller for receipts, plant files and cutting files; no need to read unrelated orders. */
internal class AttachmentModel(
    private val app: StiklingApplication, private val active: ActiveRecords, private val language: String,
    val type: FileSubject, private val scope: CoroutineScope,
    private val open: suspend () -> RecordStore = { app.records.open() },
    private val currentRecords: () -> ActiveRecords? = { app.sync.state.value.active },
    private val day: () -> kotlinx.datetime.LocalDate = { Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date },
) {
    val space get() = active.space
    val canEdit get() = active.canEdit
    val today get() = day()
    var revision by mutableLongStateOf(0L)
        private set
    val question = FormQuestion()
    var job by mutableStateOf<OrderJob?>(null)
        private set
    internal val fileCopies = OrderFileCopies()
    internal val fileOwner get() = if (type == FileSubject.Order) active.sheetOwner else "${active.sheetOwner}:${type.name}"
    internal val media get() = app.media
    internal fun current() = currentRecords() == active
    internal suspend fun files() = OrderFiles(open(), media, active, ::current, { app.sync.localWrite(active) }, language, type)
    internal suspend fun fetchFile(id: String) = app.sync.fetchOrderFile(active, id)

    var addingTo by mutableStateOf<String?>(null)
        private set
    var addError by mutableStateOf<Pair<String, Int>?>(null)
        private set

    var report by mutableStateOf<Pair<String, AddedFiles>?>(null)
        private set

    /** The picker can return several files. Keep the whole selection through a rotation. */
    fun addFiles(order: String, chosen: List<android.net.Uri>) {
        if (addingTo != null || chosen.isEmpty() || !active.canEdit || !current()) return
        addingTo = order
        clearAddError()
        scope.launch {
            try {
                addAttachmentSelection(type, chosen.distinct(), ::current,
                    remaining = { withContext(Dispatchers.IO) { FileRules.MAX_FILES_PER_RECORD - files().list(order).size } },
                    addIfRoom = { uri ->
                        withContext(Dispatchers.IO) {
                            val files = files()
                            val noRoom = files.list(order).size >= FileRules.MAX_FILES_PER_RECORD
                            if (!noRoom) addFile(app, files, order, uri)
                            !noRoom
                        }
                    },
                    error = { addError = order to it },
                    report = { if (current()) report = order to it },
                )
            } finally {
                addingTo = null
            }
        }
    }

    fun clearAddError() { addError = null; report = null }

    fun opened(form: String) = question.opened(form)

    fun renameFile(form: String, subjectId: String, fileId: String, openedName: String, draft: String) {
        if (job?.state == OrderWorkState.Busy || (job?.from == form && job?.state == OrderWorkState.Done)) return
        val started = OrderJob(form, OrderWork.RenameFile, OrderWorkState.Busy)
        val answers = question.answers
        job = started
        scope.launch {
            job = try {
                withContext(Dispatchers.IO) { files().rename(subjectId, fileId, openedName, draft, answers) }
                question.clear()
                revision++
                started.copy(state = OrderWorkState.Done)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AskFirst) {
                question.ask(e.question)
                null
            } catch (_: OrderGoneException) {
                started.copy(state = OrderWorkState.Gone)
            } catch (_: Exception) {
                started.copy(state = OrderWorkState.Failed)
            }
        }
    }
}


/** Match the web profile picker's initial limit, without borrowing a slot from an unsuccessful file.
 * Existing order behavior remains unchanged. The add callback also rechecks space before every save. */
internal suspend fun <T> addAttachmentSelection(
    type: FileSubject, chosen: List<T>, current: () -> Boolean,
    remaining: suspend () -> Int, addIfRoom: suspend (T) -> Boolean,
    error: (Int) -> Unit, report: (AddedFiles) -> Unit,
) {
    var result = AddedFiles()
    try {
        if (!current()) return
        val selection = if (type == FileSubject.Order) chosen else {
            val available = try {
                remaining().coerceAtLeast(0)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error(R.string.order_file_failed)
                return
            }
            chosen.take(available).also { result = result.copy(noRoom = chosen.size - it.size) }
        }
        for ((index, item) in selection.withIndex()) {
            if (!current()) break
            try {
                if (!addIfRoom(item)) {
                    // More files can arrive while we read. Include the already skipped suffix exactly once.
                    result = result.copy(noRoom = result.noRoom + selection.size - index)
                    if (type == FileSubject.Order) error(R.string.order_file_full)
                    break
                }
                result = result.copy(added = result.added + 1)
            } catch (_: AttachmentTooLarge) {
                result = result.copy(tooLarge = result.tooLarge + 1)
                if (type == FileSubject.Order) error(R.string.order_file_failed)
            } catch (e: PhotoException) {
                if (e.problem == PhotoProblem.Unsupported) result = result.copy(unsupported = result.unsupported + 1)
                if (type == FileSubject.Order || e.problem != PhotoProblem.Unsupported) error(R.string.order_file_failed)
            } catch (_: AttachmentUnreadableImage) {
                if (type == FileSubject.Order) error(R.string.order_file_failed)
                else result = result.copy(unsupported = result.unsupported + 1)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error(R.string.order_file_failed)
            }
        }
    } finally {
        report(result)
    }
}
