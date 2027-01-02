package app.stikling.core.compare

import app.stikling.core.model.*
import app.stikling.core.names.*
import app.stikling.core.measurements.*
import app.stikling.core.plantform.PlantRecordRules
import app.stikling.core.plantform.SpareName
import app.stikling.core.plantform.PlantActionWrites
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.*
import app.stikling.core.today.*
import app.stikling.core.wishes.*
import kotlinx.serialization.json.*

/** A friend contributes only public display fields. The list is never saved or sent by this package. */
data class CompareName(val name: String, val genus: String? = null, val species: String? = null, val cultivar: String? = null)
enum class CompareSpare { None, Cuttings, CuttingsToSpare, UpForSwap }
data class TheirPlant(val named: CompareName, val spare: CompareSpare = CompareSpare.None,
    val count: Int = 0, val stage: String? = null, val propagation: Boolean = false, val coverId: String? = null)
data class TheirList(val title: String? = null, val plants: List<TheirPlant> = emptyList(),
    val wishes: List<CompareName> = emptyList(), val wishlistShared: Boolean = false, val contact: String? = null,
    val unread: List<String> = emptyList())
enum class CompareMatch { Exact, Close }
data class ForYou(val plant: TheirPlant, val wishId: String, val match: CompareMatch)
data class ForThem(val id: String, val name: CompareName, val display: String, val coverId: String?, val propagation: Boolean,
    val wish: CompareName, val match: CompareMatch, val spare: Boolean, val mayMark: Boolean,
    val cuttingsToSpare: Boolean = propagation) {
    val href get() = (if (propagation) "propagations/" else "plants/") + id
}
data class FriendComparison(val forYou: List<ForYou>, val forThem: List<ForThem>, val more: List<TheirPlant>) {
    val nothingMatches get() = forYou.isEmpty() && forThem.isEmpty()

    /** A friend can list a wish twice. Either row authorises only the same local plant
     * for the same wish; never switch to a new match or mark it twice after a pull. */
    fun markablePlantFor(tapped: ForThem): ForThem? = forThem.firstOrNull {
        it.id == tapped.id && it.mayMark && !it.spare && it.wish == tapped.wish
    }
}

/** Injects translated phrases from the Android resources. Plurals use the quantity given by the caller. */
fun interface ComparePhrase {
    fun get(name: String, count: Int?, args: List<String>): String
}
fun ComparePhrase.words(name: String, vararg args: String) = get(name, null, args.toList())
fun ComparePhrase.quantity(name: String, n: Int, vararg args: String) = get(name, n, listOf(n.toString()) + args)
fun TheirPlant.spareText(w: ComparePhrase): String? = when (spare) {
    CompareSpare.None -> null
    CompareSpare.UpForSwap -> w.words("SwapMarkUpForSwap")
    CompareSpare.CuttingsToSpare -> w.words("SwapMarkCuttings")
    CompareSpare.Cuttings -> if (stage == null) w.quantity("CanSpareNoStage",count)
        else w.quantity("CanSpare",count,w.words("SwapStage" + when (stage) {
            "Rooted", "Rooting" -> stage
            else -> "Started"
        }))
}
fun FriendComparison.counts(w: ComparePhrase) = w.quantity("ForYouCount",forYou.size) + " · " + w.quantity("ForThemCount",forThem.size)
fun ForYou.difference(w: ComparePhrase) = if (match == CompareMatch.Exact) null else
    PlantNames.cultivar(plant.named.cultivar)?.let { w.words("DifferenceTheirs", "'$it'") } ?: w.words("DifferenceTheirsNone")
fun ForThem.difference(w: ComparePhrase) = if (match == CompareMatch.Exact) null else
    PlantNames.cultivar(name.cultivar)?.let { w.words("DifferenceYours", "'$it'") } ?: w.words("DifferenceYoursNone")
