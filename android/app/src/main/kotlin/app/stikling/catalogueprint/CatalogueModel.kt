package app.stikling.catalogueprint

import app.stikling.core.model.NameQualifier
import app.stikling.core.model.PlantStatus
import app.stikling.core.model.displayNameOrder
import app.stikling.core.today.Places
import kotlinx.datetime.LocalDate

/** What a catalogue is grouped by. */
enum class CatalogueGrouping { Room, Genus }

/**
 * What someone has picked for a printed catalogue. Nothing here is stored: it lives as long as the page
 * is open. The name always shows.
 */
data class CatalogueChoices(
    /** The room to list, spots in it included. Null for the whole collection. */
    val roomId: String? = null,
    val grouping: CatalogueGrouping = CatalogueGrouping.Room,
    val showPhoto: Boolean = true,
    val showNumber: Boolean = true,
    val showBotanical: Boolean = true,
    val showRoom: Boolean = true,
    val showReceived: Boolean = true,
    val showPrice: Boolean = false,
    /** Also list the plants that died, were given away or sold, as a group of their own at the end. */
    val includeGone: Boolean = false,
) : java.io.Serializable

/** The fields of a plant the catalogue reads, taken from its stored record. */
data class CataloguePlant(
    val id: String,
    val nickname: String?,
    val genus: String?,
    val species: String?,
    val cultivar: String?,
    val nameQualifier: NameQualifier?,
    val nameNote: String?,
    val placeId: String?,
    val status: PlantStatus,
    val statusSince: LocalDate?,
    val pottedWithPlantId: String?,
    val livesElsewhere: Boolean,
    val collectionNumber: String?,
    /** The day it came, as stored: a year, a month or a day ("2024", "2024-06", "2024-06-12"). */
    val acquiredOn: String?,
    /** The price paid, as an exact decimal string. */
    val pricePaid: String?,
    val coverPhotoId: String?,
    val isDeleted: Boolean,
) {
    val isGone get() = status != PlantStatus.Active
    val inCollection get() = !isGone && pottedWithPlantId == null && !livesElsewhere
}

/** One plant in the catalogue. */
data class CatalogueRow(
    val plantId: String,
    val number: String?,
    val name: String,
    /** Genus, species and cultivar, only when the plant has a nickname, since the name is it otherwise. */
    val botanical: String?,
    /** The room, and the spot when it is in one. */
    val place: String?,
    /** The day it came, as written (a year or a month when that is all that is known). */
    val received: String?,
    val price: String?,
    /** The cover that shows, or null when there is none. */
    val photoId: String?,
    /** What the photo shows: its description, or the plant's name. */
    val photoAlt: String,
    /** How a plant that is gone left (died, given away or sold). Null for a plant in the collection. */
    val left: PlantStatus? = null,
    /** The day it left, when that is known. */
    val leftOn: LocalDate? = null,
)

/** A heading and the plants under it. */
data class CatalogueGroup(
    val heading: String,
    val rows: List<CatalogueRow>,
    /** What the plants with a price cost together. Null when none has one. */
    val priceTotal: String?,
    /** How many of the rows have a price. */
    val pricedCount: Int,
    /** The group of plants that are gone, which comes last. */
    val isGone: Boolean = false,
)

/** The catalogue as it is drawn. */
data class CatalogueView(
    val title: String,
    /** How many plants are listed, the ones that are gone included when they are asked for. */
    val count: Int,
    val groups: List<CatalogueGroup>,
    val priceTotal: String?,
    val pricedCount: Int,
    /** How many of those listed are gone. */
    val goneListed: Int = 0,
    /** How many plants that are gone were left out, since they weren't asked for. */
    val goneLeftOut: Int = 0,
)

/** The localized words the builder needs, so the model stays free of Android resources. */
data class CatalogueWords(
    val title: String,
    val noRoom: String,
    val noGenus: String,
    val goneGroup: String,
    /** Shown as the name when the plant has no name and its name is known to be lost. */
    val nameUnknown: String,
    /** Shown as the name when the plant has no name at all. */
    val nameNone: String,
)

/** Works out a printable catalogue of the plants. Saves nothing. */
object CatalogueBuilder {

