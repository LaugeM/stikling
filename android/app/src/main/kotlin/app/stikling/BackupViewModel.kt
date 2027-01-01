package app.stikling

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.content.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.stikling.core.backup.BackupFormatException
import app.stikling.core.backup.BackupList
import app.stikling.core.backup.BackupLists
import app.stikling.core.backup.BackupTooNewException
import app.stikling.core.backup.hasRestoreContent
import app.stikling.core.backup.protectRestore
import app.stikling.core.storage.RecordSpace
import app.stikling.storage.EarlierRestoreUnfinishedException
import app.stikling.storage.RestoreCleanupException
import app.stikling.storage.RestoreSourceChanged
import app.stikling.storage.backup.BackupWriteResult
import app.stikling.storage.backup.BackupZipReader
import app.stikling.storage.backup.IncompleteBackup
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull

internal class BackupDays(context: Context) {
    private val days = context.getSharedPreferences("backup-days", Context.MODE_PRIVATE)

    fun read(space: RecordSpace) = days.getString(space.id, null)?.let(LocalDate::parse)

    fun save(space: RecordSpace, day: LocalDate) = days.edit { putString(space.id, day.toString()) }

    fun forget(space: RecordSpace) = days.edit(commit = true) { remove(space.id) }
}

internal data class BackupSummary(
    val day: LocalDate, val plants: Int, val propagations: Int, val photos: Int, val files: Int,
    /** The file has lists a newer version added, which a restore leaves out. */
    val unknown: Boolean = false,
    val noOriginals: Boolean = false,
    val saveFirst: Boolean = false,
)

/** What a backup or restore ended with. A backup that was saved without everything lists what was left out. */
internal data class BackupOutcome(val message: Int, val photos: Int = 0, val files: Int = 0, val unknown: Boolean = false,
    val added: Int = 0, val skipped: Int = 0,
    /** Saved, but nobody could read it back. Said on its own, below what the message says. */
    val unchecked: Boolean = false)

/**
 * What to tell the person after the ZIPs are saved. Only a complete backup counts as the last one.
 * As on the web, a photo is missing when its full size or its thumbnail is.
 */
internal fun BackupWriteResult.outcome() = when {
    small -> BackupOutcome(R.string.backup_small_saved, missingThumbnails, missingFiles)
    complete -> BackupOutcome(R.string.backup_saved)
    else -> BackupOutcome(R.string.backup_partial, missingPhotos + missingThumbnails, missingFiles)
}

/** The same outcome when nobody could read the copy back. What is missing is still said. */
internal fun BackupOutcome.notChecked() =
    if (photos == 0 && files == 0) copy(message = R.string.backup_unchecked) else copy(unchecked = true)

internal sealed interface BackupState {
    data class Idle(val outcome: BackupOutcome? = null) : BackupState
    data class Busy(val message: Int) : BackupState
    class Destination(val names: List<String>, val fallback: Boolean = false) : BackupState {
        val picked = CompletableDeferred<Uri?>()
        var launched = false
    }
    class SafetyChoice : BackupState {
        val retry = CompletableDeferred<Boolean>()
    }
    class Confirm(val summary: BackupSummary) : BackupState {
        val confirmed = CompletableDeferred<Unit>()
    }
}

