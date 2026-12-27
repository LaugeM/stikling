package app.stikling.core.backup

import app.stikling.core.model.DotNetEnum
import app.stikling.core.moving.FileSubject
import app.stikling.core.care.SubjectType
import app.stikling.core.storage.isDeletedToAll
import app.stikling.core.storage.webField
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private const val PLANT = "Plant"
private const val PROPAGATION = "Propagation"

/** What one ZIP file of a backup holds besides data.json, which every part has whole. */
data class BackupPart(
    /** From 1. */
    val number: Int,
    val plantIds: Set<String>,
    val propagationIds: Set<String>,
    val photoIds: Set<String>,
    val fileIds: Set<String>,
)

/** How a backup is split into ZIP files. A collection that fits has one part. */
data class BackupPlan(val parts: List<BackupPart>) {
    val count: Int get() = parts.size

    /** The number of the part that holds the plant or propagation, or null when none does. */
    fun partOf(recordId: String): Int? =
        parts.firstOrNull { recordId in it.plantIds || recordId in it.propagationIds }?.number
}

/**
 * Splits a backup into parts when its images would be too much to build in one go.
 *
 * Each part is a whole backup of its own: it has all of data.json, and the images of the plants and
 * cuttings it holds, so a photo is always in the same part as the record it belongs to.
 */
object BackupParts {
    /**
     * The most image data in one part, 300 MB. The ZIP is built in memory, which can grow to twice
     * its size while it fills and is then copied again, so the peak on a phone is several times the
     * part. A larger collection is saved as several files instead of running out of memory.
     */
    const val MaxPartBytes: Long = 300_000_000

    /**
     * A guess at how big a photo's two images are, from its pixels, since the real size is only
     * known by reading it. It leans high, so a part ends up under the limit.
     */
    fun estimatedBytes(photo: JsonObject): Long =
        maxOf(number(photo, "width"), 0).toLong() * maxOf(number(photo, "height"), 0).toLong() / 3 + 40_000

    /**
     * Walks the plants in the order the file holds them, then the cuttings, then whatever else has
     * images (pots, wishes, places, attached files of orders), and starts a new part when the next
     * record's images would pass [maxBytes]. A record's images are never divided, so one that is
     * larger than the limit has a part to itself.
     */
    fun plan(
        file: BackupFile,
        maxBytes: Long = MaxPartBytes,
        sizeOf: (JsonObject) -> Long = { estimatedBytes(it) },
    ): BackupPlan {
        val photos = file.records(BackupLists.photos).filter { !it.isDeletedToAll() }
        val files = file.records(BackupLists.files).filter { !it.isDeletedToAll() }
        val photosBySubject = photos.groupBy { subjectKey(it, SubjectType.entries) }
        val filesBySubject = files.groupBy { subjectKey(it, FileSubject.entries) }
        val usedPhotos = mutableSetOf<String>()
        val usedFiles = mutableSetOf<String>()

        fun take(subject: String, id: String): PartItem {
            val key = subject to id
            val item = PartItem()
            for (photo in photosBySubject[key].orEmpty()) {
                val photoId = recordId(photo, null) ?: continue
                item.photos += photoId
                item.bytes += sizeOf(photo)
                usedPhotos += photoId
            }
            for (file in filesBySubject[key].orEmpty()) {
                val fileId = recordId(file, null) ?: continue
                item.files += fileId
                item.bytes += fileBytes(file)
                usedFiles += fileId
            }
            return item
        }

        val items = mutableListOf<PartItem>()
        for (plant in file.records(BackupLists.plants).filter { !it.isDeletedToAll() }) {
            val id = recordId(plant, null) ?: continue
            val item = take(PLANT, id)
            item.plants += id
            items += item
        }
        for (cutting in file.records(BackupLists.propagations).filter { !it.isDeletedToAll() }) {
            val id = recordId(cutting, null) ?: continue
            val item = take(PROPAGATION, id)
            item.propagations += id
            items += item
        }

        // Group the original lists again so a used or invalid id cannot set the order of the leftovers.
        for (group in groups(photos, usedPhotos, SubjectType.entries)) {
            val item = PartItem()
            for (photo in group) {
                val photoId = recordId(photo, null) ?: continue
                item.photos += photoId
                item.bytes += sizeOf(photo)
                usedPhotos += photoId
            }
            items += item
        }
        for (group in groups(files, usedFiles, FileSubject.entries)) {
            val item = PartItem()
            for (file in group) {
                val fileId = recordId(file, null) ?: continue
                item.files += fileId
                item.bytes += fileBytes(file)
                usedFiles += fileId
            }
            items += item
        }

        val parts = mutableListOf<BackupPart>()
        var current = PartItem()
        fun close() {
            parts += current.toPart(parts.size + 1)
            current = PartItem()
        }

        for (item in items) {
            if (!current.isEmpty && current.bytes + item.bytes > maxBytes) close()
            current.add(item)
        }
        close()
        return BackupPlan(parts)
    }

