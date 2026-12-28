package app.stikling.core.moving

import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.plantform.formStamp
import app.stikling.core.storage.*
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

data class FileRename(val renamed: Boolean, val writes: List<RecordWrite>)

/** Plans writes to attachment metadata only. File bytes do not enter these actions. */
class FileMetadataWrites(private val c: WriteContext, private val role: CollectionRole) {
    private fun scoped(rows: List<RawRecord>): List<RawRecord> {
        authorize(c, role, "files")
        return rows.scoped(c, "files")
    }

    /** Reading a file does not require the right to edit it. */
    fun forOrder(rows: List<RawRecord>, order: String): List<OrderFile> =
        rows.scoped(c, "files").filter {
            it.live(c) && it.data.idAt("subjectId") == id(order) && subject(it.data) == FileSubject.Order.ordinal
        }.sortedByDescending { it.data.instant("addedAt", c) }.map {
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
        val clean = if (trimmed.isEmpty()) "File" else if (trimmed.length <= 200) trimmed
            else trimmed.take(200).dropLastWhile(DotNetText::isWhiteSpace)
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
        if (clean.length !in 1..200) return FileRename(false, emptyList())
        val row = all.firstOrNull { it.key.id == key } ?: return FileRename(false, emptyList())
        checkReadable(row)
        if (!row.live(c)) return FileRename(false, emptyList())
        if (row.data.text("name") == clean) return FileRename(true, emptyList())
        require(row.data.idAt("subjectId")?.let { it != EMPTY } == true && size(row.data) >= 0)
        return FileRename(true,listOf(edit(row,buildJsonObject { put("name",clean.toWireText()) },c)))
    }

    fun delete(rows: List<RawRecord>, fileId: String): List<RecordWrite> {
        val all = scoped(rows)
        val key = id(fileId)
        val row = all.firstOrNull { it.key.id == key } ?: return emptyList()
        checkReadable(row)
        return if (row.live(c)) listOf(remove(row,c)) else emptyList()
    }
}
