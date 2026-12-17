package app.stikling.storage.backup

import app.stikling.core.sync.ImageFormat
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The names of the entries in a backup ZIP, the same ones the web app writes (BackupZip.cs). */

internal const val DATA_ENTRY = "data.json"

internal fun photoEntry(id: String, thumbnail: Boolean, format: ImageFormat): String =
    "photos/$id${if (thumbnail) "-small" else ""}.${format.extension}"

internal fun fileEntry(id: String, format: ImageFormat): String = "files/$id.${format.extension}"

/** A record's id in the form the media store and the entry names use. The record has already been checked. */
internal val JsonObject.mediaId: String get() = (getValue("id") as JsonPrimitive).content.lowercase()

internal val JsonObject.isDeleted: Boolean get() = this["deletedAt"].let { it != null && it !is JsonNull }