/** Keep the exact files the person reviewed until they confirm, including across a rotation. */
internal class BackupViewModel(
    private val app: StiklingApplication,
    private val active: ActiveRecords,
    private val worker: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    val choices = BackupChoices(app, active.space.id)
    private val mutable = MutableStateFlow<BackupState>(BackupState.Idle())
    val state = mutable.asStateFlow()
    private var work: Job? = null
    private var leavesOut = false

    fun cancel() {
        work?.cancel()
    }

    fun picked(uri: Uri?) {
        (state.value as? BackupState.Destination)?.picked?.complete(uri)
    }

    fun pickerFailed() {
        val destination = state.value as? BackupState.Destination
        if (destination != null) destination.picked.completeExceptionally(IllegalStateException())
        else mutable.value = BackupState.Idle(BackupOutcome(R.string.backup_read_failed))
    }

    fun folderFailed() {
        mutable.value = BackupState.Idle(BackupOutcome(R.string.backup_folder_failed))
    }

    fun chooseFolder(uri: Uri?) = run(R.string.backup_folder_busy, R.string.backup_folder_failed) {
        check(app.sync.state.value.active == active)
        choices.folder(uri)
        BackupOutcome(if (uri == null) R.string.backup_folder_stopped else R.string.backup_folder_set)
    }

    /** False when the files are saved but could not be read back. */
    private suspend fun save(folder: File, names: List<String>, tree: Uri? = null): Boolean {
        val parts = names.map { File(folder, it) }
        fun checkActive() = check(app.sync.state.value.active == active)
        checkActive()
        if (tree != null) {
            mutable.value = BackupState.Busy(R.string.backup_saving)
            try {
                return app.contentResolver.saveBackup(tree, parts, useTree = true, checkActive = ::checkActive)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                checkActive()
                choices.folder(null)
            }
        }
        val destination = BackupState.Destination(names, fallback = tree != null)
        mutable.value = destination
        val uri = destination.picked.await() ?: throw CancellationException()
        mutable.value = BackupState.Busy(R.string.backup_saving)
        if (parts.size > 1) return app.contentResolver.saveBackup(uri, parts, checkActive = ::checkActive)
        return app.pickedCopies.saving {
            app.contentResolver.saveBackup(uri, parts, warning = app.getString(R.string.backup_csv_incomplete), checkActive = ::checkActive)
        }
    }

    fun export(type: Export, gone: Boolean = true, references: Boolean = true) =
        run(R.string.backup_export_busy, R.string.backup_export_failed) { folder ->
            val (names, result) = app.prepareExport(active, folder, type, gone, references)
            if (names.isEmpty() || save(folder, names)) result else BackupOutcome(R.string.backup_export_unchecked)
        }

    fun make(pages: BackupPages? = null) = run(R.string.backup_packing, R.string.backup_save_failed) { folder ->
        val options = choices.options.value
        val readable = if (options.readable) pages ?: BackupPages(app.resources) else null
        val (result, day) = app.sync.export(active, folder, options.small, readable)
        val checked = save(folder, result.fileNames, options.folder)
        // As on the web, an incomplete backup is saved anyway but isn't the last one, so the date and
        // the reminder stay as they were.
        // Neither is one nobody could read back.
        if (result.complete && checked) {
            app.backupDays.save(active.space, day)
            app.sync.backupSaved(active)
        }
        result.outcome().let { if (checked) it else it.notChecked() }
    }

    fun read(uris: List<Uri>) {
        if (uris.isEmpty() || !active.canEdit) return
        run(R.string.backup_reading, R.string.backup_read_failed) { folder ->
            check(app.sync.state.value.active == active)
            val resolver = app.contentResolver
            val selected = uris.distinct()
            BackupZipReader.checkPartNames(selected.map { uri ->
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                } ?: uri.lastPathSegment.orEmpty()
            })
            val parts = selected.mapIndexed { index, uri ->
                val part = File(folder, "$index.zip")
                checkNotNull(app.contentResolver.openInputStream(uri)).use { input ->
                    part.outputStream().use { output -> input.copyPart(output) }
                }
                part
            }
            val zone = TimeZone.currentSystemDefault()
            val file = BackupZipReader.read(parts, zone)
            fun count(list: BackupList) =
                file.records(list).count { it["deletedAt"] == null || it["deletedAt"] == JsonNull }
            val unknown = file.unknown.values.any { it is JsonArray && it.isNotEmpty() }
            val noOriginals = count(BackupLists.photos) > 0 && parts.none { part ->
                java.util.zip.ZipFile(part).use { zip ->
                    zip.entries().asSequence().any { it.name.startsWith("photos/") && "-small" !in it.name && !it.isDirectory }
                }
            }
            val confirmation = BackupState.Confirm(
                BackupSummary(
                    file.exportedAt.toLocalDateTime(zone).date, count(BackupLists.plants),
                    count(BackupLists.propagations), count(BackupLists.photos), count(BackupLists.files), unknown, noOriginals,
                    saveFirst = app.records.open().hasRestoreContent(active.space),
                ),
            )
            mutable.value = confirmation
            confirmation.confirmed.await()
            // The final transaction checks for edits since this point, even when the
            // collection was empty or a sync finished while the picker was open.
            var guarded = app.records.forRestore(active.space, active.person)
            val restored = protectRestore(
                hasContent = { guarded.hasRestoreContent(active.space) },
                saveWholeCopy = { saveBeforeRestore(folder) },
                retryRatherThanSkip = {
                    val choice = BackupState.SafetyChoice()
                    mutable.value = choice
                    val retry = choice.retry.await()
                    if (retry) guarded = app.records.forRestore(active.space, active.person)
                    retry
                },
                restore = {
                    mutable.value = BackupState.Busy(R.string.backup_restoring)
                    leavesOut = unknown
                    app.sync.restore(active, parts, guarded)
                },
            )
            val changed = with(restored.counts) { added > 0 || updated > 0 || broughtBack > 0 }
            val message = if (changed || restored.photos > 0 || restored.files > 0) R.string.backup_restored
                else R.string.backup_unchanged
            BackupOutcome(message, unknown = unknown)
        }
    }

    private suspend fun saveBeforeRestore(work: File): Boolean {
        mutable.value = BackupState.Busy(R.string.backup_before)
        val folder = File(work, "safety")
        try {
            Files.createDirectory(folder.toPath())
            return packAndSave(folder)
        } catch (e: RestoreCleanupException) {
            throw EarlierRestoreUnfinishedException(e)
        } catch (_: IOException) {
            // A full cache must leave the chosen backup ready for a retry or an explicit skip.
            check(app.sync.state.value.active == active)
            return false
        } finally {
            folder.deleteRecursively()
        }
    }

    private suspend fun packAndSave(folder: File): Boolean {
        val options = choices.options.value
        val (result, day) = app.sync.export(active, folder, small = false,
            pages = if (options.readable) BackupPages(app.resources) else null, prefix = "stikling-before-restore")
        // A byte-for-byte copy is useless if the restore reader would reject a local record.
        BackupZipReader.verify(result.fileNames.map { File(folder, it) }, TimeZone.currentSystemDefault())
        if (!result.complete) return false
        val verified = try {
            save(folder, result.fileNames, options.folder)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            check(app.sync.state.value.active == active)
            false
        }
        if (!verified) return false
        check(app.sync.state.value.active == active)
        app.backupDays.save(active.space, day)
        app.sync.backupSaved(active)
        return true
    }

    private fun run(message: Int, error: Int, action: suspend (File) -> BackupOutcome) {
        if (mutable.value !is BackupState.Idle || work?.isCompleted == false) return
        mutable.value = BackupState.Busy(message)
        var result: BackupOutcome? = null
        work = viewModelScope.launch(worker) {
            try {
                val folder = Files.createTempDirectory(app.cacheDir.toPath(), WORK_FOLDER).toFile()
                try {
                    result = action(folder)
                } finally {
                    folder.deleteRecursively()
                }
            } catch (_: CancellationException) {
                // A cancelled picker or operation returns to the backup choices.
            } catch (_: RestoreSourceChanged) {
                result = BackupOutcome(R.string.backup_changed)
            } catch (_: UnsafeBackupDestination) {
                result = BackupOutcome(R.string.backup_choose_safe_destination)
            } catch (_: RestoreNeedsConnection) {
                result = BackupOutcome(R.string.backup_connection)
            } catch (_: RestoreAccessDenied) {
                result = BackupOutcome(R.string.backup_denied)
            } catch (_: RestoreCleanupException) {
                result = BackupOutcome(R.string.backup_recover, unknown = leavesOut)
            } catch (_: EarlierRestoreUnfinishedException) {
                result = BackupOutcome(R.string.backup_unfinished)
            } catch (_: IncompleteBackup) {
                result = BackupOutcome(R.string.backup_incomplete)
            } catch (_: BackupTooNewException) {
                result = BackupOutcome(R.string.backup_newer)
            } catch (e: Exception) {
                result = BackupOutcome(
                    when (mutable.value) {
                        BackupState.Busy(R.string.backup_restoring) -> R.string.backup_restore_failed
                        BackupState.Busy(R.string.backup_before) ->
                            if (e is BackupFormatException) R.string.backup_unreadable else R.string.backup_not_saved
                        else -> error
                    },
                )
            }
        }
        // Back can cancel the job before the dispatcher starts it, so even its finally would never run.
        work?.invokeOnCompletion { mutable.value = BackupState.Idle(result) }
    }
}

