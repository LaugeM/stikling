package app.stikling.core.pots

import app.stikling.core.care.SubjectType
import app.stikling.core.fields.FieldNames
import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.plantform.PotsTakenName
import app.stikling.core.stock.compareDecimal
import app.stikling.core.storage.*
import app.stikling.core.settings.LengthUnit
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.today.WriteContext

data class LibraryRow(
    val potId: String, val pot: LibraryPot, val family: String, val inUse: Int, val gone: Int,
    val photos: List<String>, val coverId: String?, val onShoppingList: Boolean, val linkedPlants: Int, val linkedBatches: Int,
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
        val containers = ordered.filterValues { it.isContainer }.keys.sortedWith(compareBy({ it.data.instant("createdAt",c) }, { it.key.id }))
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
        val counts = props.filter { it.data.option("stage",PropagationStage.Started) !in listOf(PropagationStage.Done,PropagationStage.Failed) }
            .mapNotNull { batch ->
                val explicit = batch.data.idAt("containerPotId")
                if (explicit != null) explicit.takeIf { it in ids }
                else containerName(batch.data.text("container"))?.let { spelling ->
                    containers.firstOrNull { PotsLibraryForm.sameName(containerName(ordered.getValue(it).name),spelling) }?.key?.id
                        ?: containerId(spelling).takeIf { it in ids }
                }
            }.groupingBy { it }.eachCount()
        val comparer = FieldNames(language.substringBefore('-').equals("da",true))
        val rows = ordered.map { (raw,form) ->
            val id = raw.key.id
            val linked = people.filter { it.data.idAt("innerPotId") == id || it.data.idAt("outerPotId") == id }
            val inUse = if (form.isContainer) counts[id] ?: 0 else linked.count {
                it.data.option("status",PlantStatus.Active) == PlantStatus.Active && it.data.idAt("pottedWithPlantId") == null
            }
            val gone = if (form.isContainer) 0 else linked.count {
                it.data.option("status",PlantStatus.Active) in listOf(PlantStatus.Sold,PlantStatus.GivenAway) &&
                    when (it.data.option("potsTaken",PotsTakenName.None)) {
                        PotsTakenName.Inner -> it.data.idAt("innerPotId") == id
                        PotsTakenName.All -> true
                        else -> false
                    }
            }
            val own = media[id].orEmpty()
            val eligible = own.filter { it.data.option("subjectType",SubjectType.Plant) == SubjectType.Pot }
            val wanted = raw.data.idAt("coverPhotoId")
            val cover = eligible.firstOrNull { it.key.id == wanted } ?: eligible.firstOrNull()
            LibraryRow(id,form,form.name?.let(DotNetText::trim)?.ifEmpty { null } ?: generatedName(form),
                inUse,gone,own.map { it.key.id },cover?.key?.id,id in onList,linked.size,props.count { it.data.idAt("containerPotId") == id })
        }
        val chips = LibraryKind.entries.associateWith { kind ->
            if (kind == LibraryKind.Outer) emptyList() else comparer.sorted(rows.filter { it.pot.kind == kind }
                .mapNotNull { it.pot.name?.let(DotNetText::trim)?.ifEmpty { null } }.distinctBy(DotNetText::ignoreCaseKey))
        }
        val families = LibraryKind.entries.associateWith { kind ->
            val groups = mutableListOf<Pair<String,MutableList<LibraryRow>>>()
            for (row in rows.filter { it.pot.kind == kind }) {
                val group = groups.find { comparer.equal(DotNetText.lower(it.first),DotNetText.lower(row.family)) } ?: (row.family to mutableListOf<LibraryRow>()).also(groups::add)
                group.second.add(row)
            }
            comparer.sorted(groups.map { it.first }).map { name ->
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
