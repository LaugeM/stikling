package app.stikling.sitter

import app.stikling.ActiveRecords
import app.stikling.core.care.*
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.isDeleted
import app.stikling.core.today.TodayData
import app.stikling.edits.SheetCopy
import app.stikling.edits.sheetOwner
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Only a private reference enters saved-instance state, not the collection's rows. A new
 * visit has a new token. The existing private sheet-cache cleanup also covers these files. */
internal class SitterVisitCopy(base: File, private val active: ActiveRecords, private val visit: String) {
    private val folder = SheetCopy.folder(base, active.person)
    private val original = SheetCopy(folder, visit)
    private val changes = File(folder, "$visit.changes")
    private var reference: String? = null

    @Serializable
    private data class Rows(val owner: String, val sheet: String?, val plants: Map<String, JsonObject>)

    /** Values we ourselves have saved are new baselines, not answers to later conflict questions.
     * Keep each full row only once. The empty key is the singleton sheet, never a plant id. */
    @Serializable
    internal data class Writes(val values: Map<String, String?>, val rows: Map<String, String>) {
        fun source(field: String) = SitterSource(
            rows[if (field.startsWith("water:")) field.substringAfter(':') else ""], values[field],
        )
    }

    /** Called only when Android is saving the open screen. Large collections never enter its Bundle. */
    fun keep(data: SitterData, writes: Writes): String {
        reference?.let { return it }
        val rows = Rows(active.sheetOwner, data.sheetRecord?.json,
            data.extra.filterKeys { it.kind == SubjectType.Plant }.mapKeys { it.key.id })
        val ref = original.saveText("before", Json.encodeToString(rows), privateOnly = true)
            ?: throw IOException("Could not keep sitter sheet opening")
        write(writes)
        reference = ref
        return ref
    }

    /** Even if a write finishes after Android's last onSaveInstanceState, a later process sees
     * the exact fields we wrote. A failed checkpoint leaves the pick in the separate durable queue. */
    suspend fun written(writes: Writes) {
        if (reference != null) withContext(Dispatchers.IO) { write(writes) }
    }

    private fun write(writes: Writes) {
        val bytes = Json.encodeToString(writes).toByteArray(Charsets.UTF_8)
        val temp = File.createTempFile("sitter-write", null, folder)
        try {
            temp.outputStream().use { out -> out.write(bytes); out.fd.sync() }
            Files.move(temp.toPath(), changes.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    suspend fun read(ref: String): Pair<SitterData, Writes> = withContext(Dispatchers.IO) {
        // Never reinterpret a missing or damaged private opening as today's copy of the sheet.
        require(ref.startsWith("@$visit:"))
        val rows = Json.decodeFromString<Rows>(checkNotNull(original.readText("before", ref)))
        require(rows.owner == active.sheetOwner)
        val sheet = rows.sheet?.let { RawRecord.read(active.space, "sitterSheets", it) }
        val choices = sheet?.takeUnless { it.isDeleted() }?.let { SitterChoices.read(it.data) } ?: SitterChoices()
        val data = SitterData(choices, sheet, TodayData(),
            rows.plants.mapKeys { SitterSubjectId(SubjectType.Plant, it.key) }, emptySet())
        val saved = changes.bufferedReader(Charsets.UTF_8).use { Json.decodeFromString<Writes>(it.readText()) }
        reference = ref
        data to saved
    }
}
