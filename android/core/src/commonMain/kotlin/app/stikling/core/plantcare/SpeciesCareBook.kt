package app.stikling.core.plantcare

import app.stikling.core.names.PlantNames
import app.stikling.core.names.nameJson
import app.stikling.core.names.nameKey
import app.stikling.core.plantform.PlantFormDraft
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull

/** The web's bundled plant-care.json. Absent advice and toxicity are unknown, never defaults. */
@Serializable
data class SpeciesCare(
    val name: String,
    val light: String? = null, val water: String? = null, val humidity: String? = null,
    val season: String? = null, val rest: String? = null,
    val cats: String? = null, val dogs: String? = null, val people: String? = null,
    val careFrom: String? = null, val petsFrom: String? = null, val peopleFrom: String? = null,
)

@Serializable
private data class CareSource(val host: String, val name: String)

@Serializable
private data class CareData(
    val plants: List<SpeciesCare> = emptyList(), val sources: List<CareSource> = emptyList(),
    val formerly: Map<String, String> = emptyMap(),
)

class SpeciesCareBook private constructor(data: CareData) {
    private val lines = buildMap { for (line in data.plants) if (nameKey(line.name) !in this) put(nameKey(line.name), line) }
    private val aliases = buildMap { for ((old, now) in data.formerly) if (nameKey(old) !in this) put(nameKey(old), nameKey(now)) }
    private val sources = buildMap { for (source in data.sources) if (source.host !in this) put(source.host, source.name) }
    val isEmpty get() = lines.isEmpty()

    fun sourceName(host: String) = sources[host] ?: host

    /** Exact species first; never mix a genus's toxicity into a species row with missing values. */
    fun find(genus: String?, species: String?, qualifier: String? = null): SpeciesCare? {
        var g = nameKey(genus)
        if (g.isEmpty()) return null
        val s = nameKey(PlantNames.speciesToLookUp(species, qualifier))
        if (s.isNotEmpty()) {
            val full = aliases["$g $s"] ?: "$g $s"
            lines[full]?.let { return it }
            g = full.substringBefore(' ')
        }
        return lines[aliases[g] ?: g]
    }

    fun find(draft: PlantFormDraft) = draft.plant.let { find(it.genus, it.species, it.nameQualifier?.name) }

    companion object {
        val Empty = SpeciesCareBook(CareData())
        fun read(json: String) = SpeciesCareBook(nameJson.decodeFromString<CareData>(json))
    }
}

/** ToxicityText.Pets: one unknown animal says nothing about whether that animal is safe. */
enum class PetsAnswer { Both, Neither, CatsOnly, DogsOnly, Cats, NotCats, Dogs, NotDogs, Unknown }

fun petsAnswer(care: SpeciesCare?): PetsAnswer = when (care?.cats to care?.dogs) {
    "Toxic" to "Toxic" -> PetsAnswer.Both
    "NonToxic" to "NonToxic" -> PetsAnswer.Neither
    "Toxic" to "NonToxic" -> PetsAnswer.CatsOnly
    "NonToxic" to "Toxic" -> PetsAnswer.DogsOnly
    "Toxic" to null -> PetsAnswer.Cats
    "NonToxic" to null -> PetsAnswer.NotCats
    null to "Toxic" -> PetsAnswer.Dogs
    null to "NonToxic" -> PetsAnswer.NotDogs
    else -> PetsAnswer.Unknown
}

/** CareSuggestion.Fills in display order. An unfamiliar non-null stored choice is not an empty field. */
fun SpeciesCare.fills(draft: PlantFormDraft): Map<String, String> = buildMap {
    fun empty(key: String) = draft.values[key].let { it == null || it == JsonNull }
    fun offer(key: String, value: String?, known: List<String>) {
        if (value != null && value in known && empty(key)) put(key, value)
    }
    offer("likesLight", light, PlantFormDraft.lights)
    offer("likesWater", water, PlantFormDraft.waterNeeds)
    offer("likesHumidity", humidity, PlantFormDraft.humidities)
    offer("growingSeason", season, PlantFormDraft.seasons)
    val resultingSeason = if (empty("growingSeason")) season else draft.choice("growingSeason")
    if (resultingSeason == season && (season == "Summer" || season == "Winter"))
        offer("restHow", rest, PlantFormDraft.rests)
}

/** Re-read the live draft at tap time. An obsolete offer or a second tap cannot write anything else. */
fun SpeciesCareBook.use(draft: PlantFormDraft, shown: SpeciesCare, offered: Map<String, String>): PlantFormDraft {
    if (find(draft) != shown) return draft
    return shown.fills(draft).entries.fold(draft) { current, (key, value) ->
        if (offered[key] == value) current.pick(key, value) else current
    }
}
