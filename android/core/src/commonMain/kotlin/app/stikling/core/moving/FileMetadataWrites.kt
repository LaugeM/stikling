package app.stikling.core.moving

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditShape
import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.model.displayNameOrder
import app.stikling.core.plantform.formStamp
import app.stikling.core.storage.*
import app.stikling.core.sync.ImageFormat
import app.stikling.core.sync.FileRules
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.serialization.json.*

// The web encoder replaces isolated UTF-16 code units, including a pair split at the 200-unit limit.
private fun String.toWireText(): String = buildString {
    var i = 0
    while (i < this@toWireText.length) {
        val ch = this@toWireText[i++]
        if (ch.isHighSurrogate() && this@toWireText.getOrNull(i)?.isLowSurrogate() == true) {
            append(ch); append(this@toWireText[i++])
        } else append(if (ch.isHighSurrogate() || ch.isLowSurrogate()) '\uFFFD' else ch)
    }
}

// The web converter accepts quoted signed ASCII integers. Kotlin/JVM also parses non-ASCII digits.
private val wireInteger = Regex("[+-]?[0-9]+")
internal fun JsonElement.integerText(): String {
    val p = this as? JsonPrimitive
    return requireNotNull(p?.content?.takeIf(wireInteger::matches)) { "Invalid stored integer." }
}

enum class FileSubject { Plant, Propagation, Order }

data class OrderFile(val id: String, val name: String, val contentType: String?, val size: Long, val addedAt: kotlin.time.Instant?)

/** A name shown on a file is metadata; the extension offered to the document picker describes the actual bytes. */
object AttachmentName {
    const val MAX_LENGTH = 200
    fun valid(name: String) = DotNetText.trim(name).length in 1..MAX_LENGTH

    private val imageExtension = Regex("\\.(jpe?g|png|webp|gif|heic|heif|avif|bmp|tiff?)$", RegexOption.IGNORE_CASE)

    fun forDevice(name: String, format: ImageFormat): String {
        // The title is a single suggested filename, never a path from a synced attachment.
        val leaf = name.map { if (it == '/' || it == '\\' || it.code < 32 || it.code == 127) '_' else it }.joinToString("")
        val clean = DotNetText.trim(DotNetText.trim(leaf).take(MAX_LENGTH)).ifEmpty { "File" }
        val base = if (format == ImageFormat.Pdf) clean else clean.replace(imageExtension, "").ifEmpty { "File" }
        return if (base.endsWith("." + format.extension, ignoreCase = true)) base else "$base.${format.extension}"
    }
}

data class FileRename(val renamed: Boolean, val writes: List<RecordWrite>)

/** Plans writes to attachment metadata only. File bytes do not enter these actions. */
class FileMetadataWrites(private val c: WriteContext, private val role: CollectionRole) {
    private fun scoped(rows: List<RawRecord>): List<RawRecord> {
        authorize(c, role, "files")
        return rows.scoped(c, "files")
    }

    /** Reading a file does not require the right to edit it. */
    fun forOrder(rows: List<RawRecord>, order: String, language: String = "en"): List<OrderFile> =
        forSubject(rows, FileSubject.Order, order, language)

    fun forSubject(rows: List<RawRecord>, type: FileSubject, subjectId: String, language: String = "en"): List<OrderFile> =
        rows.scoped(c, "files").filter {
            it.live(c) && it.data.idAt("subjectId") == id(subjectId) && subject(it.data) == type.ordinal
        }.sortedWith(compareByDescending<RawRecord> { it.data.instant("addedAt", c) }
            .thenBy(displayNameOrder(language)) { it.data.text("name").orEmpty() }).map {
            OrderFile(it.key.id, it.data.text("name").orEmpty(), it.data.text("contentType"), size(it.data),
                it.data.text("addedAt")?.let { stamp -> app.stikling.core.sync.timestamp(stamp, c.zone) })
        }

    private fun subject(d: JsonObject): Int {
        val raw = d.webField("subjectType") ?: return 0
        val p = raw as? JsonPrimitive ?: throw IllegalArgumentException("Invalid attachment subject.")
        return (if (p.isString) DotNetEnum.parse(p.content, FileSubject.entries, true)?.ordinal ?: p.content.trim().takeIf(wireInteger::matches)?.toIntOrNull()
            else p.intOrNull) ?: throw IllegalArgumentException("Invalid attachment subject.")
    }

    private fun size(d: JsonObject): Long {
        val p = d.webField("size") ?: return 0L
        return requireNotNull(p.integerText().toLongOrNull()) { "Invalid stored attachment size." }
    }

    private fun checkReadable(row: RawRecord) {
        val d = row.data
        subject(d); size(d); require(d.webField("subjectId") != JsonNull); d.idAt("subjectId"); d.text("name"); d.text("contentType")
        d.instant("addedAt", c); d.instant("createdAt", c); d.instant("updatedAt", c); row.live(c)
    }

