package app.stikling.core.pots

import app.stikling.core.care.SubjectType
import app.stikling.core.plants.PlantPicture
import app.stikling.core.fields.FieldNames
import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.plantform.PotsTakenName
import app.stikling.core.stock.compareDecimal
import app.stikling.core.storage.*
import app.stikling.core.settings.LengthUnit
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.authoredFirstByCreatedAt
import app.stikling.core.sync.guid
import app.stikling.core.today.WriteContext

data class LibraryRow(
    val potId: String, val pot: LibraryPot, val family: String, val inUse: Int, val gone: Int,
    val photos: List<String>, val coverId: String?, val onShoppingList: Boolean, val linkedPlants: Int, val linkedBatches: Int,
    val pictures: Map<String, PlantPicture> = emptyMap(),
) {
    val here get() = (pot.owned - gone).coerceAtLeast(0)
    val free get() = (here - inUse).coerceAtLeast(0)
    val offersFit get() = pot.kind == LibraryKind.Inner && pot.topCm != null
    val viewerStart get() = photos.indexOf(coverId).coerceAtLeast(0).takeIf { photos.isNotEmpty() }
}

data class LibraryFamily(val name: String, val rows: List<LibraryRow>)

data class PotsLibrary(
    val tab: LibraryKind, val families: Map<LibraryKind,List<LibraryFamily>>, val names: Map<LibraryKind,List<String>>,
    val inches: Boolean,
) {
    fun anyTiles(kind: LibraryKind) = families[kind].orEmpty().any { family -> family.rows.any { it.coverId != null } }
    val offersFit get() = !families[LibraryKind.Outer].isNullOrEmpty()
}

/**
 * A space and hyphen each have their own primary weight in the web's en/da ordering.
 * The JVM word collator ignores these separators while ordering whole names. Compare the
 * separators explicitly, retaining the shared locale rules for every uninterrupted word.
 */
private class PotNameOrder(values: List<String>, danish: Boolean) {
    private val parts = Regex("[^ -]+|[ -]")
    private val culture = FieldNames(danish)
    private fun split(name: String) = parts.findAll(DotNetText.lower(name)).map { it.value }.toList()
    private val ranks: Map<String,Int> = buildMap {
        put(" ",0)
        put("-",1)
        var last: String? = null
        var rank = 1
        val words = values.flatMap(::split).distinct().filter { it != " " && it != "-" }
        for (word in culture.sorted(words)) {
            if (last == null || !culture.equal(last,word)) rank++
            put(word,rank)
            last = word
        }
    }
    private val weights = values.distinct().associateWith { split(it).map(ranks::getValue) }

    fun compare(left: String, right: String): Int {
        val a = weights.getValue(left)
        val b = weights.getValue(right)
        for (i in 0 until minOf(a.size,b.size)) {
            val result = a[i].compareTo(b[i])
            if (result != 0) return result
        }
        return a.size.compareTo(b.size)
    }
}

/** One read per collection kind. The caller supplies the device tab, the search selection and localized fallback family names. */
object PotsLibraryLoader {
    suspend fun load(store: RecordStore, c: WriteContext, role: CollectionRole, language: String, savedKind: String?,
                     shownId: String?, person: RecordSpace, generatedName: (LibraryPot) -> String): PotsLibrary? {
        if (role != CollectionRole.Editor) return null
        require(person.owner == RecordOwner.Person)
        val prefs = store.list(person,RecordKinds.settings.name).firstOrNull { it.key.id == SETTINGS_ID && it.live(c) }
        val inches = prefs?.data?.option<LengthUnit>("lengths") == LengthUnit.Inches
        return read(store.list(c.space,"pots"), store.list(c.space,"plants"), store.list(c.space,"propagations"),
            store.list(c.space,"photos"), store.list(c.space,"shoppingItems"), c,role,language,savedKind,shownId,inches,generatedName)
    }

