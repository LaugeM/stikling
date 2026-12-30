package app.stikling.core.dictionary

import app.stikling.core.names.nameKey

/** The groups the dictionary is browsed by, in the order they are shown. */
enum class DictionaryGroup { Aroids, PrayerPlants, Begonias, Carnivorous, Cacti, Succulents, Orchids, Bromeliads, Other }

/** `DictionaryGroups`: a genus is looked up by its own name first, since a few aren't in the group of their family. */
object DictionaryGroups {
    private val byGenus = keys(
        DictionaryGroup.Carnivorous to listOf("Pinguicula", "Utricularia", "Genlisea", "Cephalotus", "Drosophyllum", "Byblis",
            "Roridula", "Darlingtonia", "Heliamphora", "Sarracenia", "Dionaea", "Drosera", "Aldrovanda", "Nepenthes", "Triphyophyllum"),
        DictionaryGroup.Succulents to listOf("Aloe", "Aloiampelos", "Aristaloe", "Gonialoe", "Kumara", "Haworthia", "Haworthiopsis",
            "Tulista", "Gasteria", "Astroloba"),
    )
    private val byFamily = keys(
        DictionaryGroup.Aroids to listOf("Araceae"),
        DictionaryGroup.PrayerPlants to listOf("Marantaceae"),
        DictionaryGroup.Begonias to listOf("Begoniaceae"),
        DictionaryGroup.Carnivorous to listOf("Nepenthaceae", "Droseraceae", "Sarraceniaceae", "Lentibulariaceae", "Cephalotaceae",
            "Drosophyllaceae", "Byblidaceae", "Roridulaceae"),
        DictionaryGroup.Cacti to listOf("Cactaceae"),
        DictionaryGroup.Succulents to listOf("Crassulaceae", "Aizoaceae"),
        DictionaryGroup.Orchids to listOf("Orchidaceae"),
        DictionaryGroup.Bromeliads to listOf("Bromeliaceae"),
    )

    fun of(genus: String?, family: String?): DictionaryGroup =
        byGenus[nameKey(genus)] ?: byFamily[nameKey(family)] ?: DictionaryGroup.Other

    private fun keys(vararg groups: Pair<DictionaryGroup, List<String>>) =
        groups.flatMap { (group, names) -> names.map { nameKey(it) to group } }.toMap()
}