    fun add(rows: List<RawRecord>, type: FileSubject, subjectId: String, fileId: String, name: String?,
            contentType: String, size: Long): List<RecordWrite> {
        val all = scoped(rows)
        val owner = id(subjectId)
        val key = id(fileId)
        all.forEach(::checkReadable)
        require(all.count { it.live(c) && subject(it.data) == type.ordinal && it.data.idAt("subjectId") == owner } < FileRules.MAX_FILES_PER_RECORD) {
            "This subject has no room for another attachment."
        }
        require(size >= 0)
        val trimmed = DotNetText.trim(name.orEmpty())
        val clean = if (trimmed.isEmpty()) "File" else if (trimmed.length <= AttachmentName.MAX_LENGTH) trimmed
            else trimmed.take(AttachmentName.MAX_LENGTH).dropLastWhile(DotNetText::isWhiteSpace)
        val fresh = makeRecord("files", {
            put("subjectType", type.name); put("subjectId", owner); put("name", clean.toWireText())
            put("contentType", contentType); put("size", size); put("addedAt", formStamp(c.now))
        }, key, c)
        val prior = all.firstOrNull { it.key.id == key } ?: return listOf(fresh)
        // Add replaces even a deleted attachment with that id. The service builds a fresh entity,
        // so its timestamps are from this save, not from an edit of the previous entity.
        val d = prior.data
        val changes = mutableListOf<JsonEdit>()
        for ((k,v) in fresh.record.data) {
            if (k == "id") continue
            val equal = when (k) {
                "subjectType" -> subject(d) == type.ordinal
                "subjectId" -> d.idAt(k) == owner
                "size" -> size(d) == size
                "name", "contentType" -> (if (d.webField(k) == null) "" else d.text(k)) == v.jsonPrimitive.content
                "addedAt", "createdAt", "updatedAt" -> d.instant(k,c) == app.stikling.core.sync.timestamp(v.jsonPrimitive.content,c.zone)
                else -> (d.webField(k) ?: JsonNull) == v
            }
            if (equal) continue
            val spellings = d.keys.filter { it.isWebField(k) }
            for (shadow in spellings.dropLast(1)) changes += JsonEdit.Remove(listOf(JsonStep.Field(shadow)))
            changes += JsonEdit.Set(listOf(JsonStep.Field(spellings.lastOrNull() ?: k)), v)
        }
        return listOf(RecordWrite.Edit(prior.key, changes))
    }

    fun rename(rows: List<RawRecord>, fileId: String, proposed: String?): FileRename {
        val all = scoped(rows)
        val key = id(fileId)
        val clean = DotNetText.trim(proposed.orEmpty())
        if (!AttachmentName.valid(clean)) return FileRename(false, emptyList())
        val row = all.firstOrNull { it.key.id == key } ?: return FileRename(false, emptyList())
        checkReadable(row)
        if (!row.live(c)) return FileRename(false, emptyList())
        if (row.data.text("name") == clean) return FileRename(true, emptyList())
        require(row.data.idAt("subjectId")?.let { it != EMPTY } == true && size(row.data) >= 0)
        return FileRename(true,listOf(edit(row,buildJsonObject { put("name",clean.toWireText()) },c)))
    }

    /** Renaming an existing order attachment changes only its name. Deleted or moved files never come back without bytes. */
    fun renameOnOrder(rows: List<RawRecord>, order: String, fileId: String, openedName: String, proposed: String,
                      answers: EditAnswers): FileRename =
        renameOnSubject(rows, FileSubject.Order, order, fileId, openedName, proposed, answers)

    fun renameOnSubject(rows: List<RawRecord>, type: FileSubject, subjectId: String, fileId: String,
                        openedName: String, proposed: String, answers: EditAnswers): FileRename {
        val all = scoped(rows)
        val clean = DotNetText.trim(proposed)
        require(AttachmentName.valid(clean))
        val current = forSubject(all, type, subjectId).firstOrNull { it.id == id(fileId) } ?: return FileRename(false, emptyList())
        fun field(name: String) = buildJsonObject { put("name", name) }
        val merged = EditShape().merge(field(openedName), field(clean), field(current.name), answers)
        val chosen = merged.getValue("name").jsonPrimitive.content
        // Taking the newer choice (or saving a second time) must not mark the record for upload.
        return if (chosen == current.name) FileRename(true, emptyList()) else rename(all, fileId, chosen)
    }

    fun delete(rows: List<RawRecord>, fileId: String): List<RecordWrite> {
        val all = scoped(rows)
        val key = id(fileId)
        val row = all.firstOrNull { it.key.id == key } ?: return emptyList()
        checkReadable(row)
        return if (row.live(c)) listOf(remove(row,c)) else emptyList()
    }
}
