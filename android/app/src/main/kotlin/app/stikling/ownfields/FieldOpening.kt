package app.stikling.ownfields

import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.webField
import kotlinx.serialization.json.JsonPrimitive

/** Captured from the clicked list row, before the sheet or a newer catalog can be drawn. */
internal data class FieldOpening(
    val token: String, val id: String?, val source: RawRecord?, val witness: String,
) {
    val name: String get() = (source?.data?.webField("name") as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

    fun renamed(record: RawRecord): FieldOpening {
        require(record.key.id == id && record.key == source?.key)
        return copy(source = record)
    }

    /** Persist only a reference for a long source via the caller's SheetCopy. */
    fun saved(owner: String, keep: (String, String) -> String?): ArrayList<String> = arrayListOf(
        owner, token, id.orEmpty(), witness, source?.let { keep(token, it.json) }.orEmpty(),
    )

    companion object {
        fun restore(saved: List<String>, owner: String, space: RecordSpace, read: (String, String) -> String?): FieldOpening? {
            if (saved.size != 5 || saved[0] != owner) return null
            val token = saved[1]
            val id = saved[2].ifEmpty { null }
            val source = if (id == null) null else runCatching {
                val json = read(token, saved[4]) ?: return@runCatching null
                RawRecord.read(space, "ownFields", json).takeIf { it.key.id == id }
            }.getOrNull()
            // If storage was full or the saved source is missing, keep the target id. Never
            // substitute a freshly synced record, or turn the edit into an Add.
            return FieldOpening(token, id, source, saved[3])
        }
    }
}