fun FriendComparison.reply(w: ComparePhrase) = buildString {
    appendLine(w.words("ReplyHello")); appendLine()
    if (nothingMatches) { appendLine(w.words("ReplyWouldYouSwap")); appendLine() }
    if (forYou.isNotEmpty()) {
        appendLine(w.words("ReplyCouldIHave"))
        for (row in forYou) {
            val spare = row.plant.spareText(w)?.lowercase()
            appendLine("- " + row.plant.named.name + (spare?.let { ", $it" } ?: ""))
        }
        appendLine()
    }
    if (forThem.isNotEmpty()) {
        appendLine(w.words("ReplyICouldOffer"))
        for (row in forThem) appendLine("- " + row.display)
        appendLine()
    }
    append(w.words("KeptInStikling"))
}

private val samplePlants = setOf("7db60cf3-d06e-457c-a97c-ff19251aa1a5","12144010-7f4f-46b1-a1d8-375e6e9f8b84")
private val sampleBatches = setOf("dcb06f2f-8458-4ffe-bcb0-98dcecfaa774","3a2b6072-d59d-48ef-a2b8-9a0509697dd4")
internal fun JsonObject.countField(key: String, default: Int = 0) = webField(key)?.takeUnless { it == JsonNull }?.jsonPrimitive?.content?.toInt() ?: default
internal fun <E: Enum<E>> JsonObject.enumField(key: String, entries: List<E>, default: E? = null): E? {
    val p = webField(key)?.takeUnless { it == JsonNull } ?: return default
    val token = p.jsonPrimitive.content
    return DotNetEnum.parse(token, entries, true) ?: run { require(token.toIntOrNull() != null) { "Invalid $key." }; null }
}
internal fun RawRecord.webId() = requireNotNull(data.idAt("id"))
internal fun RawRecord.subjectModel(batch: Boolean): Subject = data.let { o ->
    val q = o.webField("nameQualifier").string?.let { DotNetEnum.parse(it,NameQualifier.entries) }
    if (batch) Propagation(id=webId(),nickname=o.text("nickname"),genus=o.text("genus"),species=o.text("species"),
        cultivar=o.text("cultivar"),nameQualifier=q,nameNote=o.text("nameNote"), type=o.enumField("type",PropagationType.entries,PropagationType.Cutting) ?: PropagationType.Other)
    else Plant(id=webId(),nickname=o.text("nickname"),genus=o.text("genus"),species=o.text("species"),
        cultivar=o.text("cultivar"),nameQualifier=q,nameNote=o.text("nameNote"))
}
private fun JsonObject.comparisonName(field: String) = CompareName(text(field).orEmpty(),text("genus"),
    text("species").takeUnless { webField("nameQualifier").string?.let { token-> DotNetEnum.parse(token,NameQualifier.entries) } in listOf(NameQualifier.Sp,NameQualifier.Unknown) },text("cultivar"))
private data class NamedRow(val id: String,val name: CompareName,val display: String,val cover: String?,val batch: Boolean,val spare: Boolean,val cuttingsToSpare: Boolean)
private fun RawRecord.activeSubject(batch: Boolean,language: String): NamedRow? {
    val o = data
    val id = webId()
    if (o.text("deletedAt") != null) return null
    if (batch) {
        if (id in sampleBatches || o.enumField("stage",PropagationStage.entries,PropagationStage.Started) in listOf(PropagationStage.Done,PropagationStage.Failed)) return null
    } else if (id in samplePlants || o.enumField("status",PlantStatus.entries,PlantStatus.Active) != PlantStatus.Active ||
        o.idAt("pottedWithPlantId") != null || o.bool("livesElsewhere") == true) return null
    val spare = if (batch) o.countField("spareCount") > 0 && o.countField("initialCount",1) >
        o.countField("pottedUpCount")+o.countField("failedCount")+o.countField("givenAwayCount")+o.countField("splitOffCount")
    else o.webField("spare")?.let { it != JsonNull } == true
    return NamedRow(id,o.comparisonName("nickname"),subjectModel(batch).displayName(language),o.idAt("coverPhotoId"),batch,spare,
        batch || o.webField("spare").string?.let { DotNetEnum.parse(it, SpareName.entries) } == SpareName.CuttingsToSpare)
}
private data class MatchSide(val g: String,val s: String,val c: String,val text: String?)

