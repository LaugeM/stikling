package app.stikling.core.dictionary

import app.stikling.core.names.nameJson
import app.stikling.core.names.nameKey
import kotlinx.serialization.Serializable

@Serializable
internal data class GenusRegions(val name: String, val now: String? = null, val species: Map<String, String> = emptyMap())

@Serializable
internal data class RegionData(val genera: List<GenusRegions> = emptyList())

/** `PlantRegionBook`: where a species grows wild, as the level 3 codes Kew uses. */
class RegionBook internal constructor(data: RegionData) {
    private val byGenus = buildMap { for (genus in data.genera) nameKey(genus.name).let { if (it !in this) put(it, genus) } }

    /** The areas of one genus, by its species. An old genus name is followed one step to the genus it goes by now. */
    fun genus(name: String): GenusAreas {
        val asked = byGenus[nameKey(name)]
        val found = if (asked?.now.isNullOrEmpty()) asked else byGenus[nameKey(asked.now)]
        return GenusAreas(found?.species.orEmpty())
    }

    companion object {
        val Empty = RegionBook(RegionData())
        fun read(json: String) = RegionBook(nameJson.decodeFromString<RegionData>(json))
    }
}

/** The species of one genus are only laid out for looking up when its page asks, since the file has them all. */
class GenusAreas internal constructor(species: Map<String, String>) {
    private val codes = buildMap { for ((name, areas) in species) nameKey(name).let { if (it !in this) put(it, areas) } }

    /** A variety that isn't listed on its own gets the areas of its species. */
    fun of(species: String): List<String> {
        val key = nameKey(species)
        val found = codes[key] ?: variety.map { key.indexOf(it) }.filter { it > 0 }.minOrNull()?.let { codes[key.take(it)] }
        return found.orEmpty().split(' ').filter { it.isNotEmpty() }
    }

    private companion object {
        val variety = listOf(" var. ", " subsp. ", " var ", " subsp ")
    }
}
