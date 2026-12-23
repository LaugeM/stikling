package app.stikling.core.names

import app.stikling.core.model.DotNetText
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class NameField { Genus, Species, Cultivar }

/** A name to put in. [formerly] is the old name it was found by. */
data class NameSuggestion(
    val genus: String, val species: String? = null, val cultivar: String? = null, val formerly: String? = null,
    val everyday: String? = null,
)

/** The names of one plant or propagation in the collection, as they are stored. */
data class NameInUse(val genus: String?, val species: String?, val cultivar: String?)

@Serializable
internal data class CultivarData(val name: String, val species: String? = null)

@Serializable
internal data class GenusData(
    val name: String, val now: String? = null, val species: List<String> = emptyList(),
    val synonyms: Map<String, String> = emptyMap(), val cultivars: List<CultivarData> = emptyList(),
)

@Serializable
internal data class NameData(val genera: List<GenusData> = emptyList())

internal val nameJson = Json { ignoreUnknownKeys = true }

internal class NameEntry(val name: NameSuggestion, private val text: String, val genus: String, val species: String?) {
    // Worked out the first time it is searched, since there are tens of thousands of them. Two forms can share them.
    val key by lazy(LazyThreadSafetyMode.PUBLICATION) { nameKey(text) }
}

/** A name the search box can find, with the facts its order depends on. */
internal data class SearchEntry(
    val name: NameSuggestion, val key: String, val common: Boolean, val old: Boolean, val known: Boolean,
    val rank: Int = 0, val isEveryday: Boolean = false,
)

/** `PlantDictionary`: the names in the web's `plant-names.json`, without the everyday ones. */
class PlantDictionary internal constructor(data: NameData) {
    internal val genera = data.genera.map { genus ->
        NameEntry(if (genus.now == null) NameSuggestion(genus.name) else NameSuggestion(genus.now, formerly = genus.name),
            genus.name, genus.name, null)
    }
    private val byName = data.genera.groupBy { DotNetText.ignoreCaseKey(it.name) }
    private val all = data.genera
    private val genusMoves = all.mapNotNull { genus -> genus.now?.let { nameKey(genus.name) to it } }.toMap()
    private val speciesMoves = buildMap {
        for (genus in all) for ((old, now) in genus.synonyms) {
            val cut = now.indexOf(' ')
            if (cut >= 0) put(nameKey(genus.name) to nameKey(old), now.take(cut) to now.drop(cut + 1))
        }
    }

    /** What a plant is called now. A name that hasn't changed, or isn't in here, comes back as it was given. */
    fun current(genus: String?, species: String?): Pair<String?, String?> {
        val key = nameKey(genus)
        return speciesMoves[key to nameKey(species)] ?: ((genusMoves[key] ?: genus) to species)
    }

    internal fun species(genus: String?) = (if (genus == null) all else byName[DotNetText.ignoreCaseKey(genus)].orEmpty())
        .asSequence().flatMap { of ->
            of.species.asSequence().map { NameEntry(NameSuggestion(of.name, it), it, of.name, it) } +
                // An old name is listed under the genus it had, which is the one someone would type
                of.synonyms.asSequence().mapNotNull { (old, now) ->
                    val cut = now.indexOf(' ')
                    if (cut < 0) null
                    else NameEntry(NameSuggestion(now.take(cut), now.drop(cut + 1), formerly = "${of.name} $old"), old, of.name, old)
                }
        }

    internal fun cultivars(genus: String?) = (if (genus == null) all else byName[DotNetText.ignoreCaseKey(genus)].orEmpty())
        .asSequence().flatMap { of ->
            of.cultivars.asSequence().map { NameEntry(NameSuggestion(of.name, it.species, it.name), it.name, of.name, it.species) }
        }

    companion object {
        val Empty = PlantDictionary(NameData())
        fun read(json: String) = PlantDictionary(nameJson.decodeFromString<NameData>(json))
    }
}

