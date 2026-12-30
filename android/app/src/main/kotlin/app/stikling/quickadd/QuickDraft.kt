package app.stikling.quickadd

import app.stikling.core.model.Place
import app.stikling.core.model.RecordReader
import app.stikling.core.names.EverydayNameBook
import app.stikling.core.quickadd.QuickPlant
import app.stikling.core.quickadd.quickPlants
import app.stikling.core.quickadd.quickWrites
import app.stikling.core.storage.RecordKey
import app.stikling.core.today.Places
import app.stikling.core.today.RecordWrite
import app.stikling.edits.sheetOwner
import app.stikling.imports.ImportCheckpoint
import app.stikling.imports.ReceiptFile
import app.stikling.moving.TransferDraft
import app.stikling.moving.TransferSession
import java.io.File
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class QuickDraft(
    val firstId: String,
    val text: String = "",
    val room: String = "",
    val removed: Set<Int> = emptySet(),
)

internal fun quickFile(root: File, session: TransferSession): ReceiptFile {
    val owner = session.active.sheetOwner
    val token = UUID.nameUUIDFromBytes("quick-add:$owner".toByteArray()).toString()
    return TransferDraft(root, token, owner)
}

internal class QuickBatch(private val session: TransferSession, private val file: ReceiptFile) {
    private val reader = RecordReader(session.zone)
    private val book by lazy { EverydayNameBook(session.everyday, session.language) }
    private val space = session.active.space
    private var seen: String? = null

    private suspend fun committed(draft: QuickDraft) =
        session.store.find(RecordKey(space, "plants", draft.firstId)) != null

    // A replacement activity waits for an in-flight save before offering the draft again.
    suspend fun restore(): QuickDraft = saving.withLock {
        check(session.active.canEdit)
        val text = synchronized(ImportCheckpoint.lock) { file.load().also { seen = it } }
        if (text == null) return@withLock QuickDraft(UUID.randomUUID().toString())
        val draft = Json.decodeFromString<QuickDraft>(text)
        if (!committed(draft)) draft else {
            discard()
            QuickDraft(UUID.randomUUID().toString())
        }
    }

    fun edit(draft: QuickDraft) = synchronized(ImportCheckpoint.lock) {
        check(session.active.canEdit && savingId != draft.firstId && file.load() == seen)
        val text = Json.encodeToString(draft)
        file.save(text)
        check(file.load() == text)
        seen = text
    }

    fun discard() = synchronized(ImportCheckpoint.lock) {
        check(file.load() == seen && savingId == null)
        file.clear()
        seen = null
    }

    suspend fun places(): Places {
        check(session.active.canEdit)
        return Places(session.store.list(space, "places").mapNotNull { reader.decode<Place>(it.data, keepMerges = true) })
    }

    suspend fun preview(draft: QuickDraft): List<QuickPlant> {
        check(session.active.canEdit)
        return quickPlants(draft.text, session.dictionary, session.everydayIndex, book, session.language,
            session.store.list(space, "plants"), reader).filterNot { it.index in draft.removed }
    }

    suspend fun save(draft: QuickDraft, rows: List<QuickPlant>) = saving.withLock {
        val text = Json.encodeToString(draft)
        synchronized(ImportCheckpoint.lock) { savingId = draft.firstId }
        try {
            session.write<Unit> {
                if (committed(draft)) emptyList<RecordWrite>() to Unit else {
                    synchronized(ImportCheckpoint.lock) { check(file.load() == text) }
                    quickWrites(draft.firstId, rows, draft.room, places(), session.role, session.context()) to Unit
                }
            }
            synchronized(ImportCheckpoint.lock) {
                if (file.load() == text) {
                    file.clear()
                    seen = null
                }
            }
        } finally {
            synchronized(ImportCheckpoint.lock) { savingId = null }
        }
    }

    private companion object {
        val saving = Mutex()
        var savingId: String? = null
    }
}