    /** "stikling-backup-2026-11-22-part-1-of-3.zip", or without the part for a backup of one file. */
    fun fileName(prefix: String, day: LocalDate, part: Int, of: Int, small: Boolean = false): String {
        val name = "$prefix${if (small) "-small" else ""}-$day"
        return if (of > 1) "$name-part-$part-of-$of.zip" else "$name.zip"
    }

    private fun <T : Enum<T>> subjectKey(record: JsonObject, types: List<T>) =
        subjectOf(record, types) to (recordId(record, "subjectId") ?: "")

    /** The records left over, one group per subject, in the order their subjects first appear. */
    private fun <T : Enum<T>> groups(records: List<JsonObject>, used: Set<String>, types: List<T>): List<List<JsonObject>> {
        val grouped = LinkedHashMap<Pair<String, String>, MutableList<JsonObject>>()
        for (record in records) {
            val id = recordId(record, null) ?: continue
            if (id in used) continue
            val key = subjectKey(record, types)
            grouped.getOrPut(key) { mutableListOf() } += record
        }
        return grouped.values.toList()
    }
}

/** One record's images and files while the parts are worked out, and how much they come to. */
private class PartItem {
    val plants = mutableListOf<String>()
    val propagations = mutableListOf<String>()
    val photos = mutableListOf<String>()
    val files = mutableListOf<String>()
    var bytes = 0L

    val isEmpty: Boolean
        get() = plants.isEmpty() && propagations.isEmpty() && photos.isEmpty() && files.isEmpty()

    fun add(other: PartItem) {
        plants += other.plants
        propagations += other.propagations
        photos += other.photos
        files += other.files
        bytes += other.bytes
    }

    fun toPart(number: Int) = BackupPart(number, plants.toSet(), propagations.toSet(), photos.toSet(), files.toSet())
}

/** The record's own id, or the id of what it belongs to, in the form a key holds it. */
private fun recordId(record: JsonObject, field: String?): String? =
    guid(record.webField(field ?: "id").string)

/**
 * What a photo or file belongs to. A record without one is a plant, which is what an empty enum
 * of that kind reads as.
 */
private fun <T : Enum<T>> subjectOf(record: JsonObject, types: List<T>): String {
    val token = record.webField("subjectType") as? JsonPrimitive ?: return PLANT
    return DotNetEnum.parse(token.content, types, ignoreCase = true)?.name ?: token.content
}

// The web reads a number written as text too. A photo's sides are 32-bit and a file's size is 64-bit.
private fun number(record: JsonObject, name: String): Int =
    (record.webField(name) as? JsonPrimitive)?.content?.toIntOrNull() ?: 0

private fun fileBytes(record: JsonObject): Long =
    (record.webField("size") as? JsonPrimitive)?.content?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
