package app.stikling.core.plantform

import app.stikling.core.model.DotNetText
import app.stikling.core.model.NameQualifier
import app.stikling.core.model.Plant
import app.stikling.core.model.PlantStatus
import app.stikling.core.today.displayName
import app.stikling.core.today.sortName
import kotlinx.serialization.json.JsonObject

/** A plant of the collection with what the form asks of the others. */
class FormPlant internal constructor(val plant: Plant, data: JsonObject) {
    private val row = PlantRow(data)
    val number = PlantRecordRules.collectionNumber(row.text("collectionNumber"))
    val parentId = row.id("parentPlantId")
    val fromPropagationId = row.id("fromPropagationId")
    val livesWith = formText(row.text("livesWith"))
    val cause = formText(row.text("causeOfDeath"))
    val getAgainWhy = formText(row.text("getAgainWhy"))
    internal val left = row.tolerant("leftBecause", LeftBecauseName.entries)
    internal val notAgain = row.tolerant("getAgain", GetAgainName.entries) == GetAgainName.No
}

/** A propagation, for its number. */
class FormBatch internal constructor(val id: String, val name: String, number: String?) {
    val number = PlantRecordRules.collectionNumber(number)
}

data class NumberClash(val id: String, val name: String, val isPropagation: Boolean)

/** What the form says about a plant because of the others: `CollectionNumbers`, `PlantMatches` and `PlantLineage`. */
object PlantFormChecks {
    /** The number as it is saved, without "#" and in small letters. Null when there is none. */
    fun number(typed: String?) = PlantRecordRules.collectionNumber(typed)

    /** True when there is no number, or it is one. */
    fun numberFits(typed: String?) = number(typed)?.let(PlantRecordRules::validNumber) ?: true

    /** `CollectionNumbers.NextFree`: one more than the highest number in use. */
    fun nextNumber(plants: List<FormPlant>): Int = nextAfter(plants.map { it.number })

    internal fun nextAfter(codes: List<String?>): Int = (codes.mapNotNull(::leading).maxOrNull() ?: 0) + 1

    private fun leading(code: String?): Int? {
        val digits = code?.takeWhile { it in '0'..'9' } ?: return null
        return if (digits.length in 1..9) digits.toInt() else null
    }

    /** `CollectionNumbers.Clashes`: the others with the same number. A plant shares its number with the batch it came from. */
    fun clashes(typed: String?, selfId: String, plants: List<FormPlant>, batches: List<FormBatch>, language: String): List<NumberClash> {
        val wanted = number(typed) ?: return emptyList()
        val from = plants.firstOrNull { it.plant.id == selfId }?.fromPropagationId
        return plants.filter { it.plant.id != selfId && it.number == wanted && it.fromPropagationId != selfId }
            .map { NumberClash(it.plant.id, it.plant.displayName(language), false) } +
            batches.filter { it.id != selfId && it.number == wanted && it.id != from }.map { NumberClash(it.id, it.name, true) }
    }

    /** `PlantLineage.PossibleParents`: every plant but this one and its descendants, the ones that aren't yours last. */
    fun possibleParents(id: String, plants: List<FormPlant>, language: String): List<FormPlant> {
        val out = mutableSetOf(id)
        val children = plants.groupBy { it.parentId }
        val queue = ArrayDeque(listOf(id))
        while (queue.isNotEmpty()) for (child in children[queue.removeFirst()].orEmpty()) if (out.add(child.plant.id)) queue += child.plant.id
        return plants.filter { it.plant.id !in out }.sortedWith(compareBy({ it.plant.livesElsewhere }, { it.plant.sortName(language) }))
    }

    /** `PlantMatches.SameName`: the plants in the collection with this name. */
    fun sameName(draft: Plant, plants: List<FormPlant>, language: String) = matches(draft, plants, language) { it.plant.inCollection }

    /** `PlantMatches.DiedBefore`: the ones with this name that died, but not the ones thrown out or lost track of. */
    fun diedBefore(draft: Plant, plants: List<FormPlant>, language: String) = matches(draft, plants, language) {
        it.plant.status == PlantStatus.Died && it.left != LeftBecauseName.Culled && it.left != LeftBecauseName.LostTrack
    }

    /** `PlantMatches.WouldNotGetAgain`: the ones with this name the person said they wouldn't get again. */
    fun wouldNotGetAgain(draft: Plant, plants: List<FormPlant>, language: String) =
        matches(draft, plants, language) { it.plant.status != PlantStatus.Active && it.notAgain }

    private fun matches(draft: Plant, plants: List<FormPlant>, language: String, fits: (FormPlant) -> Boolean) = plants
        .filter { it.plant.id != draft.id && fits(it) && (sameNickname(it.plant, draft) || sameBotanical(it.plant, draft)) }
        .sortedWith(compareBy { it.plant.sortName(language) })

    private fun sameNickname(a: Plant, b: Plant) = clean(b.nickname).let { it != null && it == clean(a.nickname) }

    private fun sameBotanical(a: Plant, b: Plant) = clean(b.genus).let { it != null && it == clean(a.genus) } &&
        clean(knownSpecies(a)) == clean(knownSpecies(b)) && clean(a.cultivar) == clean(b.cultivar) &&
        a.nameQualifier == b.nameQualifier && clean(a.nameNote) == clean(b.nameNote)

    private fun knownSpecies(plant: Plant) =
        plant.species.takeUnless { plant.nameQualifier == NameQualifier.Sp || plant.nameQualifier == NameQualifier.Unknown }

    private fun clean(text: String?) = formText(text)?.let(DotNetText::lower)
}
