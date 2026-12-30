package app.stikling.core.dictionary

import app.stikling.core.model.DotNetText
import app.stikling.core.names.CultivarData
import app.stikling.core.names.EverydayNameBook
import app.stikling.core.names.GenusData
import app.stikling.core.names.NameSuggester
import app.stikling.core.names.NameSuggestion
import app.stikling.core.names.PlantDictionary
import app.stikling.core.names.PlantNames
import app.stikling.core.names.nameKey

data class GroupSummary(val group: DictionaryGroup, val genera: Int, val species: Int)

data class FamilySummary(val name: String, val group: DictionaryGroup, val genera: Int, val species: Int)

data class GenusSummary(val name: String, val family: String?, val species: Int, val cultivars: Int, val everyday: String?)

/** [name] is the part after the genus, as in the file. */
data class SpeciesSummary(val name: String, val everyday: String?)

data class CultivarSummary(val name: String, val species: String?, val everyday: String?)

/** An old species name and what it goes by now. */
data class OldName(val old: String, val nowGenus: String, val nowSpecies: String)

data class GenusEntry(
    val name: String, val family: String?, val group: DictionaryGroup,
    /** The genus this one is part of now, when the name is an old one. */
    val now: String?,
    val everyday: String?, val species: List<SpeciesSummary>, val cultivars: List<CultivarSummary>, val oldNames: List<OldName>,
)

data class SpeciesEntry(
    val genus: String, val name: String, val family: String?, val group: DictionaryGroup, val everyday: String?,
    val cultivars: List<CultivarSummary>,
    /** Full old names, like "Scindapsus aureus", of every synonym that points here. */
    val oldNames: List<String>,
)

data class CultivarEntry(
    val genus: String, val name: String, val species: String?, val family: String?, val group: DictionaryGroup, val everyday: String?,
)

/** One name found in the dictionary, with the page it opens. */
data class DictionaryHit(val name: NameSuggestion, val page: DictionaryPage)

/**
 * `DictionaryBrowser`: the names laid out for browsing by group, family, genus, species and cultivar. Old genus names are
 * not listed in groups, families or counts, but looking one up finds it with the genus it is part of now. Only the genera
 * are laid out when it is made. What is in one is worked out when it is opened, so the whole book isn't held twice.
 */
class DictionaryBrowser(internal val dictionary: PlantDictionary, private val everyday: EverydayNameBook) {
    private val byKey = buildMap { for (genus in dictionary.all) nameKey(genus.name).let { if (it !in this) put(it, genus) } }
    private val current = dictionary.all.filter { it.now == null }.sortedBy { DotNetText.ignoreCaseKey(it.name) }.map {
        DictionaryGroups.of(it.name, it.family) to
            GenusSummary(it.name, it.family, it.species.size, it.cultivars.size, everyday.of(it.name, null, null))
    }
    private val inGroup = current.groupBy({ it.first }, { it.second })
    private val inFamily = current.filter { !it.second.family.isNullOrBlank() }.groupBy({ nameKey(it.second.family) }, { it.second })

    val isEmpty get() = byKey.isEmpty()

    /** All nine groups in the order they are shown, including ones with nothing in them. */
    val groups = DictionaryGroup.entries.map { group ->
        val genera = generaIn(group)
        GroupSummary(group, genera.size, genera.sumOf { it.species })
    }

    // The first genus in the file gives a family its group
    val families = dictionary.all.filter { it.now == null && !it.family.isNullOrBlank() }.distinctBy { nameKey(it.family) }.map {
        val genera = generaInFamily(it.family!!)
        FamilySummary(it.family, DictionaryGroups.of(it.name, it.family), genera.size, genera.sumOf { genus -> genus.species })
    }.sortedBy { DotNetText.ignoreCaseKey(it.name) }

    fun generaIn(group: DictionaryGroup): List<GenusSummary> = inGroup[group].orEmpty()

    fun generaInFamily(family: String): List<GenusSummary> = inFamily[nameKey(family)].orEmpty()

    fun family(name: String): FamilySummary? = DotNetText.ignoreCaseKey(DotNetText.trim(name)).let { wanted ->
        families.firstOrNull { DotNetText.ignoreCaseKey(it.name) == wanted }
    }

    fun genus(name: String): GenusEntry? {
        val genus = byKey[nameKey(name)] ?: return null
        return GenusEntry(
            genus.name, genus.family, DictionaryGroups.of(genus.name, genus.family), genus.now, everyday.of(genus.name, null, null),
            genus.species.map { nameKey(it) to it }.sortedBy { it.first }
                .map { (_, name) -> SpeciesSummary(name, everyday.of(genus.name, name, null)) },
            cultivars(genus) { true },
            genus.synonyms.entries.mapNotNull { (old, now) -> full(now)?.let { OldName(old, it.first, it.second) } }
                .sortedBy { DotNetText.ignoreCaseKey(it.old) },
        )
    }

