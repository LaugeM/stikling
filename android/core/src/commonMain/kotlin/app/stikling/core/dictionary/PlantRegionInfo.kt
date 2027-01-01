package app.stikling.core.dictionary

import app.stikling.core.names.PlantDictionary
import app.stikling.core.names.PlantNames
import app.stikling.core.names.nameKey

/** The genus found in the bundled regions, its family, and the species' Kew area codes. */
data class PlantRegionInfo(val family: String?, val areas: List<String>, val speciesFound: Boolean, val genus: String)

/** PlantRegionBook.Find. Neither a missing species nor a genus on its own inherits another species' areas. */
fun RegionBook.find(genus: String?, species: String?, qualifier: String?): PlantRegionInfo? {
    val entry = entry(genus) ?: return null
    val known = PlantNames.speciesToLookUp(species, qualifier)
    if (known == null || nameKey(known).isEmpty()) return PlantRegionInfo(entry.family, emptyList(), true, entry.name)
    val areas = GenusAreas(entry.species).lookup(known)
    return PlantRegionInfo(entry.family, areas.orEmpty(), areas != null, entry.name)
}

/** PlantDetail.FindOriginAsync. Consult the larger names file only for a species absent from a known genus. */
suspend fun RegionBook.plantOrigin(
    genus: String?, species: String?, qualifier: String?, names: suspend () -> PlantDictionary,
): PlantRegionInfo? {
    val original = find(genus, species, qualifier) ?: return null
    if (original.speciesFound) return original
    val (currentGenus, currentSpecies) = names().current(genus, species)
    if (genus.equals(currentGenus, ignoreCase = true) && species.equals(currentSpecies, ignoreCase = true)) return original
    return find(currentGenus, currentSpecies, qualifier) ?: original
}
