package app.stikling.core.plants

import app.stikling.core.care.SubjectType
import app.stikling.core.crosses.BreedingPages
import app.stikling.core.model.displayNameOrder
import app.stikling.core.storage.webField
import app.stikling.core.model.*
import app.stikling.core.plantform.PlantOriginName
import app.stikling.core.plantform.LeftBecauseName
import app.stikling.core.plantform.SpareName
import app.stikling.core.plantform.RaisedName
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.SelectiveStore
import app.stikling.core.storage.subjectId
import app.stikling.core.sync.*
import app.stikling.core.today.displayName
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.serialization.json.*
import kotlin.time.Instant

/** Each read belongs to one open collection. A story keeps its snapshot while the reader chooses what to print. */
class PlantHistoryPages(private val store: RecordStore, private val space: RecordSpace, private val zone: TimeZone) {
    private suspend fun read(vararg kinds: String): Map<String,List<JsonObject>> {
        require(space.owner == RecordOwner.Collection)
        return kinds.associateWith { kind ->
            store.list(space,kind).map {
                require(it.key.space == space && it.key.kind == kind)
                it.data
            }
        }
    }

    suspend fun story(id: String, language: String): PrintablePlantStory? {
        val family = read("plants", "propagations", "sellers")
        val target = guid(id)
        val plant = family.getValue("plants").firstOrNull { it.storyId("id") == target && it.storyString("deletedAt") == null }
        val earlier = plant?.storyId("fromPropagationId")?.takeIf { id ->
            family.getValue("propagations").any { it.storyId("id") == id && it.storyString("deletedAt") == null }
        }
        val subjects = setOfNotNull(target, earlier)
        // These are indexed by subject in SQLite. Do not sort, parse, or keep the entire
        // collection's diaries/photos just to choose one plant's story. A fallback store
        // without the index still reads each kind only once.
        suspend fun forSubjects(kind: String, ids: Set<String>): List<JsonObject> {
            val rows = if (store is SelectiveStore) ids.flatMap { store.forSubject(space, kind, it) }.sortedBy { it.key.id }
                else store.list(space, kind).filter { it.data.subjectId() in ids }
            return rows.map {
                require(it.key.space == space && it.key.kind == kind)
                it.data
            }
        }
        val records = family + mapOf(
            "timeline" to forSubjects("timeline", subjects),
            "photos" to forSubjects("photos", subjects),
            "receivedHistories" to forSubjects("receivedHistories", setOfNotNull(target)),
        )
        return PlantHistorySnapshot(records, space, zone, language).story(id)
    }

    suspend fun family(id: String, language: String): PlantFamilyPage? = PlantHistorySnapshot(
        read("plants","propagations","photos","seedLots","crosses"), space,zone,language).family(id)

    suspend fun spot(id: String, language: String): PlantSpotHistory? = PlantHistorySnapshot(
        read("places","plants","timeline"),space,zone,language).spot(id)
}

private val historyKnown = ("id deletedAt createdAt updatedAt nickname genus species cultivar nameNote nameQualifier placeId roomId " +
    "mergedIntoId name leftOn livesElsewhere livesWith status statusSince pottedWithPlantId parentPlantId parentIsGuess " +
    "fromPropagationId coverPhotoId leftBecause origin raisedAs source sellerId acquiredOn notes seedLotId crossId " +
    "podParentPlantId podParentName pollenParentPlantId pollenParentName startedOn stage type initialCount " +
    "pottedUpCount failedCount givenAwayCount splitOffCount subjectId subjectType occurredAt takenAt isReference " +
    "pollinatedOn collectedOn kind relatedType text lines items day collectionNumber count favourite dormantSince quarantinedSince " +
    "spare spareCount medium rootedOn").split(' ').associateBy(DotNetText::ignoreCaseKey)

// Normalise read projections only. The last web spelling, including Id, wins. Unknown fields never alias an ASCII name.
internal fun historyFields(stored: JsonObject): JsonObject = JsonObject(buildMap {
    for ((field,value) in stored) {
        historyKnown[DotNetText.ignoreCaseKey(field)]?.let { put(it,value) }
    }
})
internal fun JsonObject.storyString(name: String): String? =
    webField(name)?.takeUnless { it == JsonNull }?.let { requireNotNull(it.string) { "Cannot read " + name } }