    /** The page of a species. Lighter than [species], which looks through the whole dictionary for the old names. */
    fun speciesPage(genus: String, species: String): DictionaryPage.Species? {
        val names = byKey[nameKey(genus)] ?: return null
        val found = names.species.firstOrNull { it == species } ?: nameKey(species).let { key -> names.species.firstOrNull { nameKey(it) == key } }
        return found?.let { DictionaryPage.Species(names.name, it) }
    }

    fun species(genus: String, species: String): SpeciesEntry? {
        val names = byKey[nameKey(genus)] ?: return null
        val key = nameKey(species)
        val found = names.species.firstOrNull { nameKey(it) == key } ?: return null
        return SpeciesEntry(
            names.name, found, names.family, DictionaryGroups.of(names.name, names.family), everyday.of(names.name, found, null),
            cultivars(names) { nameKey(it.species) == key }, oldNames(nameKey(names.name), key),
        )
    }

    /** [species] picks between cultivars of the same name on different species. The first is used without it. */
    fun cultivar(genus: String, name: String, species: String? = null): CultivarEntry? {
        val names = byKey[nameKey(genus)] ?: return null
        val key = nameKey(name)
        val same = names.cultivars.filter { nameKey(it.name) == key }
        val found = same.firstOrNull { species != null && nameKey(it.species) == nameKey(species) } ?: same.firstOrNull() ?: return null
        return CultivarEntry(names.name, found.name, found.species, names.family, DictionaryGroups.of(names.name, names.family),
            everyday.of(names.name, found.species, found.name))
    }

    /** The page for the most specific part of the name that the dictionary has, or null when the genus isn't in it. */
    fun mostSpecific(genus: String?, species: String?, cultivar: String?): DictionaryPage? {
        val g = PlantNames.genus(genus)?.let { byKey[nameKey(it)] }?.name ?: return null
        PlantNames.cultivar(cultivar)?.let { cultivar(g, it, species) }?.let { return DictionaryPage.Cultivar(g, it.name, it.species) }
        val key = nameKey(PlantNames.species(species))
        val found = if (key.isEmpty()) null else byKey.getValue(nameKey(g)).species.firstOrNull { nameKey(it) == key }
        return if (found == null) DictionaryPage.Genus(g) else DictionaryPage.Species(g, found)
    }

    /** The page for a name as it is on a plant, where an old name is followed to the one it goes by now. */
    fun pageOf(genus: String?, species: String?, qualifier: String?, cultivar: String?): DictionaryPage? {
        if (genus.isNullOrBlank()) return null
        val (g, s) = dictionary.current(genus, PlantNames.speciesToLookUp(species, qualifier))
        return mostSpecific(g, s, cultivar)
    }

    /** The groups with [text] in one of the names [labels] gives. */
    fun groupsMatching(text: String, labels: (DictionaryGroup) -> List<String>): List<GroupSummary> =
        if (text.isEmpty()) emptyList() else groups.filter { group -> labels(group.group).any { it.contains(text, ignoreCase = true) } }

    fun familiesMatching(text: String): List<FamilySummary> =
        if (text.isEmpty()) emptyList() else families.filter { it.name.startsWith(text, ignoreCase = true) }

    /** What the name search finds that has a page. Names that are only on your own plants are left out. */
    fun namesMatching(suggester: NameSuggester, text: String, max: Int = 30): List<DictionaryHit> =
        suggester.search(text, max).mapNotNull { name ->
            mostSpecific(name.genus, name.species, name.cultivar)?.let { DictionaryHit(name, it) }
        }

    // There are a few thousand genera to look through for the old names of one species, which is quicker than keeping them all
    private fun oldNames(genusKey: String, speciesKey: String): List<String> {
        val word = genusKey.substringBefore(' ')
        return dictionary.all.flatMap { genus ->
            genus.synonyms.entries.filter { (_, now) ->
                now.contains(word, ignoreCase = true) && full(now)?.let { nameKey(it.first) == genusKey && nameKey(it.second) == speciesKey } == true
            }.map { "${genus.name} ${it.key}" }
        }.sortedBy(DotNetText::ignoreCaseKey)
    }

    private fun full(name: String): Pair<String, String>? {
        val cut = name.indexOf(' ')
        return if (cut < 0) null else name.take(cut) to name.drop(cut + 1)
    }

    private fun cultivars(genus: GenusData, keep: (CultivarData) -> Boolean) = genus.cultivars.filter(keep)
        .sortedBy { DotNetText.ignoreCaseKey(it.name) }
        .map { CultivarSummary(it.name, it.species, everyday.of(genus.name, it.species, it.name)) }
}