/** The first match in source order; among equally good plants the first offered one wins. */
private class NameIndex<T> {
    private data class Pick<T>(val index: Int, val item: T, val spare: Boolean)
    private val byKey = mutableMapOf<Triple<String,String,String>, Pick<T>>()
    private val bySpecies = mutableMapOf<Pair<String,String>, Pick<T>>()
    private val byText = mutableMapOf<String, Pick<T>>()

    fun add(side: MatchSide, value: T, index: Int, wanted: Boolean, spare: Boolean = false) {
        val pick = Pick(index, value, spare)
        fun <K> keep(map: MutableMap<K, Pick<T>>, key: K) {
            val first = map[key]
            if (first == null || !first.spare && spare) map[key] = pick
        }
        if (side.g.isNotEmpty()) {
            keep(byKey, Triple(side.g, side.s, side.c))
            if (side.s.isNotEmpty()) keep(bySpecies, side.g to side.s)
        }
        if (!wanted || side.g.isEmpty()) side.text?.let { keep(byText, it) }
    }

    fun wanting(have: MatchSide): Pair<T,CompareMatch>? {
        val byBotanical = byKey[Triple(have.g, have.s, have.c)]
        val byNickname = have.text?.let(byText::get)
        val first = if (byBotanical != null && (byNickname == null || byBotanical.index < byNickname.index))
            byBotanical else byNickname
        return first?.let { it.item to CompareMatch.Exact }
            ?: bySpecies[have.g to have.s]?.let { it.item to CompareMatch.Close }
    }

    private fun exact(want: MatchSide) = if (want.g.isEmpty()) want.text?.let(byText::get)
        else byKey[Triple(want.g, want.s, want.c)]
    fun has(want: MatchSide) = exact(want) != null
    fun best(want: MatchSide): Pair<T,CompareMatch>? = exact(want)?.let { it.item to CompareMatch.Exact }
        ?: bySpecies[want.g to want.s]?.let { it.item to CompareMatch.Close }
}
private fun CompareName.side(dictionary: PlantDictionary): MatchSide {
    fun clean(value: String?) = value?.let(DotNetText::trim)?.takeIf(String::isNotEmpty)?.let(DotNetText::lower)
    val (g,s) = dictionary.current(genus,species)
    return MatchSide(clean(g).orEmpty(),clean(s).orEmpty(),clean(PlantNames.cultivar(cultivar)).orEmpty(),clean(name))
}

