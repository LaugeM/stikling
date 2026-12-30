package app.stikling.core.dictionary

import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.NameQualifier
import app.stikling.core.model.Plant
import app.stikling.core.model.PlantStatus
import app.stikling.core.model.Propagation
import app.stikling.core.model.PropagationStage
import app.stikling.core.model.PropagationType
import app.stikling.core.model.Subject
import app.stikling.core.model.displayNameOrder
import app.stikling.core.names.PlantDictionary
import app.stikling.core.names.PlantNames
import app.stikling.core.names.nameKey
import app.stikling.core.plantform.GetAgainName
import app.stikling.core.propagations.id
import app.stikling.core.propagations.text
import app.stikling.core.propagations.value
import app.stikling.core.stats.Batch
import app.stikling.core.stats.ResultsRow
import app.stikling.core.stats.readBatch
import app.stikling.core.stats.split
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.select
import app.stikling.core.storage.webField
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.string
import app.stikling.core.today.displayName
import app.stikling.core.wishes.WishFallbacks
import app.stikling.core.wishes.WishWrites
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** A plant, propagation or wish that has a name in the dictionary. */
data class OwnItem(val id: String, val name: String)

data class GetAgainCounts(val yes: Int, val maybe: Int, val no: Int) {
    val any get() = yes > 0 || maybe > 0 || no > 0
}

/** How the propagations of a name went in one medium. A medium this version doesn't know has no name. */
data class MediumResult(val medium: GrowingMedium?, val row: ResultsRow)

/** `Yours`: what is the person's own about a genus, species or cultivar. A genus covers its species and cultivars. */
data class Yours(
    /** Plants still in the collection. */
    val plants: List<OwnItem>,
    /** Propagations still going. */
    val propagations: List<OwnItem>,
    /** Wishes not got yet. */
    val wishes: List<OwnItem>,
    /** Plants that died or went to someone else. */
    val had: List<OwnItem>,
    val getAgain: GetAgainCounts,
    /** Propagations that are finished. */
    val past: List<OwnItem>,
    /** From every propagation of the name, finished or not. */
    val results: List<MediumResult>,
) {
    val hasAnything get() = listOf(plants, propagations, wishes, had, past).any { it.isNotEmpty() }
}

/**
 * The names of everything the person has or had, each followed once to what it goes by now, so any page of the dictionary
 * can ask for its own part. It is `DictionaryService`'s `GetYoursAsync` and `GetOwnedCountsAsync`.
 *
 * A record that can't be read is left out. So is a plant with a status this version doesn't know, since it can't be said
 * whether it is still there.
 */
class OwnNames private constructor(private val rows: List<Row>) {
    private enum class Part { Plants, Propagations, Wishes, Had, Past }

    private class Row(
        val part: Part, val item: OwnItem, val genus: String, val species: String, val cultivar: String,
        val getAgain: GetAgainName? = null, val batch: Batch? = null,
    )

    private val counts = buildMap<Pair<String, String?>, Int> {
        fun add(key: Pair<String, String?>) = put(key, (this[key] ?: 0) + 1)
        for (row in rows) if (row.part == Part.Plants || row.part == Part.Propagations) {
            add(row.genus to null)
            if (row.species.isNotEmpty()) {
                add(row.genus to row.species)
                val base = baseSpecies(row.species)
                if (base != row.species) add(row.genus to base)
            }
        }
    }

    /** How many plants and propagations still going there are of this genus. */
    fun count(genus: String): Int = counts[nameKey(genus) to null] ?: 0

    /** The same for a species, which also covers its varieties and subspecies. */
    fun count(genus: String, species: String): Int = counts[nameKey(genus) to nameKey(species)] ?: 0

    fun yours(genus: String, species: String? = null, cultivar: String? = null): Yours {
        val g = nameKey(genus)
        val s = nameKey(species)
        val c = nameKey(cultivar)
        val mine = rows.filter { row ->
            row.genus == g && (s.isEmpty() || row.species == s || baseSpecies(row.species) == s) && (c.isEmpty() || row.cultivar == c)
        }.groupBy { it.part }
        fun items(part: Part) = mine[part].orEmpty().map { it.item }
        fun again(answer: GetAgainName) = mine[Part.Had].orEmpty().count { it.getAgain == answer }
        val batches = (mine[Part.Propagations].orEmpty() + mine[Part.Past].orEmpty()).mapNotNull { it.batch }
        return Yours(
            items(Part.Plants), items(Part.Propagations), items(Part.Wishes), items(Part.Had),
            GetAgainCounts(again(GetAgainName.Yes), again(GetAgainName.Maybe), again(GetAgainName.No)), items(Part.Past),
            batches.groupBy { it.medium }.split().map { MediumResult(GrowingMedium.entries.getOrNull(it.code), it.row) },
        )
    }