/** `NameSuggester`: what can be put in a name field while it is typed in, the collection's own names first. */
class NameSuggester(
    private val dictionary: PlantDictionary, used: List<NameInUse>, private val searchIndex: NameSearchIndex,
) {
    constructor(
        dictionary: PlantDictionary, used: List<NameInUse>,
        everyday: List<EverydayNames> = emptyList(), shownLanguage: String = "en",
    ) : this(dictionary, used, NameSearchIndex(dictionary, everyday, shownLanguage))

    private val named = used.mapNotNull {
        NameSuggestion(PlantNames.genus(it.genus) ?: return@mapNotNull null, PlantNames.species(it.species), PlantNames.cultivar(it.cultivar))
    }
    private val yourGenera = yours(named.map { NameSuggestion(it.genus) }, { it.genus }) { null }
    private val yourSpecies = yours(named.filter { it.species != null }.map { NameSuggestion(it.genus, it.species) }, { it.species!! }) { it.species }
    private val yourCultivars = yours(named.filter { it.cultivar != null }, { it.cultivar!! }) { it.species }

    fun suggest(field: NameField, genus: String?, species: String?, cultivar: String?, max: Int = 6): List<NameSuggestion> {
        val typed = nameKey(when (field) { NameField.Genus -> genus; NameField.Species -> species; NameField.Cultivar -> cultivar })
        val inGenus = if (field == NameField.Genus) null else PlantNames.genus(genus)
        val ofSpecies = if (field == NameField.Cultivar) PlantNames.species(species) else null

        // With nothing typed only your own names are offered, except the cultivars of a genus, which are few. Across
        // every genus it takes a couple of letters before the list says anything.
        val silent = typed.isEmpty() && !(field == NameField.Cultivar && inGenus != null) ||
            field != NameField.Genus && inGenus == null && typed.length < MIN_LETTERS_WITHOUT_GENUS
        val known = when {
            silent -> emptySequence()
            field == NameField.Genus -> dictionary.genera.asSequence()
            field == NameField.Species -> dictionary.species(inGenus)
            else -> dictionary.cultivars(inGenus)
        }
        val yours = when (field) { NameField.Genus -> yourGenera; NameField.Species -> yourSpecies; NameField.Cultivar -> yourCultivars }

        fun matches(entries: Sequence<NameEntry>) = entries
            .filter { e -> (inGenus == null || same(e.genus, inGenus)) && (ofSpecies == null || e.species == null || same(e.species, ofSpecies)) }
            .mapNotNull { e -> (if (typed.isEmpty()) 0 else match(e.key, typed))?.let { e.name to it } }
        val mine = matches(yours.asSequence()).sortedBy { it.second }
        // Current names before old ones, then the closest match
        val others = matches(known).sortedWith(compareBy({ it.first.formerly != null }, { it.second }))
        return (mine + others).map { it.first }
            .filterNot { unchanged(it, genus, species, cultivar) }
            .distinctBy { Triple(nameKey(it.genus), nameKey(it.species), nameKey(it.cultivar)) }
            .take(max).toList()
    }

    /**
     * What a whole name typed on one line can be: "monst", "deliciosa" or "monstera deli". The web searches every name as one
     * text, with the everyday names, which the app doesn't have.
     */
    fun whole(typed: String?, max: Int = 6): List<NameSuggestion> {
        val words = DotNetText.trim(typed.orEmpty()).split(' ').filter { it.isNotEmpty() }
        if (words.joinToString(" ").length < MIN_LETTERS_WITHOUT_GENUS) return emptyList()
        val all = words.joinToString(" ")
        val genus = words.first()
        val rest = words.drop(1).joinToString(" ")
        val found = if (rest.isEmpty()) suggest(NameField.Genus, all, null, null, max) + suggest(NameField.Species, null, all, null, max) +
            suggest(NameField.Cultivar, null, null, all, max)
        else suggest(NameField.Species, genus, rest, null, max) +
            (if (words.size > 2) suggest(NameField.Cultivar, genus, words[1], words.drop(2).joinToString(" "), max) else emptyList()) +
            suggest(NameField.Cultivar, genus, null, rest, max) + suggest(NameField.Cultivar, null, null, all, max)
        return found.distinctBy { Triple(nameKey(it.genus), nameKey(it.species), nameKey(it.cultivar)) }.take(max)
    }

    /** What the search box finds for everyday and botanical names, with the collection's own names first. */
    fun search(text: String?, max: Int = 8): List<NameSuggestion> {
        val typed = nameKey(text)
        if (typed.length < MIN_LETTERS_WITHOUT_GENUS) return emptyList()

        val mine = (yourCultivars + yourSpecies + yourGenera).asSequence()
            .mapNotNull { entry ->
                val botanical = PlantNames.botanical(entry.name.genus, entry.name.species, entry.name.cultivar)
                match(nameKey(botanical), typed)?.let { entry.name to it }
            }
            .sortedBy { it.second }
            .map { (name, _) -> name.copy(everyday = searchIndex.shown(name)) }

        val others = searchIndex.forInitial(typed[0]).asSequence()
            .mapNotNull { entry -> match(entry.key, typed)?.let { entry to it } }
            .sortedWith(compareBy<Pair<SearchEntry, Int>>(
                { it.first.old },
                { it.first.name.cultivar != null && !it.first.isEveryday },
                { if (it.first.common) 0 else 1 },
                { it.second },
                { !it.first.known },
                { it.first.rank },
                { it.first.key.length },
                { !it.first.isEveryday },
                { it.first.key },
            ))
            .map { it.first.name }

        return (mine + others)
            .distinctBy { Triple(nameKey(it.genus), nameKey(it.species), nameKey(it.cultivar)) }
            .take(max).toList()
    }

    private fun unchanged(s: NameSuggestion, genus: String?, species: String?, cultivar: String?) = same(s.genus, genus) &&
        (s.species == null || same(s.species, species)) && (s.cultivar == null || same(s.cultivar, cultivar))

    private fun same(a: String?, b: String?) = nameKey(a) == nameKey(b)

    private fun yours(names: List<NameSuggestion>, key: (NameSuggestion) -> String, species: (NameSuggestion) -> String?) = names
        .groupBy { Triple(nameKey(it.genus), nameKey(it.species), nameKey(it.cultivar)) }.values
        .sortedWith(compareBy({ -it.size }, { DotNetText.ignoreCaseKey(key(it.first())) }))
        .map { it.first() }
        .map { NameEntry(it, key(it), it.genus, species(it)) }

    companion object {
        const val MIN_LETTERS_WITHOUT_GENUS = 2
    }
}

