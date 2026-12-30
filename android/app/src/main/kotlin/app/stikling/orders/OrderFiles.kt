package app.stikling.orders

import app.stikling.ActiveRecords
import app.stikling.core.media.MediaStore
import app.stikling.core.moving.FileMetadataWrites
import app.stikling.core.moving.FileSubject
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.FileRules
import app.stikling.core.today.WriteContext
import app.stikling.storage.saveWrites
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

internal class OrderFiles(
    private val store: RecordStore, private val media: MediaStore, private val active: ActiveRecords,
    private val current: () -> Boolean, private val saved: () -> Unit,
) {
    private val space = active.space
    private fun checkEditor() = check(active.canEdit && current())
    private fun rules() = FileMetadataWrites(
        WriteContext(space, Clock.System.now(), TimeZone.currentSystemDefault(), active.personId) { Uuid.random().toString() },
        if (active.canEdit) CollectionRole.Editor else CollectionRole.Viewer,
    )

    private suspend fun rows(order: String): List<RawRecord> {
        check(current() && store.find(RecordKey(space, "orders", order))?.isDeleted() == false)
        return store.forSubject(space, "files", order)
    }

    suspend fun list(order: String) = rules().forOrder(rows(order), order)

    suspend fun read(order: String, id: String, fetch: suspend () -> Boolean): ByteArray? {
        check(list(order).any { it.id == id })
        suspend fun local() = media.file(space, id)?.takeIf { FileRules.reads(it) }
        val bytes = local() ?: if (fetch()) local() else null
        check(current() && list(order).any { it.id == id })
        return bytes
    }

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
                rules().add(rows(order), FileSubject.Order, order, id, name, format.contentType, bytes.size.toLong()) to Unit
            }
        }
        saved()
    }

    /** Returns the newer name for confirmation when another edit got there first. */
    suspend fun rename(order: String, id: String, expected: String, name: String): String? =
        store.saveWrites<String?>({ current() && active.canEdit }, saved, ::OrderGoneException) {
            val files = rows(order)
            val rules = rules()
            val latest = rules.forOrder(files, order).single { it.id == id }.name
            if (latest != expected && latest != name.trim()) emptyList<app.stikling.core.today.RecordWrite>() to latest
            else {
                val change = rules.rename(files, id, name)
                check(change.renamed)
                change.writes to null
            }
        }.second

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
                check(rules.forOrder(files, order).any { it.id == id })
                rules.delete(files, id) to Unit
            }
        }
        saved()
    }
}
