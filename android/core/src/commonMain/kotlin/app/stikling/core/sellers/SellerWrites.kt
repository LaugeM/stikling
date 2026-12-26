package app.stikling.core.sellers

import app.stikling.core.plantform.updatedPast
import app.stikling.core.storage.webField
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.model.MIN_INSTANT
import app.stikling.core.model.Plant
import app.stikling.core.model.Propagation
import app.stikling.core.model.RecordReader
import app.stikling.core.plantform.PlantOriginName
import app.stikling.core.plantform.PlantRecordRules
import app.stikling.core.plantform.PlantRow
import app.stikling.core.plantform.formStamp
import app.stikling.core.plantform.formText
import app.stikling.core.propagations.validateBatch
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.setEdits
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.MergeLink
import app.stikling.core.sync.MergeTargets
import app.stikling.core.sync.authoredFirstByCreatedAt
import app.stikling.core.sync.guid
import app.stikling.core.sync.isInferredByCreatedAt
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import io.ktor.util.sha1
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*
import kotlin.uuid.Uuid

enum class SellerKind { Shop, OnlineShop, Person, SwapEvent, Other }

data class SellerChoice(val sellerId: String?, val source: String?, val writes: List<RecordWrite>)
data class AdoptedSellers(val count: Int, val writes: List<RecordWrite>)

