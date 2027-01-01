package app.stikling.core.plantform

import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.model.displayNameOrder
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.webField
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import kotlinx.serialization.json.*

/** From the web's LineageOrigins; computed from the current collection, never saved on a descendant. */
class LineageNotes(
    plants: List<RawRecord>, propagations: List<RawRecord>, seedLots: List<RawRecord>, crosses: List<RawRecord>,
    private val language: String = "en",
) {
    private val plants = live(plants)
    private val propagations = live(propagations)
    private val lots = live(seedLots)
    private val crosses = live(crosses)

    /** The top fact distinguishes inherited locality alone from actually tracing back to a wild collection. */
    data class Fact(val wild: Boolean, val note: String?)
    data class Origin(val wild: Boolean = false, val carried: String? = null, val code: String? = null, val own: String? = null) {
        val fact: Fact? get() = when {
            wild -> Fact(true, own ?: carried)
            own == null && carried != null -> Fact(false, carried)
            else -> null
        }
    }

    /** Existing form API: only the nearest note on an ancestor, not the plant's own note. */
    fun carried(plantId: String): String? = plant(plantId).carried

    fun plant(id: String): Origin = plants[id]?.let { walk(it, crossOfPlant(it), setOf(id)).origin } ?: Origin()

    /** The batch is not a plant: even the same GUID in the two stores does not make a cycle. */
    fun propagation(id: String): Origin = propagations[id]?.let { walk(it, crossOfBatch(it), emptySet()).origin } ?: Origin()

    /** All statuses, including an old dead or sold plant, but never a deleted plant or one kept by someone else. */
    fun sharing(code: String): Set<String> {
        val key = codeKey(code) ?: return emptySet()
        val sides = mutableMapOf<String, Branch>()
        return plants.keys.filterTo(linkedSetOf()) { id ->
            val plant = plants.getValue(id)
            !plant.flag("livesElsewhere") && codeKey(walk(plant, crossOfPlant(plant), setOf(id), sides).origin.code) == key
        }
    }

    // A cached side must still be able to visit every ancestor it used. An excluded ancestor
    // must still be excluded, even when it was the seed parent on an otherwise acyclic pollen path.
    private data class Branch(
        val origin: Origin, val used: Set<String>, val excluded: Set<String>, val complete: Boolean = true,
    ) {
        fun fits(path: Set<String>) = path.none { it in used } && path.containsAll(excluded)
    }

    // Different paths can exclude different combinations of founders, defeating the side cache.
    // Limit uncached sides per root. Ordinary single-parent lines use no budget or recursion.
    private class Budget(var remaining: Int = 4096)

    /** A normal line is iterative. Each branch of a two-parent cross gets a separate visited path. */
    private fun walk(
        start: JsonObject, firstCross: JsonObject?, before: Set<String>,
        sides: MutableMap<String, Branch> = mutableMapOf(),
        budget: Budget = Budget(), depth: Int = 0,
    ): Branch {
        val seen = before.toMutableSet()
        val excluded = mutableSetOf<String>()
        fun blocked(id: String): Boolean {
            if (id in before) excluded.add(id)
            return id in seen
        }

        var record = start
        var cross = firstCross
        var wild = false
        var carried: String? = null
        val own = start.words("nameNote")?.let(DotNetText::trim)?.ifEmpty { null }
        var code = cleanNote(own)?.takeIf { codeKey(it) != null }
        while (!record.flag("parentIsGuess")) {
            val parentId = record.id("parentPlantId") ?: break
            val parent = plants[parentId] ?: break
            if (blocked(parentId)) break
            seen.add(parentId)
            if (cross != null && hasOtherPollenParent(cross, parentId)) {
                val pollenId = cross.id("pollenParentPlantId")
                val pollen = pollenId?.let(plants::get)
                if (pollenId != null && !blocked(pollenId) && pollen != null) {
                    // On exhaustion keep only evidence from the line before this cross. Propagate
                    // the cutoff so no caller caches a partial side or uses it to confirm a match.
                    fun incomplete() = Branch(Origin(wild, carried, code, own), emptySet(), emptySet(), complete = false)
                    fun side(id: String, plant: JsonObject, path: Set<String>): Branch? {
                        sides[id]?.takeIf { it.fits(path) }?.let { return it }
                        if (depth >= 128 || budget.remaining == 0) return null
                        budget.remaining--
                        val result = walk(plant, crossOfPlant(plant), path, sides, budget, depth + 1)
                        if (!result.complete) return null
                        sides[id] = result
                        return result
                    }

                    val seed = side(parentId, parent, seen) ?: return incomplete()
                    seed.excluded.filterTo(excluded) { it in before }
                    val seedWild = parent.isWild() || seed.origin.wild
                    val key = codeKey(seed.origin.code)
                    if ((wild || !seedWild) && (key == null || (carried != null && code != null))) {
                        seen.addAll(seed.used)
                        break
                    }

                    val pollenBranch = side(pollenId, pollen, seen + pollenId) ?: return incomplete()
                    pollenBranch.excluded.filterTo(excluded) { it in before }
                    seen.addAll(seed.used)
                    seen.addAll(pollenBranch.used)
                    seen.add(pollenId)
                    val seedSide = seed.origin
                    val pollenSide = pollenBranch.origin
                    if (key != null && key == codeKey(pollenSide.code)) {
                        carried = carried ?: seedSide.code
                        code = code ?: seedSide.code
                    }
                    wild = wild || seedWild && (pollen.isWild() || pollenSide.wild)
                }
                break
            }
            wild = wild || parent.isWild()
            val note = cleanNote(parent.words("nameNote"))
            carried = carried ?: note
            if (code == null && codeKey(note) != null) code = note
            record = parent
            cross = crossOfPlant(parent)
        }
        seen.removeAll(before)
        return Branch(Origin(wild, carried, code, own), seen, excluded)
    }

    private fun crossOfPlant(plant: JsonObject) =
        plant.id("fromPropagationId")?.let(propagations::get)?.let(::crossOfBatch)

    private fun crossOfBatch(propagation: JsonObject): JsonObject? =
        propagation.id("seedLotId")?.let(lots::get)?.id("crossId")?.let(crosses::get)

    private fun hasOtherPollenParent(cross: JsonObject, seedParentId: String): Boolean {
        val pollen = cross.id("pollenParentPlantId")
        val pod = cross.id("podParentPlantId")
        val podName = cross.words("podParentName")
        val isSelf = pod != null && pod == pollen || pod == null && pollen == null && !PlantRecordRules.blank(podName) &&
            sameName(podName, cross.words("pollenParentName"))
        return !isSelf && pollen != seedParentId && (pollen != null || !PlantRecordRules.blank(cross.words("pollenParentName")))
    }

    /** Cross.IsSelf compares typed names linguistically. The collector code's separate invariant key must not. */
    private fun sameName(a: String?, b: String?) = b != null && a != null &&
        displayNameOrder(language).compare(DotNetText.trim(a), DotNetText.trim(b)) == 0

    // Plant.Raised prefers the origin; a retained raisedAs from an earlier edit cannot make a cutting wild.
    private fun JsonObject.isWild(): Boolean {
        val origin = (webField("origin") as? JsonPrimitive)?.contentOrNull?.let {
            DotNetEnum.parse(it, PlantOriginName.entries, ignoreCase = true)
        }
        return origin != PlantOriginName.Propagated && origin != PlantOriginName.GrownFromSeed &&
            words("raisedAs")?.let { DotNetEnum.parse(it, RaisedName.entries) } == RaisedName.WildCollected
    }

    private fun JsonObject.flag(key: String) = (webField(key) as? JsonPrimitive)?.booleanOrNull == true
    private fun JsonObject.words(key: String) = (webField(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.id(key: String) = guid(words(key))

    private fun live(rows: List<RawRecord>) = buildMap {
        for (row in rows) {
            val data = row.data
            if (data.webField("deletedAt").let { it != null && it != JsonNull }) continue
            // A conflicting final spelling must not turn a physical row into a link to a different plant.
            if (data.id("id") == row.key.id && row.key.id !in this) put(row.key.id, data)
        }
    }

    companion object {
        suspend fun read(store: RecordStore, space: RecordSpace, language: String = "en") = LineageNotes(
            store.list(space, RecordKinds.plants.name), store.list(space, RecordKinds.propagations.name),
            store.list(space, RecordKinds.seedLots.name), store.list(space, RecordKinds.crosses.name), language,
        )

        private fun cleanNote(note: String?): String? = note?.let(DotNetText::trim)?.takeIf(String::isNotEmpty)?.let { text ->
            buildString {
                for (char in text) if (!DotNetText.isWhiteSpace(char)) append(char) else if (last() != ' ') append(' ')
            }
        }

        /** C# ToUpperInvariant is a simple uppercase mapping, not a linguistic comparison. */
        fun codeKey(note: String?): String? = cleanNote(note)?.takeIf { it.any(Char::isDigit) }?.let {
            DotNetText.ignoreCaseKey(it.replace('\u017F', 'S'))
        }
    }
}
