package app.stikling.core.crosses

import app.stikling.core.names.nameInUse
import app.stikling.core.model.displayNameOrder
import app.stikling.core.today.TodayStrings
import app.stikling.core.stock.storedDecimal
import app.stikling.core.fields.FieldNames
import app.stikling.core.model.*
import app.stikling.core.pots.nameBasedRecordId
import kotlin.uuid.Uuid
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.*
import app.stikling.core.today.displayName
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.serialization.json.*

internal fun RawRecord.word(field: String): String? =
    data.seedField(field)?.takeUnless { it == JsonNull }?.let { requireNotNull(it.string) }
internal fun RawRecord.ref(field: String) = word(field)?.let { requireNotNull(guid(it)) }
internal fun RawRecord.day(field: String) = word(field)?.let { LocalDate.parse(it) }
internal fun RawRecord.number(field: String, default: Int = 0): Int =
    data.seedField(field)?.takeUnless { it == JsonNull }?.let { it.jsonPrimitive.content.toInt() } ?: default
internal fun RawRecord.stamp(field: String, zone: TimeZone) = word(field)?.let { requireNotNull(timestamp(it, zone)) } ?: MIN_INSTANT
/** Canonical display value. Keep the original JSON for edits, including an unreadable old amount. */
fun breedingAmountNumber(value: JsonElement?): String? =
    try { storedDecimal(value) } catch (_: IllegalArgumentException) { null }

private enum class SeedUnit { Seeds, Grams }

/** The web reads units only from text. Missing and unknown units mean a count of seeds. */
fun seedAmountInGrams(unit: JsonElement?): Boolean =
    unit.string?.let { DotNetEnum.parse(it, SeedUnit.entries) } == SeedUnit.Grams

internal fun String?.clean() = this?.let(DotNetText::trim)?.ifEmpty { null }

data class BreedingParent(val plant: RawRecord?, val label: String, val known: Boolean)
data class BreedingCross(val raw: RawRecord, val pod: BreedingParent, val pollen: BreedingParent, val self: Boolean,
    val title: String, val name: String, val fullName: String, val outcome: String?)
data class BreedingLot(val raw: RawRecord, val title: String, val cross: BreedingCross?, val sowings: List<RawRecord>,
    val tests: List<RawRecord>, val seedsSown: Int) {
    val sowingCount get() = sowings.size
    val isUsedUp get() = raw.day("usedUpOn") != null
    val showAmountAndDeadline get() = !isUsedUp
    val latestTestPercent get() = tests.firstOrNull()?.let(BreedingForms::testPercent)
    val testPercents get() = tests.map { BreedingForms.testPercent(it) to it.word("testedOn") }
}
data class BreedingPollen(val raw: RawRecord, val from: BreedingParent)
data class BreedingSeedlings(val lots: List<BreedingLot>, val batches: List<RawRecord>, val plants: List<RawRecord>,
    val sown: Int, val cameUp: Int, val growing: Int, val alive: Int, val kept: Int, val passed: Int)
private enum class PageOutcome { Took, DidNotTake }
private enum class PageVerdict { Keep, Pass, Undecided }

enum class BreedingFilter { All, Took, DidNotTake, NotKnown }

/** A single read of the sources used by the eight pages; reuse the result when changing a local filter. */
class BreedingPageLoader(private val store: RecordStore, private val space: RecordSpace, private val zone: TimeZone) {
    suspend fun load(language: String, role: CollectionRole, withCovers: Boolean = false): BreedingPages {
        val records = BreedingPages.kinds.flatMap { store.list(space, it) }
        return BreedingPages(space, records, zone, language, role, if (withCovers) store.list(space, "photos") else emptyList())
    }
}

