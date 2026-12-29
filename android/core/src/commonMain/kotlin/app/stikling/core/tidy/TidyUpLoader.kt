package app.stikling.core.tidy

import app.stikling.core.feeds.checkTidyCatalogue
import app.stikling.core.care.SubjectType
import app.stikling.core.care.enumCode
import app.stikling.core.care.flag
import app.stikling.core.measurements.idAt
import app.stikling.core.measurements.text
import app.stikling.core.storage.webField
import app.stikling.core.model.*
import app.stikling.core.names.clean
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.timestamp
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

data class TidyItem(val id: String, val name: String)
data class TidyPair(val first: TidyItem, val second: TidyItem, val room: String?)
data class TidyReport(
    val noGenus: List<TidyItem>, val noPhoto: List<TidyItem>, val noRoom: List<TidyItem>,
    val parentMissing: List<TidyItem>, val maybeSame: List<TidyPair>, val unusedTags: List<String>,
    val unusedProducts: List<TidyItem>, val unusedMixes: List<TidyItem>,
) {
    val isEmpty: Boolean get() = noGenus.isEmpty() && noPhoto.isEmpty() && noRoom.isEmpty() && parentMissing.isEmpty() &&
        maybeSame.isEmpty() && unusedTags.isEmpty() && unusedProducts.isEmpty() && unusedMixes.isEmpty()
}

/** Reads each collection store once. Opening the page never writes a record. */
class TidyUpLoader(private val store: RecordStore, private val space: RecordSpace, private val zone: TimeZone) {
    suspend fun load(role: CollectionRole, language: String): TidyReport {
        require(TidyUpRules.mayOpen(role) && space.owner == RecordOwner.Collection)
        suspend fun read(kind: String) = store.list(space, kind).also { listed ->
            require(listed.all { row -> row.key.space == space && row.key.kind == kind } &&
                listed.distinctBy { it.key }.size == listed.size)
        }
        val rows = kinds.associateWith { read(it) }.toMutableMap()
        // Only a candidate of this kind can need the additional references. Empty collections
        // still read the original eleven stores; each additional store is read at most once.
        if (rows.getValue("products").isNotEmpty()) rows["feedMixings"] = read("feedMixings")
        if (rows.getValue("soilMixes").isNotEmpty()) rows["soilBatches"] = read("soilBatches")
        if (rows.getValue("plants").any { !it.isDeleted() && it.data.tidyTags().isNotEmpty() }) {
            rows["savedViews"] = read("savedViews")
            rows["careIntervals"] = read("careIntervals")
        }
        return report(rows, language, zone)
    }

    companion object {
        internal val kinds = listOf("plants", "propagations", "photos", "places", "products", "careLogs",
            "propagationCareLogs", "feeds", "supplies", "soilMixes", "putOffs")

        internal fun report(rows: Map<String, List<RawRecord>>, language: String, zone: TimeZone): TidyReport {
            rows.values.forEach { listed -> listed.forEach(RawRecord::checkTidyReferences) }
            fun live(kind: String, references: Boolean = false) = rows[kind].orEmpty().filter {
                val deleted = it.data.text("deletedAt")
                require(deleted == null || timestamp(deleted, zone) != null)
                deleted == null || references && it.tidyDisputedDeletion(zone)
            }
            val places = Places(rows["places"].orEmpty().mapNotNull { row ->
                val data = row.data
                val deleted = data.text("deletedAt")?.let { requireNotNull(timestamp(it, zone)) }
                val merged = data.idAt("mergedIntoId")
                if (deleted != null && merged == null) null else Place(row.key.id, data.text("name").orEmpty(),
                    data.idAt("roomId"), merged, createdAt = data.text("createdAt")?.let { requireNotNull(timestamp(it, zone)) } ?: MIN_INSTANT,
                    deletedAt = deleted)
            })
            val plants = live("plants")
            val batches = live("propagations")
            val plantIds = plants.mapTo(mutableSetOf()) { it.key.id }
            val mine = plants.filter { row -> with(row.data) {
                (enumCode<PlantStatus>("status", false) ?: 0) == PlantStatus.Active.ordinal &&
                    idAt("pottedWithPlantId") == null && !flag("livesElsewhere")
            } }.map { row -> PlantLine(row, row.item(language, false), places.roomOf(row.data.idAt("placeId"))) }
                .sortedBy { it.item.name.sortName(language) }

            val withPhoto = live("photos").filter {
                (it.data.enumCode<SubjectType>("subjectType", false) ?: 0) == SubjectType.Plant.ordinal
            }.mapNotNullTo(mutableSetOf()) { it.data.idAt("subjectId") }
            val missing = batches.filter {
                val stage = it.data.enumCode<PropagationStage>("stage", false) ?: 0
                stage != PropagationStage.Done.ordinal && stage != PropagationStage.Failed.ordinal &&
                    it.data.idAt("parentPlantId")?.let { parent -> parent !in plantIds } == true
            }.map { it.item(language, true) }.sortedBy { it.name.sortName(language) }

            val dismissed = live("putOffs").filter { row ->
                row.data.text("until")?.let { LocalDate.parse(it) } == LocalDate(9999, 12, 31)
            }.mapNotNullTo(mutableSetOf()) { it.data.text("key") }
            fun tags(row: RawRecord) = row.data.tidyTags()
            // A plant that lives elsewhere or is potted in with another still keeps its tags in use.
            val here = plants.filter { (it.data.enumCode<PlantStatus>("status", false) ?: 0) == PlantStatus.Active.ordinal }
            val protected = here + rows["plants"].orEmpty().filter { it.tidyDisputedDeletion(zone) }
            val usedTags = protected.flatMap(::tags).mapTo(mutableSetOf(), DotNetText::ignoreCaseKey)
            val savedTags = tidyReferencedTags(live("savedViews",references = true), live("careIntervals",references = true))
            val spareTags = if (savedTags == null) emptyList() else plants.flatMap(::tags).distinctBy(DotNetText::ignoreCaseKey)
                .filterNot { DotNetText.ignoreCaseKey(it) in usedTags || DotNetText.ignoreCaseKey(it) in savedTags }
                .sortedBy { it.sortName(language) }

            val usedProducts = mutableSetOf<String>()
            for (kind in listOf("careLogs", "propagationCareLogs", "feeds", "feedMixings"))
                live(kind,references = true).flatMapTo(usedProducts) { it.tidyDoseIds() }
            live("supplies",references = true).mapNotNullTo(usedProducts) { it.data.idAt("productId") }
            val usedMixes = mutableSetOf<String>()
            for (kind in listOf("plants", "propagations", "soilBatches"))
                live(kind,references = true).mapNotNullTo(usedMixes) { it.data.idAt("soilMixId") }
            // The web binds the entire typed catalogue, including tombstones, before filtering it.
            fun unused(kind: String, used: Set<String>) = rows[kind].orEmpty().onEach { it.checkTidyCatalogue(zone) }
                .filter { it.data.text("deletedAt") == null && it.key.id !in used }
                .sortedBy { it.data.text("name")?.sortName(language) }
                .map { TidyItem(it.key.id, it.data.text("name").orEmpty()) }
            return TidyReport(
                mine.filter { clean(it.raw.data.text("genus")) == null }.map { it.item },
                mine.filterNot { it.item.id in withPhoto }.map { it.item },
                mine.filter { places.find(it.raw.data.idAt("placeId")) == null }.map { it.item },
                missing, pairs(mine, dismissed, language), spareTags,
                unused("products", usedProducts), unused("soilMixes", usedMixes),
            )
        }
    }
}

