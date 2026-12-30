package app.stikling.core.names

import kotlinx.serialization.Serializable

@Serializable
internal data class EverydayPlant(
    val genus: String, val species: String? = null, val cultivar: String? = null, val names: List<String> = emptyList(),
    val common: Boolean = false,
)

/** The names people call plants by in one language, as in the web's `everyday-names.da.json`. */
@Serializable
class EverydayNames internal constructor(
    internal val language: String, internal val plants: List<EverydayPlant> = emptyList(), val sources: List<NameSource> = emptyList(),
) {
    companion object {
        fun read(json: String) = nameJson.decodeFromString<EverydayNames>(json)
    }
}

/**
 * `EverydayNameBook`: the everyday name the app shows for a plant. English names fill in for plants without one in
 * [language].
 */
class EverydayNameBook(files: List<EverydayNames>, language: String) {
    private val shown = mutableMapOf<Triple<String, String, String>, String>()

    init {
        for (file in files.sortedBy { if (it.language == language) 0 else if (it.language == "en") 1 else 2 }) {
            for (plant in file.plants) {
                val entry = Triple(nameKey(plant.genus), nameKey(plant.species), nameKey(plant.cultivar))
                if (entry in shown) continue
                // A name that only repeats the botanical one says nothing new
                val botanical = setOf(entry.first, nameKey("${plant.genus} ${plant.species.orEmpty()}"))
                plant.names.firstOrNull { nameKey(it) !in botanical }?.let { shown[entry] = it }
            }
        }
    }

    /**
     * The name for a cultivar when it has one of its own, then for the species. The genus name is only used for a plant
     * with no species, since a Hoya nobody named isn't necessarily a wax plant.
     */
    fun of(genus: String?, species: String?, cultivar: String?): String? {
        val g = nameKey(genus)
        if (g.isEmpty()) return null
        val s = nameKey(species)
        val c = nameKey(cultivar)
        val own = if (c.isEmpty()) null else shown[Triple(g, s, c)] ?: shown[Triple(g, "", c)]
        return own ?: shown[Triple(g, s, "")]
    }
}
