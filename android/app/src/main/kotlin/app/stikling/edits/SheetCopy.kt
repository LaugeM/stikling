package app.stikling.edits

import app.stikling.ActiveRecords
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.OpenedEntry
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The sheet keeps only a random file name in Android's saved state. A record can have years of edits. */
internal class SheetCopy(private val root: File, val token: String = UUID.randomUUID().toString()) {
    private val file = File(root, UUID.fromString(token).toString())

    @Serializable
    private data class Copy(
        val owner: String, val subject: String, val kind: String, val json: String, val measurements: List<String>,
    )

    suspend fun keep(active: ActiveRecords, subject: String, opened: OpenedEntry) = withContext(Dispatchers.IO) {
        require(opened.row.key.space == active.space && opened.measurements.all { it.key.space == active.space })
        val copy = Copy(active.sheetOwner, subject, opened.row.key.kind, opened.row.json, opened.measurements.map { it.json })
        root.mkdirs()
        val temp = File.createTempFile("sheet", null, root)
        try {
            temp.writeText(Json.encodeToString(copy))
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
        Unit
    }

    suspend fun read(active: ActiveRecords, subject: String, id: String, kinds: Set<String>): OpenedEntry? =
        withContext(Dispatchers.IO) {
            if (!active.canLog || !file.exists()) return@withContext null
            val copy = runCatching { Json.decodeFromString<Copy>(file.readText()) }.getOrNull() ?: return@withContext null
            if (copy.owner != active.sheetOwner || copy.subject != subject || copy.kind !in kinds) return@withContext null
            val row = RawRecord.read(active.space, copy.kind, copy.json)
            if (row.key.id != id) return@withContext null
            OpenedEntry.of(row, copy.measurements.map { RawRecord.read(active.space, RecordKinds.measurements.name, it) })
        }

    suspend fun clear() = withContext(Dispatchers.IO) {
        file.delete()
        for (part in listOf("changes", "shown", "draft")) File(root, "$token.$part").delete()
    }

    // Only called when Android takes a snapshot. Long notes and the text they replaced
    // can otherwise exhaust the activity's shared Binder buffer.
    fun saveText(part: String, text: String): String? {
        if (text.length <= 16_384) return text
        return try {
            writeText(part, text)
            "@$token"
        } catch (_: java.io.IOException) {
            // If storage is full, only keep what fits safely in the activity state.
            text.takeIf { it.length <= 32_768 }
        }
    }

    private fun writeText(part: String, text: String) {
        root.mkdirs()
        val target = File(root, "$token.$part")
        val temp = File.createTempFile("draft", null, root)
        try {
            temp.writeText(text)
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    fun readText(part: String, text: String): String? =
        if (text == "@$token") runCatching { File(root, "$token.$part").readText() }.getOrNull() else text

    companion object {
        fun folder(base: File, person: RecordSpace) =
            File(File(base, "open-sheets"), UUID.nameUUIDFromBytes(person.id.toByteArray()).toString())

        /** Also clear files left by tasks that Android discarded without closing their sheets. */
        fun clean(base: File, before: Long = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(30)) {
            File(base, "open-sheets").listFiles()?.forEach { folder ->
                folder.listFiles()?.filter { it.lastModified() < before }?.forEach { it.delete() }
            }
        }
    }
}

// Stable across processes, unlike a Login instance or an enum's hash code.
internal val ActiveRecords.sheetOwner: String
    get() = Json.encodeToString(listOf(space.id, personId, role?.name, (login != null).toString()))

/** Only for reading the missing sheet through the usual readers. All saves use the real store. */
internal fun RecordStore.showing(opened: OpenedEntry): RecordStore = object : RecordStore by this {
    private val rows = (opened.measurements + opened.row).associateBy { it.key }
    override suspend fun find(key: RecordKey) = rows[key] ?: this@showing.find(key)
    override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
        val stored = this@showing.list(space, kind)
        val add = rows.values.filter { it.key.space == space && it.key.kind == kind }
        return if (add.isEmpty()) stored else stored.filterNot { it.key in rows } + add
    }
}