internal fun JsonObject.storyId(name: String) = storyString(name)?.let { requireNotNull(guid(it)) }
internal val JsonObject.storyId: String get() = requireNotNull(storyId("id"))
internal fun JsonObject.storyDay(name: String) = storyString(name)?.let(LocalDate::parse)
internal fun JsonObject.storyTime(name: String, zone: TimeZone): Instant =
    storyString(name)?.let { requireNotNull(timestamp(it,zone)) } ?: MIN_INSTANT
internal fun JsonObject.storyBool(name: String) = this[name]?.takeUnless { it == JsonNull }?.let {
    requireNotNull((it as? JsonPrimitive)?.takeUnless { p -> p.isString }?.booleanOrNull)
} ?: false
internal fun String?.storyClean() = this?.let(DotNetText::trim)?.ifEmpty { null }
internal inline fun <reified E : Enum<E>> JsonObject.storyEnum(name: String, default: String? = null): String? {
    val value = get(name) ?: return default
    if (value == JsonNull && default == null) return null
    require(value is JsonPrimitive && value != JsonNull)
    val raw = value.content
    val known = DotNetEnum.parse(raw,enumValues<E>().asList(),true)?.name
    return known ?: requireNotNull(DotNetText.trim(raw).toIntOrNull()) { "Unknown " + name }.toString()
}

