package app.stikling.orders

import app.stikling.ActiveRecords
import app.stikling.core.edits.EditAnswers
import app.stikling.core.media.MediaStore
import app.stikling.core.moving.AttachmentName
import app.stikling.core.moving.FileMetadataWrites
import app.stikling.core.moving.FileSubject
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.FileRules
import app.stikling.core.today.WriteContext
import app.stikling.storage.saveWrites
import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

internal data class OrderFileCopy(val title: String, val mime: String, val fingerprint: String)

/** A rotation can redeliver the same pending copy. Never let two streams truncate/write that document concurrently. */
internal class OrderFileCopies {
    private val lock = Mutex()
    private var finished: String? = null

    suspend fun once(token: String, write: suspend () -> Unit): Unit = lock.withLock {
        if (finished != token) {
            write()
            finished = token
        }
    }
}

internal class OrderFiles(
    private val store: RecordStore, private val media: MediaStore, private val active: ActiveRecords,
    private val current: () -> Boolean, private val saved: () -> Unit, private val language: String = "en",
    private val type: FileSubject = FileSubject.Order,
) {
    private val space = active.space
    private val parents = when (type) {
        FileSubject.Plant -> "plants"
        FileSubject.Propagation -> "propagations"
        FileSubject.Order -> "orders"
    }
    private fun checkEditor() = check(active.canEdit && current())
    private fun rules() = FileMetadataWrites(
        WriteContext(space, Clock.System.now(), TimeZone.currentSystemDefault(), active.personId) { Uuid.random().toString() },
        if (active.canEdit) CollectionRole.Editor else CollectionRole.Viewer,
    )

    private suspend fun rows(order: String): List<RawRecord> {
        check(current())
        if (store.find(RecordKey(space, parents, order))?.isDeleted() != false) throw OrderGoneException()
        return store.forSubject(space, "files", order)
    }

    suspend fun list(order: String) = rules().forSubject(rows(order), type, order, language)

    suspend fun read(order: String, id: String, fetch: suspend () -> Boolean): ByteArray? {
        check(list(order).any { it.id == id })
        suspend fun local() = media.file(space, id)?.takeIf { FileRules.reads(it) }
        val bytes = local() ?: if (fetch()) local() else null
        check(current() && list(order).any { it.id == id })
        return bytes
    }

    suspend fun rename(order: String, id: String, openedName: String, proposed: String, answers: EditAnswers) {
        store.saveWrites({ active.canEdit && current() }, saved, ::OrderGoneException) {
            val result = rules().renameOnSubject(rows(order), type, order, id, openedName, proposed, answers)
            if (!result.renamed) throw OrderGoneException()
            result.writes to Unit
        }
    }

    /** Fetch first: don't offer to create an empty document when this receipt hasn't arrived yet. */
    suspend fun prepareCopy(order: String, id: String, fetch: suspend () -> Boolean): OrderFileCopy? {
        val bytes = read(order, id, fetch) ?: return null
        val file = list(order).firstOrNull { it.id == id } ?: throw OrderGoneException()
        val format = requireNotNull(FileRules.formatOf(bytes))
        return OrderFileCopy(AttachmentName.forDevice(file.name, format), format.contentType, fingerprint(bytes))
    }

    /** A picker can return much later. Recheck the order, collection and bytes before opening its destination. */
    suspend fun writeCopy(order: String, id: String, expected: String, open: () -> OutputStream) {
        val bytes = checkNotNull(read(order, id) { false })
        check(fingerprint(bytes) == expected)
        val context = currentCoroutineContext()
        context.ensureActive()
        check(current())
        open().use { out ->
            var offset = 0
            while (offset < bytes.size) {
                context.ensureActive()
                check(current())
                val count = minOf(64 * 1024, bytes.size - offset)
                out.write(bytes, offset, count)
                offset += count
            }
        }
    }

    private fun fingerprint(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

    suspend fun add(order: String, name: String?, bytes: ByteArray) {
        require(bytes.size <= FileRules.MAX_FILE_BYTES && FileRules.reads(bytes))
        val format = requireNotNull(FileRules.formatOf(bytes))
        val id = Uuid.random().toString()
        val key = RecordKey(space, "files", id)
        media.withSpaceLock(space) {
            store.saveWrites(checkCurrent = ::checkEditor, gone = ::OrderGoneException, persist = { records ->
                check(store.find(key) == null)
                try {
                    media.putFile(space, id, bytes)
                    checkEditor()
                    store.saveLocal(records)
                } catch (e: Exception) {
                    // A cancelled save can have committed. Keep the only copy when in doubt.
                    withContext(NonCancellable) {
                        if (store.find(key) == null) media.removeFile(space, id)
                    }
                    throw e
                }
            }) {
                rules().add(rows(order), type, order, id, name, format.contentType, bytes.size.toLong()) to Unit
            }
        }
        saved()
    }

    suspend fun delete(order: String, id: String) {
        media.withSpaceLock(space) {
            store.saveWrites(checkCurrent = ::checkEditor, gone = ::OrderGoneException, persist = { records ->
                store.saveLocal(records)
                // A failed cleanup is retried by DeletedMedia at startup.
                if (records.single().data.isDeletedToAll()) try {
                    store.forgetMediaOnlyHere(listOf(records.single().key))
                    media.removeFile(space, id)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The deletion is already saved.
                }
            }) {
                val files = rows(order)
                val rules = rules()
                check(rules.forSubject(files, type, order).any { it.id == id })
                rules.delete(files, id) to Unit
            }
        }
        saved()
    }
}