/** Pass a snapshot of one collection; apply the returned writes in order under the same collection lock. */
class SellerWrites(
    sellers: List<RawRecord>,
    private val context: WriteContext,
    role: CollectionRole,
) {
    private val byId = sellers.associateBy { it.key.id }
    private val reader = RecordReader(context.zone)
    private val today = context.now.toLocalDateTime(context.zone).date

    init {
        require(context.space.owner == RecordOwner.Collection)
        require(HelperSync.maySend("sellers", "{}", context.createdBy.orEmpty(), role)) { "Only editors can change sellers." }
        require(byId.size == sellers.size)
        sellers.forEach { checkScope(it, "sellers") }
    }

    private val links by lazy {
        MergeTargets(byId.values.map { row ->
            val data = row.data
            MergeLink(row.key.id, instant(data, "createdAt") ?: MIN_INSTANT,
                instant(data, "deletedAt") != null, data.id("mergedIntoId"),
                isInferredByCreatedAt(instant(data, "createdAt")))
        })
    }

    private val liveByName by lazy {
        authoredFirstByCreatedAt(byId.values.filter { instant(it.data, "deletedAt") == null },
            { instant(it.data, "createdAt") }, { it.key.id })
            .groupBy { key(it.data.text("name")) }
    }

    private fun find(id: String?) = links.find(id)?.let(byId::get)
    private fun named(name: String) = liveByName[key(name)]?.firstOrNull()
    private fun from(sellerId: String?, source: String?): String? =
        if (sellerId != null) find(sellerId)?.key?.id
        else clean(source)?.let { named(it) ?: find(idFor(it)) }?.key?.id

    private fun checkScope(row: RawRecord, kind: String) {
        require(row.key.space == context.space && row.key.kind == kind) { "A record belongs to the requested collection and kind." }
    }

    private fun inOrder(rows: List<RawRecord>, kind: String): List<RawRecord> {
        require(rows.distinctBy { it.key }.size == rows.size)
        rows.forEach { checkScope(it, kind) }
        return rows.sortedBy { it.key.id }
    }

    private fun live(rows: List<RawRecord>, kind: String) =
        inOrder(rows, kind).filter { instant(it.data, "deletedAt") == null }

    // Fields are read in any letter case, the last spelling, as the pages and Core read them
    private fun JsonObject.text(name: String): String? {
        val token = webField(name) ?: return null
        if (token == JsonNull) return null
        return requireNotNull(token.string) { "The stored field $name is not text." }
    }

    private fun JsonObject.id(name: String) = text(name)?.let { requireNotNull(guid(it)) { "The stored field $name is not an id." } }
    private fun instant(data: JsonObject, name: String) = data.text(name)?.let {
        requireNotNull(timestamp(it, context.zone)) { "The stored date $name cannot be read." }
    }

    /**
     * The cleaned text determines the id unless a different or deleted seller already holds it. A form that compares the
     * seller by its id says which form it is, so [form] and the text give the same id every time the form is saved.
     */
    fun choose(text: String?, kindIfNew: SellerKind, currentId: String? = null, form: String? = null): SellerChoice {
        val name = clean(text) ?: return SellerChoice(null, null, emptyList())
        val old = find(currentId)?.takeIf { key(it.data.text("name")) == key(name) } ?: named(name)
        if (old != null) return SellerChoice(old.key.id, old.data.text("name"), emptyList())
        val stable = idFor(name)
        val id = listOfNotNull(stable, form?.let { idFor("$name\n$it") }).firstOrNull { it !in byId }
            ?: requireNotNull(guid(context.newId())).also { require(it !in byId) }
        return SellerChoice(id, name, listOf(RecordWrite.New(newSeller(id, name, kindIfNew))))
    }

    /**
     * Adopt legacy sources without touching the plants and propagations they were read from. A record with a field that
     * can't be read is passed over, so it doesn't keep the others from their sellers.
     */
    fun adoptSources(plants: List<RawRecord>, propagations: List<RawRecord>): AdoptedSellers {
        val names = linkedMapOf<String, Pair<String, SellerKind>>()
        for (row in inOrder(plants, "plants") + inOrder(propagations, "propagations")) {
            val wanted = readable { unadopted(row) } ?: continue
            val nameKey = DotNetText.ignoreCaseKey(wanted.first)
            if (nameKey !in names) names[nameKey] = wanted
        }
        // A seller whose date of deletion can't be read may well be on the list, so its name counts as taken
        val taken = byId.values.mapNotNullTo(mutableSetOf()) { row ->
            if (readable { instant(row.data, "deletedAt") } != null) null else readable { key(row.data.text("name")) }
        }
        val writes = names.mapNotNull { (key, wanted) ->
            val (name, kind) = wanted
            val id = idFor(name)
            if (id in byId || key in taken) null else RecordWrite.New(newSeller(id, name, kind, formStamp(SyncRules.adoptedAt)))
        }
        return AdoptedSellers(writes.size, writes)
    }

    /** The name a plant or propagation without a seller has written, and the kind a new seller of it gets. */
    private fun unadopted(row: RawRecord): Pair<String, SellerKind>? {
        val data = row.data
        if (instant(data, "deletedAt") != null || data.id("sellerId") != null) return null
        val name = clean(data.text("source")) ?: return null
        return name to if (row.key.kind == "plants") guess(origin(data)) else SellerKind.Other
    }

    // A field that isn't what it should be fails with IllegalArgumentException, here and in what reads the enums
    private fun <T> readable(read: () -> T): T? = try {
        read()
    } catch (_: IllegalArgumentException) {
        null
    }

    fun update(id: String, name: String?, kind: SellerKind, notes: String?,
               plants: List<RawRecord>, propagations: List<RawRecord>): List<RecordWrite> {
        val seller = requireDirect(id)
        val cleaned = requireNotNull(clean(name)) { "A seller needs a name." }
        val renamed = seller.data.text("name") != cleaned
        val changes = buildMap {
            if (renamed) put("name", JsonPrimitive(cleaned))
            if (storedKind(seller.data) != kind) put("kind", JsonPrimitive(kind.name))
            val note = formText(notes)
            if (note != seller.data.text("notes")) put("notes", JsonPrimitive(note))
        }
        return buildList {
            add(change(seller, changes))
            if (renamed) addAll(relink(seller.key.id, seller.key.id, cleaned, plants, propagations))
        }
    }

    fun merge(fromId: String, intoId: String, plants: List<RawRecord>, propagations: List<RawRecord>): List<RecordWrite> {
        val from = requireDirect(fromId)
        val into = requireDirect(intoId)
        require(from.key != into.key) { "A seller cannot be merged into itself." }
        require(clean(from.data.text("name")) != null) { "A seller needs a name to save a merge." }
        val writes = relink(from.key.id, into.key.id, into.data.text("name"), plants, propagations).toMutableList()
        val edit = change(from, if (from.data.id("mergedIntoId") != into.key.id)
            mapOf("mergedIntoId" to JsonPrimitive(into.key.id)) else emptyMap())
        writes += edit
        val merged = from.edit(edit.edits)
        if (instant(merged.data, "deletedAt") == null) writes += change(merged, emptyMap(), deleting = true)
        return writes
    }

    fun delete(id: String, plants: List<RawRecord>, propagations: List<RawRecord>): List<RecordWrite> {
        val target = requireNotNull(guid(id))
        val seller = find(target)?.takeIf { it.key.id == target } ?: return emptyList()
        val name = seller.data.text("name") ?: ""
        return buildList {
            addAll(relink(target, null, null, plants, propagations))
            if (instant(seller.data, "deletedAt") == null) add(change(seller, emptyMap(), deleting = true))
            // The deletion is valid even when a legacy blank name cannot create a valid stand-in.
            if (clean(name) == null) return@buildList
            val stable = idFor(name)
            if (stable != target && stable !in byId) {
                val standIn = newSeller(stable, name, SellerKind.Shop)
                add(RecordWrite.New(standIn))
                add(change(standIn, emptyMap(), deleting = true))
            }
        }
    }

    private fun requireDirect(id: String): RawRecord {
        val canonical = requireNotNull(guid(id))
        return requireNotNull(find(canonical)?.takeIf { it.key.id == canonical }) { "This seller is gone." }
    }

    private fun relink(source: String, target: String?, name: String?,
                       plants: List<RawRecord>, propagations: List<RawRecord>): List<RecordWrite> = buildList {
        for (row in live(plants, "plants") + live(propagations, "propagations")) {
            val data = row.data
            val linked = data.id("sellerId")
            val resolved = if (target == null) find(linked)?.key?.id else from(linked, data.text("source"))
            if (resolved != source) continue
            val text = data.text("source")
            if (target != null && target == linked && name == text) continue
            if (!canSave(row)) continue
            val changes = buildMap {
                if (linked != target) put("sellerId", JsonPrimitive(target))
                if (target != null && text != name) put("source", JsonPrimitive(name))
            }
            add(change(row, changes))
        }
    }

    // Leave previously invalid records unchanged as TrySaveAsync does. An unreadable record is not an invalid edit.
    private fun canSave(row: RawRecord): Boolean {
        val plant = row.key.kind == "plants"
        val view = sellerValidationView(row.data, plant)
        // Core reads a field in any letter case, and the name rules below ask for the exact spelling
        val d = JsonObject(view + listOf("nickname", "genus", "species")
            .mapNotNull { name -> view.webField(name)?.let { name to it } })
        strictSaveFields(d, plant)
        if (plant) {
            requireNotNull(reader.decode<Plant>(d))
            require(PlantRecordRules.readable(d))
            return PlantRecordRules.valid(PlantRow(d), row.key.id, today)
        }
        val batch = requireNotNull(reader.decode<Propagation>(d))
        val counts = listOf(batch.pottedUpCount, batch.failedCount, batch.givenAwayCount, batch.splitOffCount)
        if (counts.any { it < 0 } || batch.initialCount < 1 || counts.sumOf { it.toLong() } > batch.initialCount)
            return false
        // Parse formats before the domain validation so a malformed value does not silently skip a write.
        val normalized = d.toMutableMap()
        batch.nameQualifier?.let { normalized["nameQualifier"] = JsonPrimitive(it.name) }
        return try { validateBatch(JsonObject(normalized), batch, false, today); true }
        catch (_: IllegalArgumentException) { false }
    }

    private fun strictSaveFields(d: JsonObject, plant: Boolean) {
        val integer = if (plant) listOf("dryWeightGrams","wateredWeightGrams","count","quarantineDays","transitionCheckWeeks","waterAt")
            else listOf("seedsGerminated","spareCount")
        integer.forEach { k -> d[k]?.takeUnless { it == JsonNull }?.let {
            require(it is JsonPrimitive && !it.isString && it.intOrNull != null) { "Unreadable number: $k." }
        } }
        val days = if (plant) listOf("rootsWashedOn","firstWaterRootOn","firstNewLeafOn","dormantSince","quarantinedSince","transitionSince")
            else listOf("firstGerminatedOn","rootedOn","firstRootOn","firstLeafOn","dormantSince")
        days.forEach { k -> d.text(k)?.let(LocalDate::parse) }
        d.text("collectionNumber")
        if (plant) listOf("parentPlantId","pottedWithPlantId","innerPotId","outerPotId").forEach { d.id(it) }
    }

    private fun change(row: RawRecord, changes: Map<String, JsonElement>, deleting: Boolean = false): RecordWrite.Edit {
        val data = row.data
        instant(data, "updatedAt")
        val next = JsonPrimitive(updatedPast(data, context))
        val values = changes.toMutableMap()
        if (!deleting && (instant(data, "createdAt") ?: MIN_INSTANT) == MIN_INSTANT)
            values["createdAt"] = JsonPrimitive(formStamp(context.now))
        values["updatedAt"] = next
        if (deleting) values["deletedAt"] = next
        return RecordWrite.Edit(row.key, values.flatMap { (key, value) -> data.setEdits(key, value) })
    }

    private fun newSeller(id: String, name: String, kind: SellerKind, stamp: String = formStamp(context.now)): RawRecord {
        require(clean(name) != null)
        return RawRecord.read(context.space, "sellers", buildJsonObject {
            put("name", name); put("kind", kind.name); put("notes", JsonNull); put("mergedIntoId", JsonNull)
            put("id", id); put("createdAt", stamp); put("updatedAt", stamp); put("deletedAt", JsonNull)
        }.toString())
    }

    private fun storedKind(data: JsonObject): SellerKind {
        val token = data.webField("kind") ?: return SellerKind.Shop
        return token.string?.let { DotNetEnum.parse(it, SellerKind.entries) } ?: SellerKind.Other
    }

    private fun origin(data: JsonObject): PlantOriginName {
        val token = data.webField("origin") ?: return PlantOriginName.Purchased
        return sellerPlantOrigin(token)
    }

    /** `SellerName.Guess`: what kind of seller a new name is, from how the plant was got. */
    private fun guess(origin: PlantOriginName) = when (origin) {
        PlantOriginName.Purchased -> SellerKind.Shop
        PlantOriginName.Gift, PlantOriginName.Swap -> SellerKind.Person
        else -> SellerKind.Other
    }

    /** [choose] for a plant that was got in the way [origin] says. */
    fun chooseFor(text: String?, origin: String, currentId: String? = null): SellerChoice =
        choose(text, guess(DotNetEnum.parse(origin, PlantOriginName.entries) ?: PlantOriginName.Unknown), currentId)

    /** `SellerList.For`: the seller a plant points at, or its written source leads to. */
    internal fun sellerId(sellerId: String?, source: String?): String? = from(sellerId, source)

    /** `SellerList.For`: the name of the seller a plant points at, or its written source leads to. */
    fun nameFor(sellerId: String?, source: String?): String? = from(sellerId, source)?.let { byId[it]?.data?.text("name") }

    private fun key(text: String?) = clean(text)?.let(DotNetText::ignoreCaseKey)

    private fun clean(text: String?): String? {
        if (text == null) return null
        return buildString {
            var gap = false
            for (c in text) if (DotNetText.isWhiteSpace(c)) gap = isNotEmpty() else {
                if (gap) append(' ')
                append(c)
                gap = false
            }
        }.ifEmpty { null }
    }

    // NameBasedId.For is UUID v5. Invariant simple lowercasing never expands dotted I or chooses final sigma.
    private fun idFor(name: String): String {
        val lower = name.split('\u0130').joinToString("\u0130") { DotNetText.lower(it) }
        val namespace = Uuid.parse("6f3c1f0e-8a52-4d6b-9b8e-2d4a7c1e5f93").toByteArray()
        val bytes = sha1(namespace + ("seller:" + lower).encodeToByteArray()).copyOf(16)
        bytes[6] = (bytes[6].toInt() and 15 or 0x50).toByte()
        bytes[8] = (bytes[8].toInt() and 63 or 0x80).toByte()
        return Uuid.fromByteArray(bytes).toString()
    }
}