    /**
     * @param photoDescription Finds a photo's description by id, for the alt text. Null for a photo that isn't known.
     * @param referenceIds The photos that are reference photos or deleted, which are never shown as a cover.
     */
    fun build(
        plants: List<CataloguePlant>,
        places: Places,
        photoDescription: (String) -> String?,
        referenceIds: Set<String>,
        choices: CatalogueChoices,
        words: CatalogueWords,
        language: String,
    ): CatalogueView {
        // A spot stands for its room, and an id that isn't a place is ignored, which lists everything
        val scope = choices.roomId?.let { places.roomOf(it) }
        val candidates = plants
            .filter { !it.isDeleted && it.id !in ExamplePlantIds }
            .filter { scope == null || places.roomOf(it.placeId)?.id == scope.id }
        // Gone is a status of its own. A plant potted in with another or living elsewhere isn't one.
        val gone = candidates.filter { it.isGone }
        val inScope = candidates
            .filter { it.inCollection }
            .map { plant -> plant to rowOf(plant, places, photoDescription, referenceIds, words) }

        val text = displayNameOrder(language)
        val noGroup = if (choices.grouping == CatalogueGrouping.Room) words.noRoom else words.noGenus

        val groups = inScope
            .map { (plant, row) -> GroupedRow(plant, row, groupKey(plant, places, choices.grouping)) }
            .groupBy { it.key.first }
            .map { (id, items) -> GroupKeyName(items.first().key.second, id, items) }
            .sortedWith(compareBy<GroupKeyName> { it.name == null }
                .thenBy(text) { it.name ?: "" }
                .thenBy { it.id })
            .map { makeGroup(it.name ?: noGroup, it.items.map { item -> item.plant to item.row }, text) }
            .toMutableList()

        if (choices.includeGone && gone.isNotEmpty())
            groups.add(makeGroup(
                words.goneGroup,
                gone.map { plant -> plant to rowOf(plant, places, photoDescription, referenceIds, words) },
                text, isGone = true,
            ))

        // The total for the whole list is for the plants in the collection. The gone group has its own.
        val here = groups.filter { !it.isGone }
        val priced = here.sumOf { it.pricedCount }
        val total = if (priced > 0) here.fold("0") { acc, g -> addDec(acc, g.priceTotal ?: "0") } else null
        return CatalogueView(
            title = scope?.name ?: words.title,
            count = groups.sumOf { it.rows.size },
            groups = groups,
            priceTotal = total,
            pricedCount = priced,
            goneListed = if (choices.includeGone) gone.size else 0,
            goneLeftOut = if (choices.includeGone) 0 else gone.size,
        )
    }

    private data class GroupedRow(
        val plant: CataloguePlant,
        val row: CatalogueRow,
        val key: Pair<String, String?>,
    )

    private data class GroupKeyName(
        val name: String?,
        val id: String,
        val items: List<GroupedRow>,
    )

    // A group is its room or genus. Plants without one share the group with no name, which comes last.
    private fun groupKey(plant: CataloguePlant, places: Places, grouping: CatalogueGrouping): Pair<String, String?> {
        if (grouping == CatalogueGrouping.Room)
            return places.roomOf(plant.placeId)?.let { it.id to it.name } ?: ("" to null)
        return genusOf(plant.genus)?.let { it.uppercase() to it } ?: ("" to null)
    }

    private fun makeGroup(
        heading: String,
        items: List<Pair<CataloguePlant, CatalogueRow>>,
        text: Comparator<String>,
        isGone: Boolean = false,
    ): CatalogueGroup {
        // Plants with a number first, in the order the app sorts numbers, then by name, then by id.
        val numberOrder = Comparator<Pair<CataloguePlant, CatalogueRow>> { a, b ->
            val ka = sortKey(a.first.collectionNumber)
            val kb = sortKey(b.first.collectionNumber)
            when {
                ka == null && kb == null -> 0
                ka == null -> 1
                kb == null -> -1
                ka.first != kb.first -> ka.first.compareTo(kb.first)
                else -> ka.second.compareTo(kb.second)
            }
        }
        val rows = items
            .sortedWith(numberOrder
                .thenBy(text) { it.second.name }
                .thenBy { it.first.id })
            .map { it.second }
        val priced = rows.filter { it.price != null }
        val total = if (priced.isEmpty()) null else priced.fold("0") { acc, r -> addDec(acc, r.price!!) }
        return CatalogueGroup(heading, rows, total, priced.size, isGone)
    }

