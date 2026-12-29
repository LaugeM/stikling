package app.stikling.edits

import app.stikling.ActiveRecords
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.OpenedEntry
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The sheet keeps only a random file name in Android's saved state. A record can have years of edits. */
internal class SheetCopy(private val root: File, val token: String = UUID.randomUUID().toString()) {
    private val file = File(root, UUID.fromString(token).toString())
    private val reserve = File(root, "$token.source.gz")

    @Serializable
    private data class Copy(
        val owner: String, val subject: String, val kind: String, val json: String, val measurements: List<String>,
    )

    suspend fun keep(active: ActiveRecords, subject: String, opened: OpenedEntry) = withContext(Dispatchers.IO) {
        require(opened.row.key.space == active.space && opened.measurements.all { it.key.space == active.space })
        val copy = Copy(active.sheetOwner, subject, opened.row.key.kind, opened.row.json, opened.measurements.map { it.json })
        val text = Json.encodeToString(copy)
        try {
            // A previous source must never be used as the fallback for a newer record.
            Files.deleteIfExists(reserve.toPath())
            writeText(null, text)
        } catch (_: IOException) {
            // The open sheet still has its in-memory copy. Never recover an older version after a restart.
            file.delete()
            reserve.delete()
            return@withContext
        }
        try {
            writeText("source.gz", text)
        } catch (_: IOException) {
            // The primary file was committed.
        }
    }

    suspend fun read(active: ActiveRecords, subject: String, id: String, kinds: Set<String>): OpenedEntry? =
        withContext(Dispatchers.IO) {
            if (!active.canLog) return@withContext null
            val copy = runCatching { Json.decodeFromString<Copy>(file.readText()) }.getOrNull()
                ?: runCatching { Json.decodeFromString<Copy>(unzip(reserve)) }.getOrNull() ?: return@withContext null
            if (copy.owner != active.sheetOwner || copy.subject != subject || copy.kind !in kinds) return@withContext null
            val row = RawRecord.read(active.space, copy.kind, copy.json)
            if (row.key.id != id) return@withContext null
            OpenedEntry.of(row, copy.measurements.map { RawRecord.read(active.space, RecordKinds.measurements.name, it) })
        }

    suspend fun clear() = withContext(Dispatchers.IO) {
        reserve.delete()
        file.delete()
        for (part in listOf("changes", "shown", "draft", "departure", "before")) {
            File(root, "$token.$part").delete()
            File(root, "$token.$part.gz").delete()
        }
    }

    // Only called when Android takes a snapshot. Long notes and the text they replaced
    // can otherwise exhaust the activity's shared Binder buffer.
    fun saveText(part: String, text: String, privateOnly: Boolean = false): String? {
        if (!privateOnly && text.length <= 16_384) return text
        return try {
            writeText(part, text)
            // A second file protects the typed text if one file is lost or damaged. The
            // digest prevents a failed replacement from pairing it with a different snapshot.
            try {
                writeText("$part.gz", text)
            } catch (_: IOException) {
                // The first file was committed.
            }
            "@$token:${digest(text)}"
        } catch (_: IOException) {
            // If storage is full, only keep what fits safely in the activity state.
            text.takeIf { !privateOnly && it.length <= 32_768 }
        }
    }

    private fun writeText(part: String?, text: String) {
        root.mkdirs()
        val target = if (part == null) file else File(root, "$token.$part")
        val temp = File.createTempFile("draft", null, root)
        try {
            if (part?.endsWith(".gz") == true) GZIPOutputStream(temp.outputStream()).bufferedWriter().use { it.write(text) }
            else temp.writeText(text)
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    private fun unzip(source: File) = source.inputStream().use { input ->
        GZIPInputStream(input).bufferedReader().use { it.readText() }
    }

    private fun digest(text: String) =
        Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()))

    fun readText(part: String, text: String): String? {
        if (text == "@$token") return runCatching { File(root, "$token.$part").readText() }.getOrNull()
        if (!text.startsWith("@$token:")) return text.takeUnless { it.startsWith("@") }
        val expected = text.substringAfter(':')
        val first = runCatching { File(root, "$token.$part").readText() }.getOrNull()
        if (first != null && digest(first) == expected) return first
        return runCatching {
            unzip(File(root, "$token.$part.gz"))
        }.getOrNull()?.takeIf { digest(it) == expected }
    }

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

/** A pull can delete the measurements before it deletes their entry. Keep the last complete
 * source for that same version of the entry. The live form and writes still read the store. */
internal suspend fun OpenedEntry.forRecovery(
    previous: OpenedEntry?, copy: SheetCopy?, active: ActiveRecords, subject: String,
): OpenedEntry {
    if (row.key.kind != RecordKinds.timeline.name) return this
    val earlier = previous ?: copy?.read(active, subject, row.key.id, setOf(row.key.kind))
    if (earlier?.row != row || earlier.measurements.isEmpty()) return this
    // Keep live values when a measurement was updated in the same pull.
    return this.copy(measurements = (measurements + earlier.measurements).distinctBy { it.key })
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
