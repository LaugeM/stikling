package app.stikling.core.problems

import app.stikling.core.model.Plant
import app.stikling.core.model.SearchText

/** PlantPickSearch in Core: words may match different parts of the plant, place and tags. */
class CasePlantSearch(query: String) {
    private val words = SearchText.words(query)

    fun matches(plant: Plant, displayName: String, place: String?): Boolean {
        if (words.isEmpty()) return true
        val parts = listOfNotNull(displayName, plant.nickname, plant.genus, plant.species, plant.cultivar, place) + plant.tags
        val haystack = SearchText.fold(parts.joinToString(" "))
        return words.all { it in haystack }
    }
}
