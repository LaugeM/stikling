package app.stikling.core.feeds

import app.stikling.core.edits.EditsDontFit
import app.stikling.core.storage.isWebField
import kotlinx.serialization.json.*

/** Only things someone can see or change take part in the form question. When a list is
 * actually edited, patch those fields onto rows from the latest record, never stale copies. */
internal class EditableCatalogueRows private constructor(
    private val page: FeedCatalogue, val array: String,
    private val identity: String, private val keys: Set<String>,
) {
    private fun known(row: JsonObject) = JsonObject(row.filterKeys(keys::contains))
    private fun rows(raw: JsonObject) = FeedScreenRules.initial(page, raw).screenRows(array)
    fun forComparison(raw: JsonObject): JsonObject {
        val fields = FeedScreenRules.initial(page, raw)
        return JsonObject(fields + (array to JsonArray(fields.screenRows(array).map(::known))))
    }

    /** A pre-origin draft gives no evidence that a renamed row is a new row. Only a
     * complete, one-to-one permutation of the original rows can be recovered. An apparent
     * append might actually be a rename plus a newly created row with the original name.
     * If no original ingredients existed, every ingredient is genuinely new. Otherwise
     * refuse an uncertain save rather than silently attach or discard metadata. */
    private fun legacyRecipeOrigins(before: List<JsonObject>, mine: List<JsonObject>): List<Int?> {
        if (before.isEmpty()) return List(mine.size) { null }
        val mapped = mine.map { row -> before.indices.singleOrNull { sameTyped(before[it], row) } }
        val retained = mapped.filterNotNull()
        val uniqueVisibleRows = before.all { row -> before.count { sameTyped(known(it), known(row)) } == 1 }
        if (!uniqueVisibleRows || mine.size != before.size || retained.sorted() != before.indices.toList())
            throw EditsDontFit(listOf("LegacyIngredientRows"))
        return mapped
    }

    fun restoreRows(opened: JsonObject, edited: JsonObject, latest: JsonObject, origins: List<Int?>?): JsonArray {
        val before = rows(opened)
        val beforeRaw = opened.screenRows(array)
        val mine = rows(edited)
        val now = rows(latest)
        val nowRaw = latest.screenRows(array)
        val typedRaw = edited.screenRows(array)
        val sameLayout = sameTyped(JsonArray(before.map(::known)), JsonArray(now.map(::known)))
        fun unique(items: List<JsonObject>, value: JsonElement?) =
            items.indices.singleOrNull { items[it][identity] == value }
        val recipeOrigins = if (page == FeedCatalogue.TreatmentRecipe)
            origins ?: legacyRecipeOrigins(before, mine) else emptyList()
        return JsonArray(mine.mapIndexed { i, row ->
            // Nutrients have stable enum identities: a new nutrient must never borrow metadata
            // from a removed one, even when both lists have the same size.
            val index = if (page == FeedCatalogue.Product) unique(now, row[identity]) else {
                val from = recipeOrigins.getOrNull(i)
                val old = from?.let(before::getOrNull)
                val match = when {
                    old == null -> null
                    sameLayout -> {
                        // Two rows can look identical but have different, newer extensions.
                        // There is no row ID to distinguish a remote reorder from an edit.
                        val peers = before.indices.filter { sameTyped(known(before[it]), known(old)) }
                        if (peers.size > 1 && peers.map { nowRaw[it].except(keys) }.distinct().size > 1 &&
                            peers.any { beforeRaw[it].except(keys) != nowRaw[it].except(keys) })
                            throw EditsDontFit(listOf("RowsChanged"))
                        from
                    }
                    unique(before, old[identity]) == from -> unique(now, old[identity])
                    else -> null
                }
                // Ingredient names need not be unique. Do not guess which row now owns a
                // future field if both devices changed the layout of otherwise identical rows.
                if (old != null && match == null && !sameLayout && now.any { it.except(keys).isNotEmpty() })
                    throw EditsDontFit(listOf("RowsChanged"))
                match
            }
            if (index == null) return@mapIndexed JsonObject(typedRaw[i].filterKeys { name -> keys.any { name.isWebField(it) } })
            val raw = nowRaw[index]
            // For a surviving row keep key spellings, quoted decimal precision and unknown
            // metadata as actually stored. A changed known value must update every web alias.
            val out = raw.toMutableMap()
            for ((key, value) in known(row)) {
                if (sameTyped(value, now[index][key])) continue
                val aliases = raw.keys.filter { it.isWebField(key) }
                for (alias in aliases.ifEmpty { listOf(key) }) out[alias] = value
            }
            JsonObject(out)
        })
    }

    companion object {
        private val products = EditableCatalogueRows(FeedCatalogue.Product, "nutrients", "nutrient",
            setOf("nutrient", "percent"))
        private val recipes = EditableCatalogueRows(FeedCatalogue.TreatmentRecipe, "ingredients", "name",
            setOf("name", "amount", "unit", "per", "perUnit"))
        fun forPage(page: FeedCatalogue): EditableCatalogueRows? = when (page) {
            FeedCatalogue.Product -> products
            FeedCatalogue.TreatmentRecipe -> recipes
            else -> null
        }
    }
}