/** Reads the three personal stores once. Rebuild only this side after a sync. */
class FriendCompareLoader(private val store: RecordStore, private val space: RecordSpace) {
    suspend fun load(language: String, role: CollectionRole): MyCompareList =
        MyCompareList(space, listOf("wishes","plants","propagations").flatMap { store.list(space,it) }, language, role)
}
class MyCompareList(private val space: RecordSpace, private val rows: List<RawRecord>, private val language: String, val role: CollectionRole) {
    init { require(space.owner == RecordOwner.Collection && rows.all { it.key.space == space && it.key.kind in listOf("wishes","plants","propagations") }) }
    val mayEdit get() = role == CollectionRole.Editor
    fun compare(friend: TheirList, dictionary: PlantDictionary = PlantDictionary.Empty): FriendComparison {
        val wishes = rows.filter { it.key.kind == "wishes" && it.data.text("deletedAt") == null && it.data.text("gotOn") == null }
            .map { it.webId() to it.data.comparisonName("name").side(dictionary) }
        val sources = listOf("plants","propagations").flatMap { k -> rows.filter { it.key.kind == k }.mapNotNull { it.activeSubject(k=="propagations",language) } }
            .map { it to it.name.side(dictionary) }
        val wanted = NameIndex<String>()
        wishes.forEachIndexed { index, (id, side) -> wanted.add(side, id, index, wanted = true) }
        val mine = NameIndex<NamedRow>()
        val plants = NameIndex<NamedRow>()
        sources.forEachIndexed { index, (row, side) ->
            mine.add(side, row, index, wanted = false, spare = row.spare)
            if (!row.batch) plants.add(side, row, index, wanted = false)
        }
        val theirSides = friend.plants.map { it.named.side(dictionary) }
        val found = friend.plants.mapIndexedNotNull { i, p ->
            val side = theirSides[i]
            val unnamed = if(language.startsWith("da",true)) "Plante uden navn" else "Unnamed plant"
            if(side.g.isEmpty() && p.named.name.trim().equals(unnamed,true)) return@mapIndexedNotNull null
            val hit = wanted.wanting(side) ?: return@mapIndexedNotNull null
            ForYou(p,hit.first,hit.second)
        }.sortedBy { if(it.plant.spare != CompareSpare.None) 0 else 1 + it.match.ordinal }
        val theirs = friend.wishes.mapNotNull { wish ->
            val (p,m) = mine.best(wish.side(dictionary)) ?: return@mapNotNull null
            ForThem(p.id,p.name,p.display,p.cover,p.batch,wish,m,p.spare,!p.batch && !p.spare,p.cuttingsToSpare)
        }.sortedWith(compareByDescending<ForThem> { it.spare }.thenBy { it.match })
        val matched = found.mapTo(mutableSetOf()) { it.plant }
        val more = friend.plants.filterIndexed { i, p -> p !in matched && !plants.has(theirSides[i]) }
            .sortedBy { it.spare == CompareSpare.None }
        return FriendComparison(found,theirs,more)
    }
    fun addWish(plant: TheirPlant, ctx: WriteContext): RecordWrite {
        require(mayEdit && ctx.space == space)
        val n = plant.named
        val g = n.genus?.let(DotNetText::trim)?.takeIf(String::isNotEmpty)
        return WishWrites.create(WishForm(genus=g,species=n.species?.trim()?.takeIf { g!=null && it.isNotEmpty() },
            cultivar=n.cultivar?.trim()?.takeIf { g!=null && it.isNotEmpty() },name=n.name.trim().takeIf { g==null }),ctx,role)
    }
    fun markForSwap(match: ForThem, ctx: WriteContext): List<RecordWrite> {
        require(mayEdit && ctx.space == space && match.mayMark && !match.propagation)
        val current = rows.firstOrNull { it.key.kind == "plants" && it.webId() == match.id } ?: return emptyList()
        if (current.activeSubject(false,language)?.spare != false) return emptyList()
        // The shared rule takes canonical spellings. Feed it a projection, then translate
        // only its explicit field edits back to the original winning spelling.
        // updatedAt is special: RecordStamp needs the exact camelCase member,
        // whereas the web deserializer takes the last case-insensitive spelling.
        require(current.key.id==current.webId()) { "Ambiguous plant key." }
        val known=(PlantRecordRules.changeable + setOf("id","createdAt","updatedAt","deletedAt","spare")).associateBy { it.lowercase() }
        val stampFields=current.data.entries.filter { it.key.isWebField("updatedAt") }
        val stamp=stampFields.maxByOrNull {
            requireNotNull(timestamp(it.value.string,ctx.zone)) { "Invalid plant update stamp." }
        }?.value
        val view=buildJsonObject {
            for ((k,v) in current.data) put(known[k.lowercase()] ?: k,v)
            // Advance from the newest known version, even if a shadow spelling
            // is newer than the one the web reads. Retain the shared rule for a clock that is behind.
            if(stamp!=null) put("updatedAt",stamp)
        }
        val source=RawRecord.read(space,"plants",view.toString())
        return PlantActionWrites.setSpare(listOf(source),"UpForSwap",role,ctx).map { plan ->
            val edit=plan as RecordWrite.Edit
            val translated=edit.edits.flatMap { e->
                require(e is JsonEdit.Set && e.path.size==1)
                val standard=(e.path.single() as JsonStep.Field).name
                val spellings=if(standard=="updatedAt")
                    // Touch only this logical timestamp, keeping every existing
                    // spelling. Include the canonical key if it was missing.
                    (stampFields.map { it.key }+standard).distinct()
                else listOf(current.data.keys.lastOrNull { it.isWebField(standard) } ?: standard)
                spellings.map { JsonEdit.Set(listOf(JsonStep.Field(it)),e.value) }
            }
            RecordWrite.Edit(current.key,translated)
        }
    }
}