    private fun rowOf(
        plant: CataloguePlant,
        places: Places,
        photoDescription: (String) -> String?,
        referenceIds: Set<String>,
        words: CatalogueWords,
    ): CatalogueRow {
        val photoId = plant.coverPhotoId?.takeIf { it !in referenceIds }
        val description = photoId?.let(photoDescription)
        val name = displayName(plant, words)
        return CatalogueRow(
            plantId = plant.id,
            number = normalizeCode(plant.collectionNumber),
            name = name,
            botanical = botanicalOf(plant),
            place = places.nameOf(plant.placeId)?.replace(" / ", " · "),
            received = plant.acquiredOn,
            price = plant.pricePaid,
            photoId = photoId,
            photoAlt = if (description.isNullOrBlank()) name else description.trim(),
            left = if (plant.isGone) plant.status else null,
            leftOn = if (plant.isGone) plant.statusSince else null,
        )
    }

    // Under the name, unless it is the name already
    private fun botanicalOf(plant: CataloguePlant): String? =
        if (plant.nickname.isNullOrBlank()) null
        else botanicalName(plant.genus, plant.species, plant.cultivar, plant.nameQualifier, plant.nameNote)
}

/** The example family's plants, which are there to look at and not to list. */
private val ExamplePlantIds = setOf(
    "7db60cf3-d06e-457c-a97c-ff19251aa1a5",
    "12144010-7f4f-46b1-a1d8-375e6e9f8b84",
)

/** Trims, lower-cases and removes a leading #. Null when nothing is left. */
internal fun normalizeCode(code: String?): String? {
    var text = (code ?: "").trim().lowercase()
    if (text.startsWith('#')) text = text.substring(1).trim()
    return if (text.isEmpty()) null else text
}

/** For sorting: the leading number, then the whole code as text. Null for no code, which sorts last. */
internal fun sortKey(code: String?): Pair<Int, String>? {
    val text = normalizeCode(code) ?: return null
    val digits = text.takeWhile { it.isDigit() }
    val number = if (digits.isEmpty() || digits.length > 9) Int.MAX_VALUE else digits.toInt()
    return number to text
}

/** "monstera " becomes "Monstera". Null when nothing was typed. */
internal fun genusOf(genus: String?): String? {
    if (genus.isNullOrBlank()) return null
    val g = genus.trim()
    return g[0].uppercaseChar() + g.substring(1).lowercase()
}

/** Formats a botanical name the usual way, with how sure it is. Null when there is nothing to show. */
internal fun botanicalName(
    genus: String?, species: String?, cultivar: String?,
    qualifier: NameQualifier?, note: String?,
): String? {
    val g = genusOf(genus)
    val s = if (qualifier == NameQualifier.Sp || qualifier == NameQualifier.Unknown) null
        else species?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    val parts = mutableListOf<String>()
    if (g != null) parts.add(g)
    if (qualifier == NameQualifier.Cf && s != null) parts.add("cf.")
    else if (qualifier == NameQualifier.Aff && s != null) parts.add("aff.")
    else if (qualifier == NameQualifier.Sp && g != null) parts.add("sp.")
    if (s != null) parts.add(s)
    val c = cultivar?.trim()?.trim('\'', '"')?.takeIf { it.isNotEmpty() }
    if (c != null) parts.add("'$c'")
    val n = note?.trim()?.takeIf { it.isNotEmpty() }
    if (n != null) parts.add(n)
    return if (parts.isEmpty()) null else parts.joinToString(" ")
}

/** The name to show in lists: the nickname, else the botanical name. */
internal fun displayName(plant: CataloguePlant, words: CatalogueWords): String {
    plant.nickname?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    return botanicalName(plant.genus, plant.species, plant.cultivar, plant.nameQualifier, plant.nameNote)
        ?: if (plant.nameQualifier == NameQualifier.Unknown) words.nameUnknown else words.nameNone
}

/** Adds two exact decimal strings without going through Double. */
internal fun addDec(a: String, b: String): String =
    a.toBigDecimal().add(b.toBigDecimal()).stripTrailingZeros().toPlainString()