class BreedingPages(
    val space: RecordSpace, records: List<RawRecord>, val zone: TimeZone, val language: String, role: CollectionRole,
    coverRows: List<RawRecord> = emptyList(),
) {
    companion object {
        val kinds = listOf("plants", "propagations", "crosses", "seedLots", "germinationTests", "pollen", "sellers")
    }
    init {
        require(space.owner == RecordOwner.Collection && records.all { it.key.space == space && it.key.kind in kinds })
        require(records.distinctBy { it.key }.size == records.size)
    }
    private val photos = coverRows.onEach { require(it.key.space == space && it.key.kind == "photos") }.associateBy { it.key.id }
    fun lotNames() = listOf("plants", "propagations").flatMap { kind -> all(kind).mapNotNull { it.nameInUse() } }
    fun childCard(row: RawRecord): BreedingChildCard = breedingCard(row, language, photos, ambiguousSubjectIds)
    internal val ambiguousSubjectIds by lazy {
        val plantIds = all("plants").mapTo(mutableSetOf()) { it.key.id }
        all("propagations").mapNotNullTo(mutableSetOf()) { it.key.id.takeIf(plantIds::contains) }
    }
    private val byKind = records.groupBy { it.key.kind }
    internal fun all(kind: String) = byKind[kind].orEmpty()
    // Only offer seed records that the quick actions can use. Sync and the web can disagree on a deletion.
    internal fun live(kind: String) = if (SeedRecordKind.entries.any { it.wire == kind })
        all(kind).filter { it.isLiveForLinks() }
    else all(kind).filter { it.word("deletedAt") == null }
    val mayEdit = role == CollectionRole.Editor
    private val da = language.startsWith("da", ignoreCase = true)
    // CrossBook.SameParent and Cross.IsSelf compare names ignoring case. The Danish JVM
    // display order alone still distinguishes Bud from BUD. Fold Danish double-a first.
    private val names = FieldNames(false)
    private val doubleA = Regex("aa|Aa|AA")
    private fun parentKey(name: String) = DotNetText.lower(if (da) name.replace(doubleA, "å") else name)
    private fun plantModel(p: RawRecord) = Plant(p.key.id, nickname = p.word("nickname"), genus = p.word("genus"),
        species = p.word("species"), cultivar = p.word("cultivar"), nameNote = p.word("nameNote"),
        nameQualifier = p.data.seedField("nameQualifier").string?.let { DotNetEnum.parse(it, NameQualifier.entries) })
    fun plantName(p: RawRecord) = plantModel(p).displayName(language)
    fun knownSpecies(p: RawRecord) = plantModel(p).let { if (it.nameQualifier in setOf(NameQualifier.Sp, NameQualifier.Unknown)) null else it.species }
    private val nameOrder = displayNameOrder(da)
    val plantOptions = live("plants").sortedWith(compareBy(nameOrder, ::plantName))
    private val plants = plantOptions.associateBy { it.key.id }
    private fun parent(row: RawRecord, id: String, name: String): BreedingParent {
        val p = plants[row.ref(id)]
        val label = p?.let(::plantName) ?: row.word(name).clean()
        return BreedingParent(p, label ?: TodayStrings.format(language, "ParentGone"), label != null)
    }
    fun isSelf(fields: JsonObject) = same(fields, "podParent", fields, "pollenParent")
    private fun same(a: RawRecord, af: String, b: RawRecord, bf: String) = same(a.data, af, b.data, bf)
    private fun same(a: JsonObject, af: String, b: JsonObject, bf: String): Boolean {
        val x = guid(a.seedField(af + "PlantId").string); val y = guid(b.seedField(bf + "PlantId").string)
        if (x != null || y != null) return x != null && x == y
        val s = a.seedField(af + "Name").string.clean() ?: return false
        return b.seedField(bf + "Name").string.clean()?.let { names.equal(parentKey(s), parentKey(it)) } == true
    }
    private fun cross(row: RawRecord): BreedingCross {
        val a = parent(row, "podParentPlantId", "podParentName")
        val b = parent(row, "pollenParentPlantId", "pollenParentName")
        val self = same(row, "podParent", row, "pollenParent")
        val title = if (self) TodayStrings.format(language, "TitleSelf", a.label) else a.label + " × " + b.label
        val name = row.word("name").clean()
        val outcome = row.data.seedField("outcome").string?.let { DotNetEnum.parse(it,PageOutcome.entries)?.name }
        return BreedingCross(row, a, b, self, title, name ?: title, name?.let { "$it ($title)" } ?: title, outcome)
    }
    val crosses = live("crosses").sortedWith(compareByDescending<RawRecord> { it.day("pollinatedOn") ?: MIN_DAY }
        .thenByDescending { it.stamp("createdAt", zone) }).map(::cross)
    // SeedLotEdit sorts only by pollination day; ties stay in repository order.
    val lotCrossOptions = live("crosses").sortedByDescending { it.day("pollinatedOn") ?: MIN_DAY }.map(::cross)
    fun log(filter: BreedingFilter) = crosses.filter { filter == BreedingFilter.All ||
        (if (filter == BreedingFilter.NotKnown) it.outcome == null else it.outcome == filter.name) }
    val pollen = live("pollen").sortedWith(compareBy<RawRecord> { it.day("usedUpOn") != null }
        .thenByDescending { it.day("collectedOn") ?: MIN_DAY }).map { BreedingPollen(it, parent(it,"fromPlantId","fromName")) }
    fun storedPollen(cross: RawRecord?) = pollen.filter { it.raw.day("usedUpOn") == null || cross?.ref("pollenId") == it.raw.key.id }

    private val seedBatches = live("propagations").filter { it.ref("seedLotId") != null }.sortedBy { it.day("startedOn") ?: MIN_DAY }
    private val testsByLot = live("germinationTests").sortedWith(compareByDescending<RawRecord> { it.day("testedOn") ?: MIN_DAY }
        .thenByDescending { it.stamp("createdAt", zone) }).groupBy { it.ref("seedLotId") }
    private fun originalRows(rows: List<RawRecord>): List<RawRecord> {
        val ids = rows.mapTo(mutableSetOf()) { it.key.id }
        return rows.filterNot { it.ref("splitFromId") in ids }
    }
    val lots = live("seedLots").map { lot ->
        val c = crosses.firstOrNull { it.raw.key.id == lot.ref("crossId") }
        val botanical = listOfNotNull(lot.word("genus").clean()?.lowercase()?.replaceFirstChar { it.uppercaseChar() },
            lot.word("species").clean()?.lowercase(), lot.word("cultivar").clean()?.trim('\'', '"')?.ifEmpty { null }?.let { "'$it'" }).joinToString(" ")
        val title = botanical.ifEmpty { c?.name ?: lot.word("source").clean() ?: TodayStrings.format(language, "LotUnnamed") }
        val sowings = seedBatches.filter { it.ref("seedLotId") == lot.key.id }
        BreedingLot(lot, title, c, sowings, testsByLot[lot.key.id].orEmpty(), originalRows(sowings).sumOf { it.number("initialCount", 1) })
    }
    val have = lots.filter { it.raw.day("usedUpOn") == null }.sortedWith(compareBy<BreedingLot> {
        it.raw.day("sowBy") ?: LocalDate(9999,12,31) }.thenBy(nameOrder) { it.title })
    val usedUp = lots.filter { it.raw.day("usedUpOn") != null }.sortedByDescending { it.raw.day("usedUpOn") }

    fun seedlings(c: BreedingCross): BreedingSeedlings {
        val ls = lots.filter { it.cross == c }.sortedWith(compareByDescending<BreedingLot> { it.raw.day("collectedOn") ?: MIN_DAY }
            .thenByDescending { it.raw.stamp("createdAt", zone) })
        val ids = ls.mapTo(mutableSetOf()) { it.raw.key.id }
        val rows = seedBatches.filter { it.ref("seedLotId") in ids }
        val sowings = originalRows(rows)
        val batchIds = rows.mapTo(mutableSetOf()) { it.key.id }
        val made = plantOptions.filter { it.ref("fromPropagationId") in batchIds }
        val active = rows.filter { row ->
            val stage = row.data.seedField("stage")?.jsonPrimitive?.content?.let { DotNetEnum.parse(it,PropagationStage.entries,true) }
            stage != PropagationStage.Done && stage != PropagationStage.Failed
        }
        fun growing(p: RawRecord): Int {
            val n = p.number("initialCount",1)
            val left = p.number("pottedUpCount") + p.number("givenAwayCount") + p.number("splitOffCount")
            val up = p.number("seedsGerminated", if (p.ref("splitFromId") in batchIds) n else 0)
            return maxOf(0, minOf(n - left - p.number("failedCount"), up - left))
        }
        fun verdict(row: RawRecord) = row.data.seedField("verdict").string?.let { DotNetEnum.parse(it,PageVerdict.entries) }
        fun counted(value: PageVerdict) = made.count { verdict(it) == value } + active.filter { verdict(it) == value }.sumOf(::growing)
        val growing = active.sumOf(::growing)
        return BreedingSeedlings(ls, rows, made, sowings.sumOf { it.number("initialCount",1) },
            sowings.sumOf { it.number("seedsGerminated") }, growing, growing + made.count {
                val status = it.data.seedField("status")?.jsonPrimitive?.content
                status == null || DotNetEnum.parse(status, PlantStatus.entries, true) == PlantStatus.Active
            }, counted(PageVerdict.Keep), counted(PageVerdict.Pass))
    }
    fun pair(c: BreedingCross) = crosses.filter { other ->
        val a = c.raw; val b = other.raw
        a.key == b.key || same(a,"podParent",b,"podParent") && same(a,"pollenParent",b,"pollenParent") ||
            same(a,"podParent",b,"pollenParent") && same(a,"pollenParent",b,"podParent")
    }

    /** CrossRowCard shows elapsed days while waiting and counts when any seed has been sown or is alive. */
    data class LogRow(val view: BreedingCross, val daysWaiting: Int?, val sown: Int, val alive: Int)
    fun logRow(c: BreedingCross, today: LocalDate): LogRow {
        val young = seedlings(c)
        return LogRow(c, if (c.outcome == null) c.raw.day("pollinatedOn")?.let { maxOf(0, it.daysUntil(today)) } else null,
            young.sown, young.alive)
    }

    /** Conditions and counts for CrossDetail. Compare/pair navigation only; their own pages are separate. */
    data class CrossDetail(val view: BreedingCross, val young: BreedingSeedlings, val pairCount: Int,
        val showQuickOutcome: Boolean, val showFirstLot: Boolean, val showAnotherLot: Boolean,
        val showEmptyOutcome: Boolean, val canPickForCompare: Boolean, val usedPollen: BreedingPollen?)
    fun detail(c: BreedingCross): CrossDetail {
        val young = seedlings(c)
        val savedAmount = c.raw.data.webField("seedAmount")
        val amount = breedingAmountNumber(savedAmount)
        val hasSeed = c.raw.day("seedRipeOn") != null || (amount != null && amount != "0" && !amount.startsWith('-'))
        val edited = c.outcome != null || c.raw.data.seedField("podsSet")?.let { it != JsonNull } == true ||
            c.raw.day("seedRipeOn") != null || savedAmount != null && savedAmount != JsonNull
        return CrossDetail(c, young, pair(c).size, mayEdit && c.outcome == null,
            mayEdit && hasSeed && young.lots.isEmpty(), mayEdit && young.lots.isNotEmpty(), !edited,
            young.batches.size + young.plants.size >= 2, pollen.firstOrNull { it.raw.key.id == c.raw.ref("pollenId") })
    }

    private val sellerLinks = MergeTargets(all("sellers").map {
        val createdAt = it.stamp("createdAt", zone)
        MergeLink(it.key.id, createdAt, it.word("deletedAt") != null, it.ref("mergedIntoId"), isInferredByCreatedAt(createdAt))
    })
    private val sellersById = all("sellers").associateBy { it.key.id }
    private val liveSellers = authoredFirstByCreatedAt(live("sellers"), { it.stamp("createdAt", zone) }, { it.key.id })
    val sellerNames = liveSellers.mapNotNull { it.word("name") }.sortedWith(nameOrder)
    // SellerWrites only exposes its editor command; these lookups must also work for readers.
    internal fun cleanSeller(input: String?) = input?.map { if (DotNetText.isWhiteSpace(it)) ' ' else it }
        ?.joinToString("")?.split(' ')?.filter(String::isNotEmpty)?.joinToString(" ")?.ifEmpty { null }
    fun knownSeller(text: String?): RawRecord? = cleanSeller(text)?.let { name ->
        liveSellers.firstOrNull { DotNetText.ignoreCaseKey(cleanSeller(it.word("name")).orEmpty()) == DotNetText.ignoreCaseKey(name) } }
    fun seller(id: String?) = sellerLinks.find(id)?.let(sellersById::get)
    fun lotSource(lot: RawRecord): String? {
        val text = lot.word("source"); val id = lot.ref("sellerId")
        val row = if (id != null) seller(id) else knownSeller(text) ?: cleanSeller(text)?.let { seller(nameBasedRecordId(Uuid.parse("6f3c1f0e-8a52-4d6b-9b8e-2d4a7c1e5f93"), "seller:" + it.split('İ').joinToString("İ") { part -> DotNetText.lower(part) })) }
        return row?.word("name") ?: text
    }
}
