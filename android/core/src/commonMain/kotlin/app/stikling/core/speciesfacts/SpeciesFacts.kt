package app.stikling.core.speciesfacts

import app.stikling.core.names.PlantDictionary
import app.stikling.core.names.PlantNames
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The only two pieces of the plant's name that can be sent to the public endpoint. */
class FactName private constructor(val genus: String, val species: String?) {
    val title: String get() = listOfNotNull(genus, species).joinToString(" ")

    companion object {
        // PlantFactNames.IsValid: a .NET char (UTF-16), not a whole code point or a Unicode digit.
        private fun valid(name: String?) = !name.isNullOrBlank() && name.length <= 60 &&
            name.all { it.isLetter() || it == '-' || it == ' ' || it == '×' }

        fun of(book: PlantDictionary, genus: String?, species: String?, qualifier: String? = null): FactName? {
            if (genus.isNullOrBlank()) return null
            val known = PlantNames.speciesToLookUp(species, qualifier)?.trim()?.ifEmpty { null }
            val (g, s) = book.current(genus.trim(), known)
            return if (g != null && valid(g)) FactName(g, s?.takeIf(::valid)) else null
        }
    }
}

/** Plain text and its credits from GET /plant-facts. Deliberately no fields for care advice. */
@Serializable data class SpeciesFacts(val summary: FactSummary? = null, val facts: TrefleDetails? = null) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

        fun read(body: String): SpeciesFacts {
            val result = json.decodeFromString<SpeciesFacts>(body)
            val s = result.summary?.takeIf { it.text.isNotBlank() && it.language in setOf("en", "da") }
            val t = result.facts?.let { raw ->
                raw.copy(maxHeightCm = raw.maxHeightCm?.takeIf { it in 0..100_000 },
                    bloomMonths = raw.bloomMonths.filter { it in 1..12 }.distinct().sorted(),
                    growthHabit = raw.growthHabit?.takeIf { it in habits },
                    sources = raw.sources.filter { it.name.isNotBlank() }.distinct())
            }?.takeIf { it.maxHeightCm != null || it.bloomMonths.isNotEmpty() || it.growthHabit != null }
            return SpeciesFacts(s, t)
        }

        private val habits = setOf("Tree", "Shrub", "Subshrub", "Vine", "Forb/herb")
    }
}

@Serializable data class FactSummary(val text: String, val language: String, val pageUrl: String)
@Serializable data class TrefleDetails(val maxHeightCm: Int? = null, val bloomMonths: List<Int> = emptyList(),
    val growthHabit: String? = null, val sources: List<FactSource> = emptyList())
@Serializable data class FactSource(val name: String, val url: String? = null)