    /** Do not call a write rule to resolve a historical container name. Opening the library never creates it. */
    fun read(pots: List<RawRecord>, plants: List<RawRecord>, batches: List<RawRecord>, photos: List<RawRecord>,
             shopping: List<RawRecord>, c: WriteContext, role: CollectionRole, language: String, savedKind: String?,
             shownId: String?, inches: Boolean, generatedName: (LibraryPot) -> String): PotsLibrary? {
        if (role != CollectionRole.Editor) return null
        authorize(c, role, RecordKinds.pots.name)
        fun live(items: List<RawRecord>, kind: String) = items.scoped(c,kind).filter { it.live(c) }
        val ordered = live(pots,"pots").associateWith { LibraryPot.from(it.data) }
        val people = live(plants,"plants").filter { it.data.bool("livesElsewhere") != true }
        val props = live(batches,"propagations")
        val media = live(photos,"photos").sortedByDescending { it.data.instant("takenAt",c) }.groupBy { it.data.idAt("subjectId") }
        val onList = live(shopping,"shoppingItems").filter { it.data.text("boughtAt") == null }.map { it.data.idAt("potId") }.toSet()
        val containers = authoredFirstByCreatedAt(ordered.filterValues { it.isContainer }.keys,
            { it.data.instant("createdAt", c) }, { it.key.id })
        val ids = containers.map { it.key.id }.toSet()
        fun containerName(s: String?) = s?.let { text ->
            buildString {
                var space = false
                for (ch in text) if (DotNetText.isWhiteSpace(ch)) space = isNotEmpty() else {
                    if (space) append(' ')
                    append(ch)
                    space = false
                }
            }.ifEmpty { null }
        }
        val containersByName = HashMap<String, String>()
        for (container in containers) {
            val key = containerName(ordered.getValue(container).name)?.let(DotNetText::ignoreCaseKey) ?: continue
            if (key !in containersByName) containersByName[key] = container.key.id
        }
        val counts = HashMap<String, Int>()
        val linkedBatchesByPot = HashMap<String, Int>()
        for (batch in props) {
            val explicit = batch.data.idAt("containerPotId")
            if (explicit != null) {
                linkedBatchesByPot[explicit] = (linkedBatchesByPot[explicit] ?: 0) + 1
            }
            val stage = batch.data.option("stage", PropagationStage.Started)
            if (stage == PropagationStage.Done || stage == PropagationStage.Failed) continue
            val resolved = if (explicit != null) {
                explicit.takeIf { it in ids }
            } else {
                containerName(batch.data.text("container"))?.let { spelling ->
                    containersByName[DotNetText.ignoreCaseKey(spelling)]
                        ?: containerId(spelling).takeIf { it in ids }
                }
            }
            if (resolved != null) counts[resolved] = (counts[resolved] ?: 0) + 1
        }

        val potIds = ordered.keys.mapTo(HashSet()) { it.key.id }
        val nonContainerIds = ordered.filterValues { !it.isContainer }.keys.mapTo(HashSet()) { it.key.id }
        val linkedPlantsByPot = HashMap<String, Int>()
        val inUseByPot = HashMap<String, Int>()
        val goneByPot = HashMap<String, Int>()
        for (plant in people) {
            val data = plant.data
            val innerId = data.idAt("innerPotId")?.takeIf { it in potIds }
            val outerId = data.idAt("outerPotId")?.takeIf { it in potIds }
            if (innerId == null && outerId == null) continue
            if (innerId != null) linkedPlantsByPot[innerId] = (linkedPlantsByPot[innerId] ?: 0) + 1
            if (outerId != null && outerId != innerId) linkedPlantsByPot[outerId] = (linkedPlantsByPot[outerId] ?: 0) + 1

            val innerPlain = innerId != null && innerId in nonContainerIds
            val outerPlain = outerId != null && outerId != innerId && outerId in nonContainerIds
            if (!innerPlain && !outerPlain) continue

            val status = data.option("status", PlantStatus.Active)
            val activeHere = status == PlantStatus.Active && data.idAt("pottedWithPlantId") == null
            val left = status == PlantStatus.Sold || status == PlantStatus.GivenAway
            val potsTaken = if (left) data.option("potsTaken", PotsTakenName.None) else PotsTakenName.None
            if (innerPlain) {
                if (activeHere) inUseByPot[innerId] = (inUseByPot[innerId] ?: 0) + 1
                if (left && (potsTaken == PotsTakenName.Inner || potsTaken == PotsTakenName.All)) {
                    goneByPot[innerId] = (goneByPot[innerId] ?: 0) + 1
                }
            }
            if (outerPlain) {
                if (activeHere) inUseByPot[outerId] = (inUseByPot[outerId] ?: 0) + 1
                if (left && potsTaken == PotsTakenName.All) {
                    goneByPot[outerId] = (goneByPot[outerId] ?: 0) + 1
                }
            }
        }

        val rows = ordered.map { (raw,form) ->
            val id = raw.key.id
            val inUse = if (form.isContainer) counts[id] ?: 0 else inUseByPot[id] ?: 0
            val gone = if (form.isContainer) 0 else goneByPot[id] ?: 0
            val own = media[id].orEmpty()
            val eligible = own.filter { it.data.option("subjectType",SubjectType.Plant) == SubjectType.Pot }
            val wanted = raw.data.idAt("coverPhotoId")
            val cover = eligible.firstOrNull { it.key.id == wanted } ?: eligible.firstOrNull()
            LibraryRow(id,form,form.name?.let(DotNetText::trim)?.ifEmpty { null } ?: generatedName(form),
                inUse,gone,eligible.map { it.key.id },cover?.key?.id,id in onList,linkedPlantsByPot[id] ?: 0,linkedBatchesByPot[id] ?: 0,
                eligible.associate { photo ->
                    val taken = photo.data.text("takenAt")?.let { photo.data.instant("takenAt", c) }
                    photo.key.id to PlantPicture(photo.key.id, taken, photo.data.text("description"))
                })
        }
        val order = PotNameOrder(rows.map { it.family },language.substringBefore('-').equals("da",true))
        val chips = LibraryKind.entries.associateWith { kind ->
            if (kind == LibraryKind.Outer) emptyList() else rows.filter { it.pot.kind == kind }
                .mapNotNull { it.pot.name?.let(DotNetText::trim)?.ifEmpty { null } }.distinctBy(DotNetText::ignoreCaseKey).sortedWith(order::compare)
        }
        val families = LibraryKind.entries.associateWith { kind ->
            val groups = mutableListOf<Pair<String,MutableList<LibraryRow>>>()
            for (row in rows.filter { it.pot.kind == kind }) {
                val group = groups.find { order.compare(it.first,row.family) == 0 } ?: (row.family to mutableListOf<LibraryRow>()).also(groups::add)
                group.second.add(row)
            }
            groups.map { it.first }.sortedWith(order::compare).map { name ->
                val sorted = groups.first { it.first == name }.second.sortedWith { a,b ->
                    val x = a.pot.topCm; val y = b.pot.topCm
                    when { x == y -> 0; x == null -> 1; y == null -> -1; else -> compareDecimal(x,y) }
                }
                LibraryFamily(sorted.first().family,sorted)
            }
        }
        val tab = rows.firstOrNull { it.potId == shownId?.let(::guid) }?.pot?.kind
            ?: savedKind?.let { DotNetEnum.parse(it,LibraryKind.entries) }
            ?: rows.minOfOrNull { it.pot.kind } ?: LibraryKind.Inner
        return PotsLibrary(tab,families,chips,inches)
    }
}