/**
 * Clears the ZIPs of a backup or restore whose process died, which Android would keep until space
 * runs out. [started] is when this process began. A folder made since then can be in use, and
 * some file systems only store whole seconds, so leave the last ten seconds before it alone too.
 */
internal fun clearOldBackupWork(cache: File, started: Long) {
    val old = cache.listFiles { file -> file.isDirectory && file.name.startsWith(WORK_FOLDER) }.orEmpty()
    for (folder in old) if (folder.lastModified() < started - 10_000) folder.deleteRecursively()
}

private const val WORK_FOLDER = "backup-"

// The public copy is separate from making/validating the private cache ZIPs.
internal suspend fun ContentResolver.saveBackup(uri: Uri, parts: List<File>, useTree: Boolean = parts.size > 1, warning: String? = null, checkActive: () -> Unit): Boolean {
    val resolver = this
    val parent = if (useTree) DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri)) else null
    return publishBackupParts(object : BackupDocuments<Uri> {
        override val csvWarning = warning
        override fun create(name: String): Uri =
            checkNotNull(DocumentsContract.createDocument(resolver, checkNotNull(parent), "application/octet-stream", name))
        override fun names(): Set<String> {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
            return checkNotNull(resolver.query(children, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)).use { cursor ->
                buildSet { while (cursor.moveToNext()) cursor.getString(0)?.let(::add) }
            }
        }
        override fun name(document: Uri): BackupDocumentName? =
            if (document.scheme == ContentResolver.SCHEME_FILE) {
                val file = File(checkNotNull(document.path))
                BackupDocumentName(file.name, true, file.length())
            } else resolver.backupDocumentName(document)
        override fun rename(document: Uri, name: String): Uri {
            if (document.scheme != ContentResolver.SCHEME_FILE)
                return checkNotNull(DocumentsContract.renameDocument(resolver, document, name))
            val source = File(checkNotNull(document.path)).toPath()
            return Uri.fromFile(Files.move(source, source.resolveSibling(name)).toFile())
        }
        override fun open(document: Uri): OutputStream = checkNotNull(resolver.openOutputStream(document, "wt"))
        override fun read(document: Uri): InputStream = checkNotNull(resolver.openInputStream(document))
        override fun remove(document: Uri) {
            if (document.scheme == ContentResolver.SCHEME_FILE) Files.deleteIfExists(File(checkNotNull(document.path)).toPath())
            else check(DocumentsContract.deleteDocument(resolver, document))
        }
    }, if (useTree) null else uri, parts, checkActive)
}

private fun ContentResolver.backupDocumentName(document: Uri): BackupDocumentName? {
    val columns = arrayOf(DocumentsContract.Document.COLUMN_FLAGS, OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    return query(document, columns, null, null, null)?.use {
        if (!it.moveToFirst()) null else it.getString(1)?.let { name ->
            val size = if (it.isNull(2)) null else it.getLong(2)
            BackupDocumentName(name, it.getInt(0) and DocumentsContract.Document.FLAG_SUPPORTS_RENAME != 0, size)
        }
    }
}