private data class PlantLine(val raw: RawRecord, val item: TidyItem, val room: Place?)

private fun RawRecord.item(language: String, batch: Boolean): TidyItem = with(data) {
    val n = clean(text("nickname"))
    val g = clean(text("genus"))
    val s = clean(text("species"))
    val c = clean(text("cultivar"))?.trim('\'', '"')?.ifEmpty { null }
    val note = clean(text("nameNote"))
    val qualifier = (webField("nameQualifier") as? JsonPrimitive)?.takeIf { it.isString }
        ?.let { DotNetEnum.parse(it.content, NameQualifier.entries) }
    // PlantNames.Genus upper-cases its first char (invariant); Species applies invariant lower-case.
    // The usual Subject.displayName normalizes with whole-string Unicode casing instead.
    val genus = g?.let { (if (it[0] == '\u0131') it[0] else it[0].uppercaseChar()) + lowerPart(it.substring(1)) }
    val species = s?.takeUnless { qualifier == NameQualifier.Sp || qualifier == NameQualifier.Unknown }?.let(::lowerPart)
    val mark = when {
        qualifier == NameQualifier.Cf && species != null -> "cf."
        qualifier == NameQualifier.Aff && species != null -> "aff."
        qualifier == NameQualifier.Sp && genus != null -> "sp."
        else -> null
    }
    val botanical = listOfNotNull(genus, mark, species, c?.let { "'$it'" }, note).joinToString(" ")
    val fallback = when {
        batch -> if (qualifier == NameQualifier.Unknown) "Propagations.NameUnknown" else "UnnamedPropagation"
        qualifier == NameQualifier.Unknown -> "Plants.NameUnknown"
        else -> "NameNone"
    }
    TidyItem(key.id, n ?: botanical.ifEmpty { TodayStrings.format(language, fallback) })
}

// Invariant lower-case leaves the dotted capital I untouched even for a Danish screen.
private fun lowerPart(value: String) = value.split('İ').joinToString("İ", transform = DotNetText::lower)
private fun sameName(data: JsonObject): String? {
    clean(data.text("nickname"))?.let { return "n:" + lowerPart(it) }
    if (clean(data.text("genus")) == null) return null
    return "b:" + listOf("genus", "species", "cultivar").joinToString("|") { lowerPart(clean(data.text(it)).orEmpty()) }
}

private fun pairs(plants: List<PlantLine>, dismissed: Set<String>, language: String): List<TidyPair> {
    val groups = plants.mapNotNull { plant ->
        val room = plant.room ?: return@mapNotNull null
        val name = sameName(plant.raw.data) ?: return@mapNotNull null
        (room.id to name) to plant
    }.groupBy({ it.first }, { it.second })
    return buildList {
        for (group in groups.values) {
            val ordered = group.sortedBy { it.item.id }
            for (i in ordered.indices) for (j in i + 1 until ordered.size) {
                val a = ordered[i]; val b = ordered[j]
                if ("tidy:same:${a.item.id}:${b.item.id}" !in dismissed) add(TidyPair(a.item, b.item, a.room?.name))
            }
        }
    }.sortedWith(compareBy<TidyPair> { it.first.name.sortName(language) }.thenBy { it.second.name.sortName(language) })
}