/**
 * The web dictionary's search index, from the names and everyday names the app already has. It is built at the first
 * search and can be shared between suggesters.
 */
class NameSearchIndex(
    private val dictionary: PlantDictionary, private val everyday: List<EverydayNames>, private val shownLanguage: String,
) {
    private val book by lazy { EverydayNameBook(everyday, shownLanguage) }

    private fun entries(): List<SearchEntry> = buildList {
        val common = everyday.flatMap { it.plants }.filter { it.common }
        val commonGenera = common.mapTo(mutableSetOf()) { nameKey(it.genus) }
        val commonSpecies = common.filter { it.species != null }.mapTo(mutableSetOf()) {
            nameKey(it.genus) to nameKey(it.species)
        }

        fun botanical(name: NameSuggestion, key: String): SearchEntry {
            val called = book.of(name.genus, name.species, name.cultivar)
            val isCommon = if (name.species == null) {
                name.cultivar == null && nameKey(name.genus) in commonGenera
            } else {
                (nameKey(name.genus) to nameKey(name.species)) in commonSpecies
            }
            return SearchEntry(name.copy(everyday = called), nameKey(key), isCommon,
                old = name.formerly != null, known = called != null)
        }

        for (entry in dictionary.genera) {
            val name = entry.name
            add(botanical(name, name.formerly ?: name.genus).copy(known = true))
        }
        for (entry in dictionary.species(null)) {
            add(botanical(entry.name, "${entry.genus} ${entry.key}"))
        }
        for (entry in dictionary.cultivars(null)) {
            add(botanical(entry.name, "${entry.genus} ${entry.name.species.orEmpty()} ${entry.key}"))
        }
        for (file in everyday) for (plant in file.plants) {
            for ((rank, called) in plant.names.withIndex()) {
                val name = NameSuggestion(plant.genus, plant.species, plant.cultivar, everyday = called)
                add(SearchEntry(name, nameKey(called), plant.common, old = false, known = true,
                    rank = rank, isEveryday = true))
            }
        }
    }

    private val byInitial by lazy {
        entries().flatMap { entry ->
            entry.key.split(' ').filter { it.isNotEmpty() }.map { it[0] }.distinct().map { initial -> initial to entry }
        }.groupBy({ it.first }, { it.second })
    }

    internal fun forInitial(initial: Char): List<SearchEntry> = byInitial[initial].orEmpty()

    internal fun shown(name: NameSuggestion): String? = book.of(name.genus, name.species, name.cultivar)
}

/** `PlantNames`: a name as it is written, whatever way it was typed. Null when nothing was. */
object PlantNames {
    private fun clean(text: String?) = text?.let(DotNetText::trim)?.ifEmpty { null }
    fun genus(text: String?) = clean(text)?.let { DotNetText.lower(it).replaceFirstChar(Char::uppercaseChar) }
    fun species(text: String?) = clean(text)?.let(DotNetText::lower)
    fun cultivar(text: String?) = clean(text)?.trim('\'', '"')?.ifEmpty { null }

    /** The genus, species and cultivar as one botanical name, with the cultivar in single quotes. */
    fun botanical(genus: String?, species: String?, cultivar: String?): String? {
        val parts = listOfNotNull(PlantNames.genus(genus), PlantNames.species(species),
            PlantNames.cultivar(cultivar)?.let { "'$it'" })
        return if (parts.isEmpty()) null else parts.joinToString(" ")
    }

    /** False while sp. or a lost name hides the species box, as the web's form does. */
    fun showSpecies(qualifier: String?) = qualifier != "Sp" && qualifier != "Unknown"

    /** The species to look a name up by: none while sp. or a lost name hides it, as the web's `SpeciesToLookUp`. */
    fun speciesToLookUp(species: String?, qualifier: String?) = species.takeIf { showSpecies(qualifier) }
}

private const val ignored = "×'‘’\"“”-"

internal fun nameKey(text: String?): String = if (text == null) "" else
    text.split('İ').joinToString("İ", transform = DotNetText::lower).split(' ', *ignored.toCharArray()).filter { it.isNotEmpty() }.joinToString(" ")
        .let { if (it.all(DotNetText::isWhiteSpace)) "" else it }

private fun match(key: String, typed: String): Int? = if (key.startsWith(typed)) 0 else if (" $typed" in key) 1 else null
