package app.stikling.core.guides

import app.stikling.core.dictionary.PlantRegionInfo
import app.stikling.core.dictionary.RegionBook
import app.stikling.core.dictionary.plantOrigin
import app.stikling.core.model.DotNetText
import app.stikling.core.names.PlantDictionary

/** GuideBook.ForPlant: botanical families take precedence. Not every genus in a family has a guide. */
enum class PlantGroupGuide(val id: String, private val families: Set<String>, private val genera: Set<String> = emptySet()) {
    Aroids("aroids", setOf("Araceae")),
    Begonias("begonias", setOf("Begoniaceae"), setOf("Begonia")),
    Bromeliads("bromeliads", setOf("Bromeliaceae")),
    Succulents("cacti-and-succulents", setOf("Cactaceae", "Crassulaceae", "Aizoaceae"),
        setOf("Aloe", "Haworthia", "Haworthiopsis", "Gasteria", "Agave", "Curio")),
    Carnivorous("carnivorous-plants", setOf("Droseraceae", "Sarraceniaceae", "Nepenthaceae", "Lentibulariaceae", "Cephalotaceae"),
        setOf("Dionaea", "Drosera", "Sarracenia", "Nepenthes", "Pinguicula", "Utricularia", "Darlingtonia", "Heliamphora", "Cephalotus")),
    Ferns("ferns", setOf("Aspleniaceae", "Davalliaceae", "Nephrolepidaceae", "Polypodiaceae", "Pteridaceae"),
        setOf("Adiantum", "Asplenium", "Blechnum", "Cyrtomium", "Davallia", "Microsorum", "Nephrolepis", "Pellaea",
            "Phlebodium", "Platycerium", "Polypodium", "Pteris")),
    Hoyas("hoyas", emptySet(), setOf("Hoya")),
    Orchids("orchids", setOf("Orchidaceae")),
    PrayerPlants("prayer-plants", setOf("Marantaceae"), setOf("Maranta", "Calathea", "Goeppertia", "Ctenanthe", "Stromanthe"));

    companion object {
        private val byFamily = entries.flatMap { guide -> guide.families.map { DotNetText.ignoreCaseKey(it) to guide } }.toMap()
        private val byGenus = entries.flatMap { guide -> guide.genera.map { DotNetText.ignoreCaseKey(it) to guide } }.toMap()

        fun forName(genus: String?, family: String?): PlantGroupGuide? {
            val botanicalFamily = family?.let { DotNetText.ignoreCaseKey(DotNetText.trim(it)) }
            val name = genus?.let { DotNetText.ignoreCaseKey(DotNetText.trim(it)) }
            return byFamily[botanicalFamily] ?: byGenus[name]
        }
    }
}

/** A completed lookup, even when the region book knew nothing about the genus. */
data class PlantGuideMatch(val guide: PlantGroupGuide?, val origin: PlantRegionInfo?)

/** On an individual plant the local region book supplies the accepted genus and family, just as on its web page. */
suspend fun RegionBook.plantGuideMatch(
    genus: String?, species: String?, qualifier: String?, names: suspend () -> PlantDictionary,
): PlantGuideMatch {
    val origin = plantOrigin(genus, species, qualifier, names)
    return PlantGuideMatch(PlantGroupGuide.forName(origin?.genus ?: genus, origin?.family), origin)
}
