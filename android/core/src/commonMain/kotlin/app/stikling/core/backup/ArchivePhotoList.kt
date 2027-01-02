package app.stikling.core.backup

import app.stikling.core.care.SubjectType
import app.stikling.core.model.DotNetEnum
import app.stikling.core.storage.webField
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.select
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

class ArchivePhotosUnreadable(cause: Throwable) : Exception("The photo archive list cannot be read", cause)

/** Count the whole list, like BackupAndStorage.CountPhotosAsync. A later unreadable
 * row cannot turn into a successful partial download just because a live row came first. */
class ArchivePhotoList(private val zone: TimeZone) {
    // Read the fields of the stored C# Photo, not the smaller on-screen projection. In particular,
    // a future numeric enum is readable; it is not an excuse to hide *all* the other photos.
    fun isLive(data: JsonObject): Boolean {
        fun optional(name: String) = data.webField(name)?.takeUnless { it === JsonNull }
        for (name in listOf("id", "subjectId")) data.webField(name)?.let { require(guid(it.string) != null) }
        for (name in listOf("createdBy", "receivedHistoryId")) optional(name)?.let { require(guid(it.string) != null) }
        for (name in listOf("createdAt", "updatedAt", "takenAt")) data.webField(name)?.let {
            require(timestamp(it.string, zone) != null)
        }
        optional("deletedAt")?.let { require(timestamp(it.string, zone) != null) }
        data.webField("subjectType")?.let {
            val value = (it as? JsonPrimitive)?.content ?: error("subjectType")
            require(value.trim().toIntOrNull() != null || DotNetEnum.parse(value, SubjectType.entries, ignoreCase = true) != null)
        }
        for (name in listOf("width", "height"))
            data.webField(name)?.let { require((it as? JsonPrimitive)?.takeUnless { number -> number.isString }?.content?.toIntOrNull() != null) }
        for (name in listOf("isReference", "hiddenFromPublicPage"))
            data.webField(name)?.let { require(it is JsonPrimitive && !it.isString && it.booleanOrNull != null) }
        optional("description")?.let { require(it is JsonPrimitive && it.isString) }
        optional("frame")?.let { frame ->
            require(frame is JsonObject)
            for (name in listOf("x", "y", "zoom"))
                frame.webField(name)?.let { require((it as? JsonPrimitive)?.takeUnless { number -> number.isString }?.content?.toDoubleOrNull()?.isFinite() == true) }
        }
        // The page reader follows the last field spelling, but also respects the
        // exact, valid sync stamp for the very same id (PageRecordDeletion.cs).
        // A stray date without a usable updatedAt/id isn't a second tombstone.
        if (optional("deletedAt") != null) return false
        val stamp = RecordStamp.read(data, zone) ?: return true
        return stamp.deletedAt == null || stamp.id != guid(data.webField("id").string)
    }

    /** Only the standalone photo ZIP uses this page-level view, never the ordinary backup. */
    internal fun rows(file: BackupFile): List<JsonObject> = try {
        file.records(BackupLists.photos).filter(::isLive)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw ArchivePhotosUnreadable(e)
    }

    suspend fun count(store: RecordStore, space: RecordSpace): Int {
        var count = 0
        store.select<Unit>(space, "photos") { if (isLive(it.data)) count++; null }
        return count
    }
}
