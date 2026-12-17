package app.stikling.core.sync

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.decodeStructure
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

@Serializable
enum class CollectionRole { Viewer, Helper, Editor }

/** Device preflight for a pending change. The server still checks permissions on every upload. */
object HelperSync {
    val kinds = listOf("careLogs", "propagationCareLogs", "photos", "timeline")

    // These are wire values, not display text.
    fun isHelperReason(reason: String?): Boolean =
        reason == "A helper can't change this kind of record." || reason == "Only the person who added it can change it."

    fun maySend(kind: String, raw: String, personId: String, role: CollectionRole): Boolean {
        if (role == CollectionRole.Editor) return true
        if (role != CollectionRole.Helper || kind !in kinds) return false
        val person = guid(personId) ?: return false
        val fields = try {
            wireJson.decodeFromString(HelperFields, raw)
        } catch (_: IllegalArgumentException) {
            return false
        }
        if (guid(fields.creator) != person) return false
        if (kind != "timeline") return true
        if (fields.kindCount > 1) return false
        return fields.kind.string == "Note" || (fields.kind == null && fields.deleted)
    }

    private class Fields {
        var creator: String? = null
        var kind: JsonElement? = null
        var kindCount = 0
        var deleted = false
    }

    // Count top-level kind fields before a JsonObject collapses duplicate names.
    private object HelperFields : DeserializationStrategy<Fields> {
        override val descriptor = MapSerializer(String.serializer(), JsonElement.serializer()).descriptor

        override fun deserialize(decoder: Decoder): Fields = decoder.decodeStructure(descriptor) {
            val fields = Fields()
            while (true) {
                val key = decodeElementIndex(descriptor)
                if (key == CompositeDecoder.DECODE_DONE) break
                val name = decodeStringElement(descriptor, key)
                val index = decodeElementIndex(descriptor)
                require(index == key + 1)
                val value = decodeSerializableElement(descriptor, index, JsonElement.serializer())
                if (name.equals("kind", ignoreCase = true) && name.all { it.code < 128 }) fields.kindCount++
                when (name) {
                    "createdBy" -> fields.creator = value.string
                    "kind" -> fields.kind = value
                    "deletedAt" -> fields.deleted = value !== JsonNull
                }
            }
            fields
        }
    }
}