    companion object {
        val Empty = OwnNames(emptyList())

        suspend fun load(
            store: RecordStore, space: RecordSpace, dictionary: PlantDictionary, language: String, labels: WishFallbacks,
        ): OwnNames {
            require(space.owner == RecordOwner.Collection)
            return Reading(dictionary, language, labels).run {
                order(store.select(space, RecordKinds.plants.name) { readable { plant(it.data) } } +
                    store.select(space, RecordKinds.propagations.name) { readable { propagation(it.data) } } +
                    store.select(space, RecordKinds.wishes.name) { readable { wish(it.data) } })
            }
        }

        internal fun read(
            plants: List<JsonObject>, propagations: List<JsonObject>, wishes: List<JsonObject>, dictionary: PlantDictionary,
            language: String, labels: WishFallbacks,
        ) = Reading(dictionary, language, labels).run {
            order(plants.mapNotNull { readable { plant(it) } } + propagations.mapNotNull { readable { propagation(it) } } +
                wishes.mapNotNull { readable { wish(it) } })
        }

        private inline fun <T> readable(read: () -> T?): T? = try { read() } catch (_: IllegalArgumentException) { null }

        // A species also covers its varieties: "hederaceum" covers "hederaceum var. oxycardium"
        private fun baseSpecies(key: String): String {
            for (rank in listOf(" var. ", " subsp. ", " ssp. ", " f. ")) {
                val at = key.indexOf(rank)
                if (at > 0) return key.take(at)
            }
            return key
        }
    }

    private class Reading(val dictionary: PlantDictionary, val language: String, val labels: WishFallbacks) {
        fun order(rows: List<Row>): OwnNames {
            val names = displayNameOrder(language)
            return OwnNames(rows.sortedWith { a, b -> names.compare(a.item.name, b.item.name) })
        }

        fun plant(o: JsonObject): Row? {
            if (o.isRemoved()) return null
            val status = o.value("status", PlantStatus.Active) ?: return null
            val there = o.id("pottedWithPlantId") == null && (o.webField("livesElsewhere") as? JsonPrimitive)?.booleanOrNull != true
            val part = if (status != PlantStatus.Active) Part.Had else if (there) Part.Plants else return null
            val getAgain = o.webField("getAgain").string?.let { DotNetEnum.parse(it, GetAgainName.entries) }
            return row(o, part, getAgain) { id, qualifier ->
                Plant(id, nickname = o.text("nickname"), genus = o.text("genus"), species = o.text("species"),
                    cultivar = o.text("cultivar"), nameQualifier = qualifier, nameNote = o.text("nameNote"))
            }
        }

        fun propagation(o: JsonObject): Row? {
            if (o.isRemoved()) return null
            // A stage this version doesn't know isn't an end
            val done = o.value("stage", PropagationStage.Started).let { it == PropagationStage.Done || it == PropagationStage.Failed }
            return row(o, if (done) Part.Past else Part.Propagations, batch = readable { o.readBatch(language) }) { id, qualifier ->
                Propagation(id = id, nickname = o.text("nickname"), genus = o.text("genus"), species = o.text("species"),
                    cultivar = o.text("cultivar"), nameQualifier = qualifier, nameNote = o.text("nameNote"),
                    type = o.value("type", PropagationType.Cutting) ?: PropagationType.Other)
            }
        }

        fun wish(o: JsonObject): Row? = if (o.isRemoved() || WishWrites.isGot(o)) null else row(o, Part.Wishes, subject = null)

        private fun row(
            o: JsonObject, part: Part, getAgain: GetAgainName? = null, batch: Batch? = null, subject: ((String, NameQualifier?) -> Subject)?,
        ): Row? {
            val genus = o.text("genus") ?: return null
            val id = o.id("id") ?: return null
            val qualifier = o.webField("nameQualifier").string?.let { DotNetEnum.parse(it, NameQualifier.entries) }
            val (now, species) = dictionary.current(genus, PlantNames.speciesToLookUp(o.text("species"), qualifier?.name))
            val name = subject?.invoke(id, qualifier)?.displayName(language)
                ?: WishWrites.displayName(o) ?: if (qualifier == NameQualifier.Unknown) labels.unknown else labels.unnamed
            return Row(part, OwnItem(id, name), nameKey(now), nameKey(species), nameKey(o.text("cultivar")), getAgain, batch)
        }
    }
}

internal fun JsonObject.isRemoved() = webField("deletedAt").let { it != null && it != JsonNull }
