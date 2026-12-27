package app.stikling.core.plantform

import app.stikling.core.model.DotNetText
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.guid
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * The locality or code a plant has from its parents: `LineageOrigins.For(...).CarriedNote`. It is worked out from the
 * records each time, and the plant's own note is never the answer. A record that was deleted is left out.
 */
class LineageNotes(plants: List<RawRecord>, propagations: List<RawRecord>, seedLots: List<RawRecord>, crosses: List<RawRecord>) {
    private val plants = live(plants)
    private val propagations = live(propagations)
    private val lots = live(seedLots)
    private val crosses = live(crosses)

    private class Origin(val carried: String?, val code: String?)

    /** The nearest note written on an ancestor of the plant, or null. */
    fun carried(plantId: String): String? {
        val plant = plants[plantId] ?: return null
        return walk(plantId, plant, setOf(plantId)).carried
    }

    /** Stops at a guessed parent, one that is gone, a circle, and a cross of two plants that don't share one code. */
    private fun walk(id: String, start: JsonObject, before: Set<String>): Origin {
        val seen = (before + id).toMutableSet()
        var record = start
        var carried: String? = null
        var code = note(start).takeIf { codeKey(it) != null }
        while (true) {
            if ((record.webField("parentIsGuess") as? JsonPrimitive)?.booleanOrNull == true) break
            val parentId = record.id("parentPlantId") ?: break
            val parent = plants[parentId] ?: break
            if (!seen.add(parentId)) break
            val cross = cross(record)
            if (cross != null && hasOtherPollenParent(cross, parentId)) {
                val pollenId = cross.id("pollenParentPlantId")?.takeIf { it !in seen }
                val pollen = pollenId?.let(plants::get)
                if (pollen != null) {
                    val seedSide = walk(parentId, parent, seen).code
                    val key = codeKey(seedSide)
                    if (key != null && key == codeKey(walk(pollenId, pollen, seen).code)) {
                        carried = carried ?: seedSide
                        code = code ?: seedSide
                    }
                }
                break
            }
            val note = note(parent)
            carried = carried ?: note
            if (code == null && codeKey(note) != null) code = note
            record = parent
        }
        return Origin(carried, code)
    }

    /** The cross a plant grew from, through the propagation it was potted up from and the seeds that were sown. */
    private fun cross(plant: JsonObject): JsonObject? {
        val propagation = plant.id("fromPropagationId")?.let(propagations::get) ?: return null
        val lot = propagation.id("seedLotId")?.let(lots::get) ?: return null
        return lot.id("crossId")?.let(crosses::get)
    }

    private fun hasOtherPollenParent(cross: JsonObject, seedParentId: String): Boolean {
        val pollen = cross.id("pollenParentPlantId")
        val pod = cross.id("podParentPlantId")
        val podName = cross.words("podParentName")
        // `Cross.IsSelf`: the same plant on both sides, or the same name when no plant was picked
        val isSelf = pod != null && pod == pollen || pod == null && pollen == null && !PlantRecordRules.blank(podName) &&
            sameName(podName, cross.words("pollenParentName"))
        if (isSelf) return false
        return pollen != seedParentId && (pollen != null || !PlantRecordRules.blank(cross.words("pollenParentName")))
    }

    private fun sameName(a: String?, b: String?) = b != null && a != null &&
        DotNetText.ignoreCaseKey(DotNetText.trim(a)) == DotNetText.ignoreCaseKey(DotNetText.trim(b))

    private fun note(plant: JsonObject) = plant.words("nameNote")?.takeUnless(PlantRecordRules::blank)?.let { text ->
        buildString {
            for (char in DotNetText.trim(text)) if (!DotNetText.isWhiteSpace(char)) append(char) else if (last() != ' ') append(' ')
        }
    }

    /** A locality with no digit isn't a code. */
    private fun codeKey(note: String?) = note?.takeIf { it.any(Char::isDigit) }?.let(DotNetText::ignoreCaseKey)

    private fun JsonObject.words(key: String) = (webField(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.id(key: String) = guid(words(key))

    private fun live(rows: List<RawRecord>) = rows.filterNot { row -> row.data.webField("deletedAt").let { it != null && it != JsonNull } }.associate { it.key.id to it.data }
}
