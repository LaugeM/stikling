package app.stikling.core.backup

import app.stikling.core.storage.isWebField
import app.stikling.core.storage.webField
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.sync.wireJson
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val EMPTY_ID = "00000000-0000-0000-0000-000000000000"

internal const val EARLIEST_TEXT = "0001-01-01T00:00:00+00:00"
internal val EARLIEST = Instant.parse(EARLIEST_TEXT)

/** Raised when the file was made by a newer version of the app, whose lists this one may not read. */
class BackupTooNewException(message: String) : Exception(message)

/** Raised when something isn't a Stikling backup, or a record in it can't be used. */
class BackupFormatException(message: String) : Exception(message)

/**
 * data.json inside a backup ZIP: every record as the app stores it, plus the fields that say what
 * the file is.
 *
 * Records keep their fields as they were read. For older PascalCase records the first capital is
 * adapted to the app's model spelling. The id and the dates are read in any casing. Nothing is
 * decoded into a typed model, so a field this version doesn't know survives a read and a write, and
 * a file written here holds what a newer version wrote. A top level property the format doesn't
 * name is kept in [unknown] for the same reason.
 */
class BackupFile(
    val version: Int = CurrentVersion,
    val app: String = AppName,
    val exportedAt: Instant,
    val lists: Map<String, List<JsonObject>>,
    val unknown: Map<String, JsonElement> = emptyMap(),
) {
    /** The records of one list, in the order the file holds them. Empty when the file left the list out. */
    fun records(list: BackupList): List<JsonObject> = records(list.property)

    /** The records of the list with this name in the file. Empty when the file left it out. */
    fun records(property: String): List<JsonObject> = lists[property].orEmpty()

    /**
     * The newest copy of each record in the list, by id, in the order the ids first appear. Of two
     * copies with the same updatedAt the first is kept. This is the copy a restore merges, so it is
     * also the one whose images and bytes a restore puts back. Throws [BackupFormatException] for a
     * record [read] would refuse.
     */
    fun newest(list: BackupList, zone: TimeZone): List<JsonObject> {
        val newest = LinkedHashMap<String, Pair<Instant, JsonObject>>()
        for (record in records(list)) {
            val stamp = backupStamp(record, zone)
            val earlier = newest[stamp.id]?.first
            if (earlier == null || stamp.updatedAt > earlier) newest[stamp.id] = stamp.updatedAt to record
        }
        return newest.values.map { it.second }
    }

    /**
     * The file's text. The properties go in the order the format writes them, and a property the
     * format doesn't name keeps its place at the end.
     */
    fun json(): String = buildJsonObject {
        put("version", version)
        put("app", app)
        put("exportedAt", RecordStamp.text(exportedAt))
        for (list in BackupLists.all) put(list.property, JsonArray(records(list)))
        for ((name, value) in unknown) put(name, value)
    }.toString()

    companion object {
        /** Raised when the format changes in a way older versions can't read. */
        const val CurrentVersion: Int = 1

        /** Written so a stray data.json can be recognised as Stikling's. */
        const val AppName: String = "Stikling"

        /**
         * Reads the file's text, or throws [BackupTooNewException] when a newer version wrote it and
         * [BackupFormatException] when it isn't a backup this version can restore.
         *
         * [zone] reads a date or a timestamp without an offset, as the web app does in the time zone
         * of the device. Every record's id and the two dates a restore compares are checked here, so
         * a restore doesn't find out halfway through.
         */
        fun read(text: String, zone: TimeZone): BackupFile {
            val parsed = try {
                wireJson.parseToJsonElement(text.removePrefix("\uFEFF"))
            } catch (_: IllegalArgumentException) {
                throw BackupFormatException("The file is not valid JSON.")
            }
            val root = parsed as? JsonObject
                ?: throw BackupFormatException("The file is not valid JSON.")

            val app = when (val element = root.webField("app")) {
                null -> AppName
                else -> element.string
                    ?: throw BackupFormatException("This doesn't look like a Stikling backup.")
            }
            if (app != AppName) throw BackupFormatException("This doesn't look like a Stikling backup.")

            val version = when (val element = root.webField("version")) {
                null -> CurrentVersion
                else -> {
                    val value = (element as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()
                        ?: throw BackupFormatException("This doesn't look like a Stikling backup: the version is not a number.")
                    if (value < 1) {
                        throw BackupFormatException("This doesn't look like a Stikling backup: the version is missing.")
                    }
                    if (value > CurrentVersion) {
                        throw BackupTooNewException(
                            "This backup was made with a newer version of Stikling. Update the app and try again.",
                        )
                    }
                    value
                }
            }

            val exportedAt = when (val element = root.webField("exportedAt")) {
                null -> EARLIEST
                else -> timestamp(element.string, zone)
                    ?: throw BackupFormatException("This doesn't look like a Stikling backup: the export date is not a date.")
            }

            val lists = LinkedHashMap<String, List<JsonObject>>()
            for (list in BackupLists.all) {
                val element = root.webField(list.property) ?: continue
                if (element is JsonNull) throw BackupFormatException("The backup is missing one of its lists.")
                val array = element as? JsonArray
                    ?: throw BackupFormatException("One of the backup's lists is not a list.")
                lists[list.property] = array.map { entry ->
                    val record = entry as? JsonObject
                        ?: throw BackupFormatException("A record in the backup is not an object.")
                    val stored = record.withStorageStampNames()
                    // Both real writers use "id". Their other keys, including extension-data names
                    // with a capital first letter, must go back byte-for-byte as names. Older .NET
                    // exports with PascalCase model properties are still read by the compatibility path.
                    (if ("id" in record) stored else stored.withSmallFirstLetters()).also { backupStamp(it, zone) }
                }
            }

            val headers = setOf("version", "app", "exportedAt")
            val unknown = root.filterKeys { name ->
                headers.none { it.isWebField(name) } &&
                    BackupLists.all.none { it.property.isWebField(name) }
            }

            return BackupFile(version, app, exportedAt, lists, unknown)
        }
    }
}

// The store, sync and media look these names up exactly as written.
private val storageStampNames = listOf("id", "createdAt", "updatedAt", "deletedAt")

private fun JsonObject.withStorageStampNames(): JsonObject {
    fun canonical(name: String) = storageStampNames.firstOrNull { it.isWebField(name) } ?: name
    if (keys.none { it != canonical(it) }) return this
    return buildJsonObject {
        for ((name, value) in this@withStorageStampNames) put(canonical(name), value)
    }
}

/**
 * The fields that hold an object, or a list of them, with field names of its own. What any other
 * field holds is left as it is, since it can be keyed by data, as goodMonths and ownFields are, or
 * be from a newer version.
 */
private val fieldsWithNames = setOf(
    "args", "attention", "attentionLater", "doses", "edits", "frame", "ingredients", "items", "lines", "map",
    "mentions", "notLogged", "nutrients", "planSteps", "products", "steps",
)

/**
 * The web reads a field in any casing, and the app the spelling the web writes. A .NET serializer
 * without the web's settings writes the same names with a first capital. With both spellings in one
 * object, both stay as they are.
 */
private fun JsonObject.withSmallFirstLetters(): JsonObject = JsonObject(
    entries.associate { (name, value) ->
        val small = name.replaceFirstChar { if (it in 'A'..'Z') it.lowercaseChar() else it }
        (if (small in this) name else small) to if (small in fieldsWithNames) value.withSmallFirstLetters() else value
    },
)

private fun JsonElement.withSmallFirstLetters(): JsonElement = when (this) {
    is JsonObject -> withSmallFirstLetters()
    is JsonArray -> JsonArray(map { it.withSmallFirstLetters() })
    else -> this
}

/**
 * The id and the two dates a restore compares, read from a record as the file holds it.
 *
 * Throws [BackupFormatException] for an id that isn't a GUID and a date that isn't one, since a
 * record like that can't be merged. A record without an updatedAt is stamped with the earliest
 * date, which is the default an empty date reads as.
 */
internal fun backupStamp(record: JsonObject, zone: TimeZone): RecordStamp {
    val id = guid(record["id"].string)?.takeIf { it != EMPTY_ID }
        ?: throw BackupFormatException("The backup holds a record without an id.")

    val updated = record["updatedAt"]
    val updatedAt = if (updated == null) {
        EARLIEST
    } else {
        timestamp(updated.string, zone)
            ?: throw BackupFormatException("The backup holds a record whose updatedAt is not a date.")
    }

    val deleted = record["deletedAt"]
    val deletedAt = if (deleted == null || deleted is JsonNull) {
        null
    } else {
        timestamp(deleted.string, zone)
            ?: throw BackupFormatException("The backup holds a record whose deletedAt is not a date.")
    }

    return RecordStamp(id, updatedAt, deletedAt)
}
