package app.stikling.core.tags

import app.stikling.core.care.CareIntervalWrites
import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.model.displayNameOrder
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.displayName
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

data class UsedTag(val name: String, val plants: Int)
data class TagPlant(val id: String, val name: String)
data class TagsPage(val tags: List<UsedTag>, val activePlants: List<TagPlant>, val language: String,
    private val assignments: Map<String, List<String>>) {
    /** Compare only the plants and spellings a global rename would change. */
    fun renameTargets(name: String): List<String> = assignments[TagPageRules.identity(name)].orEmpty().sorted()

    val showSearch get() = activePlants.size > 10

    /** Selections survive changing or clearing the search box; it only limits what is shown. */
    fun matchingPlants(typed: String): List<TagPlant> {
        val query = DotNetText.trim(typed)
        if (query.isEmpty()) return activePlants
        val da = danish(language)
        val comparer = displayNameOrder(da)
        return activePlants.filter { containsName(it.name, query, comparer, da) }
    }
}

private fun danish(language: String) = language.substringBefore('-').equals("da", true)

// A comparison is allowed to match a contraction or a canonically equivalent spelling,
// not part of a combining sequence or half of the two-letter Danish å.
private fun containsName(name: String, query: String, order: Comparator<String>, da: Boolean): Boolean {
    // Ordinary names need no collation scans. Do not take this path for a Danish aa
    // contraction, accented text, soft/ignorable characters or a decomposed name.
    if (name.all { it.code in 32..126 } && query.all { it.code in 32..126 } &&
        (!da || !name.contains("aa", true) && !query.contains("aa", true)))
        return name.contains(query, ignoreCase = true)
    val s = composed(name)
    val part = composed(query)
    if (order.compare("", part) == 0) return true
    val cuts = mutableListOf(0)
    var i = 0
    while (i < s.length) {
        i += when {
            s[i].isHighSurrogate() && i+1 < s.length && s[i+1].isLowSurrogate() -> 2
            da && i+1 < s.length && (s.startsWith("Aa", i) || s.startsWith("aa", i) || s.startsWith("AA", i)) -> 2
            else -> 1
        }
        while (i < s.length && s[i].category in setOf(CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK,
                CharCategory.ENCLOSING_MARK)) i++
        cuts.add(i)
    }
    for (from in 0 until cuts.lastIndex) for (to in from+1..cuts.lastIndex) {
        if (order.compare(s.substring(cuts[from], cuts[to]), part) == 0) return true
    }
    return false
}

/** Public-page filters come from the caller's current metadata, not a local plant collection. */
object TagPageRules {
    fun clean(value: String?) = CareIntervalWrites.cleanTag(value)
    internal fun identity(value: String?) = clean(value)?.let(DotNetText::ignoreCaseKey)
    fun same(a: String?, b: String?): Boolean = identity(a)?.let { it == identity(b) } ?: false
    fun mayOpen(role: CollectionRole) = role == CollectionRole.Editor
    fun canAdd(busy: Boolean, typed: String, selectedIds: Set<String>) = !busy && selectedIds.isNotEmpty() && clean(typed) != null
    fun canRename(busy: Boolean, typed: String) = !busy && DotNetText.trim(typed).isNotEmpty()
    fun showPageWarning(tag: String, tagFilterValues: List<String>) = tagFilterValues.any { same(it, tag) }
    fun merges(from: String, to: String?, tags: List<UsedTag>) = tags.any { same(it.name, to) && !same(it.name, from) }
}

class TagsPageLoader(private val store: RecordStore, private val space: RecordSpace, private val zone: TimeZone) {
    suspend fun load(role: CollectionRole, language: String): TagsPage {
        require(TagPageRules.mayOpen(role)) { "role" }
        return read(store.list(space, RecordKinds.plants.name), zone, language)
    }

    companion object {
        /** The active list and counts come from the same snapshot. Gone plants still count for tags. */
        fun read(rows: List<RawRecord>, zone: TimeZone, language: String): TagsPage {
            val names = linkedMapOf<String, UsedTag>()
            val assignments = mutableMapOf<String, MutableList<String>>()
            val choices = mutableListOf<TagPlant>()
            for (row in rows) {
                val data = row.data
                require(row.key.kind == RecordKinds.plants.name)
                val tombstone = data.text("deletedAt")
                if (tombstone != null) {
                    requireNotNull(timestamp(tombstone, zone))
                    continue
                }
                val listed = data.webField("tags")
                // StoredJson reads a null collection as its empty default, not an unreadable plant.
                val tags = if (listed == null || listed == JsonNull) emptyList() else requireNotNull(listed as? JsonArray).map {
                    if (it == JsonNull) null else requireNotNull(it.string)
                }
                val seen = mutableSetOf<String>()
                for (raw in tags) {
                    val tag = TagPageRules.clean(raw) ?: continue
                    val k = DotNetText.ignoreCaseKey(tag)
                    assignments.getOrPut(k) { mutableListOf() }.add(row.key.id + tag)
                    if (seen.add(k)) names[k] = names[k]?.let { it.copy(plants = it.plants + 1) } ?: UsedTag(tag, 1)
                }
                val plantedWith = data.idAt("pottedWithPlantId")
                val elsewhere = if (data.webField("livesElsewhere") == null) false else requireNotNull(data.bool("livesElsewhere"))
                if (!activeStatus(data.webField("status")) || plantedWith != null || elsewhere) continue
                fun word(key: String) = data.text(key)?.let(DotNetText::trim)?.ifEmpty { null }
                val qual = data.webField("nameQualifier").string?.let { DotNetEnum.parse(it, NameQualifier.entries) }
                val plant = Plant(row.key.id, nickname = word("nickname"), genus = word("genus"), species = word("species"),
                    cultivar = word("cultivar"), nameQualifier = qual, nameNote = word("nameNote"))
                choices += TagPlant(row.key.id, plant.nickname ?: plant.displayName(language))
            }
            val order = displayNameOrder(danish(language))
            return TagsPage(names.values.sortedWith { a,b -> order.compare(a.name,b.name) },
                choices.sortedWith { a,b -> order.compare(a.name,b.name) }, language, assignments)
        }

        private val enumNumber = Regex("[+-]?[0-9]+")

        private fun activeStatus(value: JsonElement?): Boolean {
            if (value == null) return true
            val v = requireNotNull(value as? JsonPrimitive)
            val s = DotNetText.trim(v.content)
            // The web's strict enum converter accepts ASCII Int32 values, not other
            // Unicode digits that the JVM's integer parser may otherwise accept.
            if (enumNumber.matches(s)) return requireNotNull(s.toIntOrNull()) == 0
            require(v.isString)
            return requireNotNull(DotNetEnum.parse(s, PlantStatus.entries, ignoreCase = true)) == PlantStatus.Active
        }
    }
}