// Unlike the normal enum reader, Core's tolerant nullable reader only accepts *string* tokens,
// uses case-sensitive Enum.TryParse and maps undefined numbers and future names to null.
internal inline fun <reified E : Enum<E>> JsonObject.tolerantStoryEnum(name: String): E? =
    (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.let { DotNetEnum.parse(it.content,enumValues<E>().asList()) }

internal class PlantHistorySnapshot(input: Map<String,List<JsonObject>>, val space: RecordSpace,
                                    val zone: TimeZone, val language: String) {
    val kinds = input.mapValues { (_, rows) -> rows.map(::historyFields) }
    fun live(kind: String) = kinds[kind].orEmpty().filter { it.storyString("deletedAt") == null }
    val plants = live("plants")
    val batches = live("propagations")
    val plantById = plants.associateBy { it.storyId }
    val batchById = batches.associateBy { it.storyId }
    init { require(plantById.size == plants.size && batchById.size == batches.size) }
    val names = displayNameOrder(language.startsWith("da",true))
    val breeding by lazy {
        val records = BreedingPages.kinds.flatMap { kind -> kinds[kind].orEmpty().map { row ->
            RawRecord.read(space,kind,row.toString())
        } }
        BreedingPages(space,records,zone,language,CollectionRole.Viewer)
    }
    private val hiddenCovers by lazy {
        kinds["photos"].orEmpty().filter { it.storyString("deletedAt") != null ||
            it.storyBool("isReference") && it.storyEnum<SubjectType>("subjectType","Plant") in setOf("Plant","Propagation")
        }.mapTo(mutableSetOf()) { it.storyId }
    }
    private val plantNames = mutableMapOf<String,String>()
    fun name(p: JsonObject) = plantNames.getOrPut(p.storyId) { subject(p).displayName(language) }
    fun subject(p: JsonObject) = Plant(p.storyId,nickname=p.storyString("nickname").storyClean(),genus=p.storyString("genus").storyClean(),
        species=p.storyString("species").storyClean(),cultivar=p.storyString("cultivar").storyClean(),nameNote=p.storyString("nameNote").storyClean(),
        nameQualifier=p.tolerantStoryEnum<NameQualifier>("nameQualifier"))
    fun botanical(s: Plant): String? {
        val hasSpecies = s.nameQualifier !in setOf(NameQualifier.Sp,NameQualifier.Unknown) && s.species != null
        val hasCultivar = s.cultivar?.trim('\'','"')?.isNotEmpty() == true
        return s.copy(nickname=null).displayName(language).takeIf { s.genus!=null || hasSpecies || hasCultivar || s.nameNote!=null }
    }
    fun identity(p: JsonObject, withCover: Boolean = true): StoryIdentity {
        val model = subject(p)
        val botanical = botanical(model)
        val status = p.storyEnum<PlantStatus>("status","Active")!!
        return StoryIdentity(p.storyId, name(p), model.nickname.storyClean(), botanical,
            if (withCover) p.storyId("coverPhotoId")?.takeUnless(hiddenCovers::contains) else null, status, p.storyBool("livesElsewhere"),
            p.storyId("pottedWithPlantId") != null, p.tolerantStoryEnum<LeftBecauseName>("leftBecause")?.name)
    }
    fun ancestry(p: JsonObject): List<JsonObject> = buildList {
        val seen = mutableSetOf(p.storyId)
        var id = p.storyId("parentPlantId")
        while (id != null && seen.add(id)) {
            val parent = plantById[id] ?: break
            add(parent)
            id = parent.storyId("parentPlantId")
        }
    }
    val byParent = plants.groupBy { it.storyId("parentPlantId") }
    fun offspring(p: JsonObject) = byParent[p.storyId].orEmpty().filterNot { it.storyId == p.storyId }.sortedWith(compareBy(names,::name))
    fun descendants(first: List<JsonObject>, exclude: String): Int {
        val seen = first.mapTo(mutableSetOf(exclude)) { it.storyId }
        val queue = ArrayDeque(first)
        var count = 0
        while (queue.isNotEmpty()) for (child in byParent[queue.removeFirst().storyId].orEmpty()) {
            if (seen.add(child.storyId)) { count++; queue.addLast(child) }
        }
        return count
    }
    fun reference(p: JsonObject): RawRecord = RawRecord.read(space,"plants",p.toString())
    fun origin(p: JsonObject) = p.storyEnum<PlantOriginName>("origin","Purchased")!!
    fun raised(p: JsonObject) = p.tolerantStoryEnum<RaisedName>("raisedAs")?.name
}

/** The public story never receives a purchase price, the name of a recipient or the owner's private records. */
data class StoryIdentity(val id: String, val name: String, val nickname: String?, val botanical: String?,
                         val coverId: String?, val status: String, val livesElsewhere: Boolean,
                         val pottedTogether: Boolean, val leftBecause: String?) {
    val inCollection get() = status == "Active" && !livesElsewhere && !pottedTogether
}

data class StoryFamilyNode(val plant: StoryIdentity,val generation: Int?,val cross: StoryCross?,
                           val livesWith: String?,val tile: FamilyTile,val below: Int = 0,val guessBelow: Boolean = false)
data class FamilyTile(val number: String?,val count: Int,val favourite: Boolean,val inQuarantine: Boolean,
                      val showDormant: Boolean,val spare: String?)
data class StoryCross(val id: String,val pollenName: String,val fullName: String)
data class StoryBatch(val id: String,val name: String,val type: String,val stage: String,val startedOn: LocalDate,
                      val coverId: String?,val parentName: String?,val remaining: Int,val number: String?,val botanical: String?,
                      val startedCount: Int,val daysToRoot: Int?,val medium: String,val dormant: Boolean,val spareAvailable: Int) {
    fun daysSinceStart(today: LocalDate): Int = startedOn.daysUntil(today).coerceAtLeast(0)
}
data class PlantFamilyPage(val focus: StoryFamilyNode, val ancestors: List<StoryFamilyNode>,val moreAbove: Boolean,
                          val siblings: List<StoryFamilyNode>,val children: List<StoryFamilyNode>,val growing: List<StoryBatch>,
                          val pollenPlants: List<StoryFamilyNode>,val pollenGrowing: List<StoryBatch>) {
    val showsEmptyActions get() = ancestors.isEmpty() && siblings.isEmpty() && children.isEmpty() && growing.isEmpty() &&
        pollenPlants.isEmpty() && pollenGrowing.isEmpty()
}

internal fun JsonObject.storyCount(name: String, default: Int = 0) = get(name)?.takeUnless { it == JsonNull }?.jsonPrimitive?.content?.toInt() ?: default
internal fun JsonObject.stage() = storyEnum<PropagationStage>("stage","Started")!!
internal fun JsonObject.batchType() = storyEnum<PropagationType>("type","Cutting")!!
internal fun JsonObject.activeBatch() = stage() !in setOf("Done","Failed")
internal fun JsonObject.remaining() = storyCount("initialCount",1) - storyCount("pottedUpCount") -
    storyCount("failedCount") - storyCount("givenAwayCount") - storyCount("splitOffCount")

internal fun PlantHistorySnapshot.family(id: String): PlantFamilyPage? {
    val focus = plantById[guid(id)] ?: return null
    val book = breeding
    val crossById = book.crosses.associateBy { it.raw.key.id }
    val lotById = live("seedLots").associateBy { it.storyId }
    fun cross(batch: JsonObject?) = lotById[batch?.storyId("seedLotId")]?.storyId("crossId")?.let(crossById::get)
    fun node(p: JsonObject,below: Int = 0,guess: Boolean = false): StoryFamilyNode {
        val c = cross(batchById[p.storyId("fromPropagationId")])
        val plant = identity(p)
        val tile = FamilyTile(p.storyString("collectionNumber"),p.storyCount("count",1),p.storyBool("favourite"),
            p.storyDay("quarantinedSince")!=null,plant.inCollection && p.storyDay("dormantSince")!=null,
            p.storyEnum<SpareName>("spare").takeIf { plant.inCollection })
        return StoryFamilyNode(plant, ancestry(p).size.takeIf { it > 0 },
            c?.let { StoryCross(it.raw.key.id,it.pollen.label,it.fullName) },p.storyString("livesWith").storyClean(), tile,below,guess)
    }
    val hidden = kinds["photos"].orEmpty().filter { it.storyString("deletedAt") != null || it.storyBool("isReference") &&
        it.storyEnum<SubjectType>("subjectType","Plant") in setOf("Plant","Propagation") }.mapTo(mutableSetOf()) { it.storyId }
    fun batch(p: JsonObject, origin: String?): StoryBatch {
        val s = subject(p)
        val type = p.batchType()
        val model = Propagation(s.id,nickname=s.nickname,genus=s.genus,species=s.species,cultivar=s.cultivar,
            nameNote=s.nameNote,nameQualifier=s.nameQualifier,type=DotNetEnum.parse(type,PropagationType.entries) ?: PropagationType.Other)
        val day = p.storyDay("startedOn") ?: MIN_DAY
        return StoryBatch(s.id,model.displayName(language),type,p.stage(),day,
            p.storyId("coverPhotoId")?.takeUnless(hidden::contains),origin,p.remaining(),p.storyString("collectionNumber"),
            botanical(s),p.storyCount("initialCount",1)-p.storyCount("splitOffCount"),p.storyDay("rootedOn")?.let { day.daysUntil(it).coerceAtLeast(0) },
            p.storyEnum<GrowingMedium>("medium","Water")!!,p.storyDay("dormantSince")!=null,
            if (p.activeBatch()) p.storyCount("spareCount").coerceIn(0,p.remaining().coerceAtLeast(0)) else 0)
    }
    val above = ancestry(focus)
    val shown = above.take(3).asReversed()
    val children = offspring(focus)
    val siblings = if (above.isEmpty()) emptyList() else byParent[focus.storyId("parentPlantId")].orEmpty()
        .filterNot { it.storyId == focus.storyId }.sortedWith(compareBy(names,::name))
    val pollenPlants = mutableListOf<StoryFamilyNode>()
    val pollenGrowing = mutableListOf<StoryBatch>()
    for (c in live("crosses").mapNotNull { crossById[it.storyId] }.filter { it.raw.data.storyId("pollenParentPlantId") == focus.storyId && !it.self }) {
        val young = book.seedlings(c)
        pollenPlants += young.plants.map { node(it.data) }
        pollenGrowing += young.batches.map { it.data }.filter { it.activeBatch() }.map { batch(it,c.fullName) }
    }
    return PlantFamilyPage(node(focus),shown.mapIndexed { i,p -> node(p,guess=(shown.getOrNull(i+1) ?: focus).storyBool("parentIsGuess")) },
        above.size > 3,siblings.map { node(it) },children.map { node(it,descendants(listOf(it),focus.storyId)) },
        batches.filter { it.storyId("parentPlantId") == focus.storyId && it.activeBatch() }
            .sortedBy { it.storyDay("startedOn") ?: MIN_DAY }.map { batch(it,null) },pollenPlants,pollenGrowing)
}
