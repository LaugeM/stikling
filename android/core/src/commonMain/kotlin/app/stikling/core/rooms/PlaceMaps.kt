package app.stikling.core.rooms

import app.stikling.core.model.inAnyCase
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * What a merge of two places does with their maps, as `RoomService.MergeAsync` does.
 * The surviving room or spot keeps its arrangement and its place on the map.
 */
internal object PlaceMaps {
    private val fields = setOf(
        "width", "depth", "height", "kind", "wall", "x", "y", "raised", "levels", "homeRow", "homeColumn", "homeTurn",
    )
    private val home = listOf("homeRow", "homeColumn", "homeTurn")

    /**
     * The map the place that stays should have after taking what it lacks from the other one, or null when its map
     * stays as it is. The place in the home is kept, else taken. A map that doesn't say how the place is laid out
     * gives way, and only adds what else is on it.
     */
    fun merged(destination: JsonObject?, intoIsSpot: Boolean, source: JsonObject?, fromIsSpot: Boolean): JsonObject? {
        // Imported maps may contain several spellings. Read known dimensions and placement as the
        // web does (last spelling wins), and do not treat an earlier spelling as an extension.
        val into = destination?.inAnyCase(fields)
        val from = source?.inAnyCase(fields)
        val placed = when {
            into != null && inHome(into) -> into
            from != null && inHome(from) -> from
            else -> null
        }?.let { map -> home.associateWith { map[it] ?: JsonNull } }

        var result: MutableMap<String, kotlinx.serialization.json.JsonElement>? = into?.let { LinkedHashMap(it) }
        var changed = false
        if (from != null && !arranged(into, intoIsSpot) && (into == null || arranged(from, fromIsSpot))) {
            val taken = LinkedHashMap(whole(from))
            for (field in listOf("height", "x", "y")) into?.get(field)?.takeIf { it !== JsonNull }?.let { taken[field] = it }
            into?.let { extras(it) }?.forEach { (key, value) -> taken[key] = value }
            result = taken
            changed = true
        } else {
            val added = from?.let { extras(it) }.orEmpty()
            if (added.isNotEmpty()) {
                val map = result ?: LinkedHashMap(whole(JsonObject(emptyMap())))
                result = map
                for ((key, value) in added) {
                    if (key !in map) {
                        map[key] = value
                        changed = true
                    }
                }
            }
        }

        if (placed != null) {
            val map = result ?: LinkedHashMap(whole(JsonObject(emptyMap())))
            result = map
            if (home.any { number(map[it]) != number(placed[it]) }) changed = true
            map.putAll(placed)
        }

        return if (changed) result?.let(::JsonObject) else null
    }

    private fun inHome(map: JsonObject) = number(map["homeRow"]) != null && number(map["homeColumn"]) != null

    private fun number(value: kotlinx.serialization.json.JsonElement?) =
        (value as? JsonPrimitive)?.takeIf { it !== JsonNull }?.doubleOrNull?.takeIf { it.isFinite() }

    private fun extras(map: JsonObject) = map.filterKeys { it !in fields }

    // Every field a map has, as Core writes one, with what a newer version added after them
    private fun whole(map: JsonObject) = JsonObject(fields.associateWith { map[it] ?: JsonNull } + extras(map))

    // RoomMap.IsArranged: somebody has set a size, or for a spot anything about what it is and where
    private fun arranged(map: JsonObject?, isSpot: Boolean): Boolean {
        if (map == null) return false
        fun set(field: String) = number(map[field]) != null
        if (set("width") || set("depth")) return true
        if (!isSpot) return false
        // Any populated kind or wall is deliberate, including names used by newer versions.
        // Decoding an unknown enum to null here would silently replace a surviving layout.
        return listOf("height", "x", "y", "raised", "levels").any(::set) ||
            listOf("kind", "wall").any { field -> map[field]?.let { it != JsonNull } == true }
    }
}
