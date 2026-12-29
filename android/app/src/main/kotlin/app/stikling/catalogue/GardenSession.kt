package app.stikling.catalogue

import app.stikling.ActiveRecords
import app.stikling.core.feeds.*
import app.stikling.core.edits.EditAnswers
import app.stikling.core.storage.isDeleted
import app.stikling.core.storage.isDeletedByNameOnly
import app.stikling.core.storage.webField
import app.stikling.core.sync.guid
import app.stikling.core.sync.latestSettings
import app.stikling.core.settings.SettingsReader
import app.stikling.core.settings.DateStyle
import app.stikling.storage.saveWrites
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import java.util.UUID
import kotlin.time.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.LocalDate
import app.stikling.core.stock.SupplyTakeoff
import kotlinx.serialization.json.*

internal data class GardenData(
    val feeds: FeedPage? = null,
    val products: List<FeedProductCard> = emptyList(),
    val recipes: FeedRecipePage? = null,
    val soil: SoilMixPage? = null,
    val dateStyle: DateStyle = DateStyle.DayFirst,
)

internal fun JsonObject.value(name: String): JsonElement? =
    webField(name)
internal fun JsonObject.txt(name: String) = (value(name) as? JsonPrimitive)?.contentOrNull.orEmpty()
internal fun JsonObject.rows(name: String): List<JsonObject> {
    val items=value(name)?.takeUnless { it == JsonNull } ?: return emptyList()
    return items.jsonArray.filterNot { it == JsonNull }.map { it.jsonObject }
}
/** A draft, never a stored row. Write the exact name last, which is the version webField reads.
 * Unknown keys that happen to look like the name in Kotlin are not removed. */
internal fun JsonObject.with(name: String, value: JsonElement) = JsonObject((this - name) + (name to value))

/** One saved request owns a stable series of IDs, including the two parts of a new soil batch. */
internal fun requestId(request: String, index: Int = 0): String =
    if (index == 0) UUID.fromString(request).toString()
    else UUID.nameUUIDFromBytes(("$request:$index").toByteArray(Charsets.UTF_8)).toString()

/** Only state for the UI, never part of a record to sync. A bottle can have a notice without a stock sheet. */
internal data class GardenSave(val nextSheet: JsonObject? = null, val mixNotice: JsonObject? = null)

internal class GardenGone : IllegalStateException()
internal open class GardenChanged : IllegalStateException()
internal class GardenStockRecorded : GardenChanged()
internal class GardenStockUncertain : GardenChanged()

internal class GardenSession(
    val owner: ActiveRecords, private val store: RecordStore, private val clock: Clock,
    val zone: TimeZone, private val current: () -> Boolean, private val changed: () -> Unit,
) {
    val role = if (owner.canEdit) CollectionRole.Editor else owner.role ?: CollectionRole.Viewer
    private fun checkOwner() { check(current()) { "Collection changed." } }

    suspend fun load(page: FeedCatalogue, language: String, labels: FeedScreenLabels, soilNames: List<String>): GardenData {
        checkOwner()
        val loader = FeedScreenLoader(store,owner.space,zone)
        val data = when (page) {
            FeedCatalogue.Feed -> GardenData(feeds = loader.feeds(language,role,labels))
            FeedCatalogue.Product -> GardenData(products = loader.products(language,role,labels))
            FeedCatalogue.TreatmentRecipe -> GardenData(recipes = loader.recipes(language,role,labels))
            FeedCatalogue.SoilMix -> GardenData(soil = SoilMixPageLoader.load(store,owner.space,role,language,zone,soilNames))
            else -> error("Not a catalogue page")
        }
        val preferences=SettingsReader(store.latestSettings(owner.person,zone)?.data)
        val dates=preferences.choice("dates",DateStyle.entries) ?: DateStyle.DayFirst
        checkOwner()
        return data.copy(dateStyle=dates)
    }

    /** No ID-only cross-collection lookups; construction of writes takes place inside the same pull lock as save. */
    inner class Transaction(val context: WriteContext) {
        val feed = FeedScreenActions(context,role)
        val soil = SoilMixPageActions(context,role)
        var broughtBack: RecordKey? = null
            private set
        suspend fun find(kind: String, id: String) = store.find(RecordKey(owner.space,kind,requireNotNull(guid(id))))
        /** A crash can hide the success from the form. An identical saved record is a receipt;
         * a changed or removed one is never overwritten or reported as success for this draft. */
        suspend fun newOrReceipt(page: FeedCatalogue, write: RecordWrite): List<RecordWrite> {
            val fresh = (write as RecordWrite.New).record
            require(fresh.key.space == owner.space && fresh.key.kind == page.kind)
            val previous = store.find(fresh.key) ?: return listOf(write)
            if (previous.data.value("deletedAt").let { it != null && it != JsonNull }) throw GardenGone()
            if (CatalogueFormEdits.fields(page,previous.data) != CatalogueFormEdits.fields(page,fresh.data))
                throw GardenChanged()
            return emptyList()
        }
        suspend fun saveForm(page: FeedCatalogue, source: JsonObject, answers: EditAnswers, tidy: Boolean = true,
                             ingredientOrigins: List<Int?>? = null,
                             proposed: (RawRecord?) -> RecordWrite): List<RecordWrite> {
            if (source.isEmpty()) return newOrReceipt(page,proposed(null))
            val opened = RawRecord.read(owner.space, page.kind, source.toString())
            val latest = store.find(opened.key)
            val products = if (page == FeedCatalogue.Feed) list("products").map { it.data } else emptyList()
            return CatalogueFormEdits.save(page, opened, latest, answers, context, role, products, tidy, ingredientOrigins, proposed).also { writes ->
                if (writes.any { it is RecordWrite.New && it.record.key == opened.key }) broughtBack = opened.key
            }
        }
        suspend fun live(kind: String, id: String) =
            find(kind,id)?.takeUnless { it.isDeleted() || it.data.isDeletedByNameOnly() } ?: throw GardenGone()
        suspend fun list(kind: String) = store.list(owner.space,kind)
        suspend fun unchanged(kind: String, displayed: JsonObject): RawRecord {
            val row = live(kind,displayed.txt("id"))
            if (row.data != displayed) throw GardenChanged()
            return row
        }
    }

    /** Confirmation comes from the record that is actually in storage, even if an earlier acknowledgement was lost. */
    private suspend fun <T> readSaved(block: suspend Transaction.() -> T): T = store.withPullLock {
        checkOwner(); check(role == CollectionRole.Editor)
        val tx = Transaction(WriteContext(owner.space,clock.now(),zone,createdBy=owner.personId,newId={ error("Read only") }))
        tx.block().also { checkOwner() }
    }

    private fun savedVolume(row: JsonObject, wanted: JsonPrimitive): JsonPrimitive {
        val n = row.value("litres") as? JsonPrimitive ?: throw GardenChanged()
        if (n.content.toBigDecimalOrNull()?.compareTo(wanted.content.toBigDecimal()) != 0) throw GardenChanged()
        return n
    }

    suspend fun saveCan(request: String, source: JsonObject, litres: JsonPrimitive, day: LocalDate, recipe: Boolean,
                        stableStock: Boolean = false): GardenSave {
        val sourceKind = if (recipe) "treatmentRecipes" else "feeds"
        val created = commit(request,"feedMixings") {
            val row=unchanged(sourceKind,source)
            listOf(if (recipe) feed.newBottle(row,litres,day) else feed.newCan(row,litres,day,list("products")))
        }
        return readSaved {
            val saved=live("feedMixings",requestId(request)).data
            if (!saved.txt(if (recipe) "recipeId" else "feedId").equals(source.txt("id"),true)) throw GardenChanged()
            val n = savedVolume(saved,litres)
            val notice = buildJsonObject {
                put("name",saved.txt("feedName")); put("litres",n); put("alreadySaved",!created)
                // A restored form can show a NEW recipe for a can already in the journal.
                // Its acknowledgement and its stock offer must both describe the stored can.
                if (!created) {
                    put("mixedOn",saved.txt("mixedOn"))
                    saved.value("doses")?.let { put("doses",it) }
                }
            }
            val canTraceStock = created || stableStock
            val stock = if (recipe || !canOfferStock(list("supplyEntries"),requestId(request),canTraceStock)) null else {
                val lines = FeedScreenRules.takeoff(saved.rows("doses"),n,list("supplies").map { it.data }).map {
                    stockLine(it.supplyId,it.supplyName,it.doseName,it.amount,it.unit)
                }
                stockOffer("feedMixings",saved,lines,canTraceStock)
            }
            GardenSave(nextSheet=stock,mixNotice=notice)
        }
    }

    suspend fun removeShownMix(request: String, shown: JsonObject, recipe: Boolean, language: String) {
        commit(request) {
            val row = find("feedMixings",shown.txt("id")) ?: return@commit emptyList()
            if (row.data.value("deletedAt").let { it != null && it != JsonNull }) return@commit emptyList()
            if (row.data != shown) throw GardenChanged()
            // The recipe action promises to undo the LAST bottle; feed history also allows
            // an older can to be removed. Recheck the promised record under the write lock.
            if (recipe) {
                val recipeId = guid(shown.txt("recipeId")) ?: throw GardenChanged()
                val newest = FeedScreenLoader(store,owner.space,zone)
                    .recipes(language,role,FeedScreenLabels(emptyList(),"","")).recipes
                    .firstOrNull { guid(it.recipe.txt("id")) == recipeId }?.bottles?.firstOrNull()
                if (newest != shown) throw GardenChanged()
            }
            feed.removeMix(row,list("supplyEntries"))
        }
    }

    /** Delete the batch and return its stock in the same transaction. */
    suspend fun removeShownBatch(request: String, shown: JsonObject, shownMixings: List<JsonObject>?) {
        commit(request) {
            val b = unchanged("soilBatches",shown)
            val all = list("batchMixings")
            // A top-up is an independent record: it need not touch the parent or its timestamp.
            // No snapshot in a legacy sheet is not evidence that the batch had no mixings.
            val snapshot = shownMixings ?: throw GardenChanged()
            val expected = snapshot.associateBy { guid(it.txt("id")) ?: throw GardenChanged() }
            if (expected.size != snapshot.size) throw GardenChanged()
            val actual = all.filter { !it.isDeleted() && guid(it.data.txt("batchId")) == b.key.id }
            if (actual.size != expected.size || actual.any { expected[it.key.id]?.toString() != it.data.toString() })
                throw GardenChanged()
            soil.batch.deleteBatch(b.key.id,b,all,list("supplyEntries"))
        }
    }

    suspend fun saveSoilMixing(request: String, source: JsonObject, batch: JsonObject?, litres: JsonPrimitive,
                               day: LocalDate, language: String, stableStock: Boolean = false): JsonObject? {
        val mixId=source.txt("id")
        val batchId=batch?.txt("id") ?: requestId(request)
        val created = commit(request,if (batch==null) "soilBatches" else "batchMixings") {
            val row=unchanged("soilMixes",source)
            if (batch==null) soil.batch.mix(row,litres,day)
            else {
                val b=unchanged("soilBatches",batch)
                if (!b.data.txt("soilMixId").equals(row.key.id,true)) throw GardenChanged()
                soil.batch.topUp(b.key.id,litres,day,b)
            }
        }
        return readSaved {
            val saved=live("batchMixings",requestId(request,if(batch==null) 1 else 0)).data
            val b=live("soilBatches",batchId)
            if (!saved.txt("batchId").equals(b.key.id,true) || !b.data.txt("soilMixId").equals(mixId,true) ||
                saved.txt("mixedOn")!=day.toString()) throw GardenChanged()
            val n=savedVolume(saved,litres)
            val canTraceStock = created || stableStock
            if (!canOfferStock(list("supplyEntries"),requireNotNull(guid(saved.txt("id"))),canTraceStock)) return@readSaved null
            // Unlike a feed can, a soil mixing stores no ingredients. Never substitute a later recipe.
            val recipe=unchanged("soilMixes",source)
            val page=SoilMixPageLoader.load(store,owner.space,role,language,zone,emptyList())
            val lines=page.stockCheck(SoilMixDraft(recipe.data),n.content).map {
                stockLine(it.supply.id,it.supply.name.orEmpty(),it.what,it.amount,it.supply.unit?.name)
            }
            stockOffer("batchMixings",saved,lines,canTraceStock)
        }
    }

    /** A known deduction (including an undone one) makes this a replay, not an offer to replace it.
     * The stable first ID also recognises a stripped tombstone. Old forms can have a random request. */
    private fun stockClaims(entries: List<RawRecord>, mixingId: String, request: String? = null): List<RawRecord> {
        val first = stockRequest(mixingId)
        return entries.filter { guid(it.data.txt("usedForId")) == mixingId || it.key.id == first || it.key.id == request }
    }

    /** A pre-upgrade measuring sheet might have had a deduction with an unrelated, random ID.
     * A stripped cancellation no longer says which mixing it belonged to. Never guess; this
     * only suppresses an ambiguous replay, not an offer for a new mixing or a modern form.
     * An entry that still says what it was, such as a purchase, was never a deduction. */
    private fun List<RawRecord>.hasUnidentifiedUndo() = any {
        (it.isDeleted() || it.data.isDeletedByNameOnly()) && guid(it.data.txt("usedForId")) == null &&
            it.data.txt("kind") == null
    }

    private fun canOfferStock(entries: List<RawRecord>, mixingId: String, traceable: Boolean) =
        stockClaims(entries,mixingId).isEmpty() && (traceable || !entries.hasUnidentifiedUndo())

    private fun sameDeduction(stored: JsonObject, wanted: JsonObject): Boolean =
        listOf("usedForId", "supplyId").all { guid(stored.txt(it)) == guid(wanted.txt(it)) } &&
            stored.txt("kind") == wanted.txt("kind") &&
            stored.txt("amount").toBigDecimalOrNull()?.compareTo(wanted.txt("amount").toBigDecimal()) == 0

    suspend fun acceptStock(request: String, source: JsonObject, chosen: List<JsonObject>) {
        commit(request) {
            val kind = source.txt("kind")
            require(kind == "feedMixings" || kind == "batchMixings")
            val mixing = live(kind,source.txt("id"))
            if (kind == "batchMixings") live("soilBatches",mixing.data.txt("batchId"))
            // Old forms carried only an id and may contain a quote from a different draft quantity.
            if (source.value("mixing") != mixing.data) throw GardenChanged()
            val lines = chosen.map { line ->
                val supply = live("supplies",line.txt("id"))
                if (line.txt("unit") != FeedScreenRules.stockUnit(supply.data).orEmpty()) throw GardenChanged()
                SupplyTakeoff(supply.key.id,numeric(line.txt("amount")).takeUnless { it == JsonNull }?.jsonPrimitive)
            }
            // The catalogue offers a first takeoff, not an editor for a previous one. In particular
            // a restored form with no checked lines is not permission to return the recorded stock.
            val wanted = feed.acceptTakeoff(mixing.key.id,lines,emptyList(),LocalDate.parse(mixing.data.txt("mixedOn")))
            val entries = list("supplyEntries")
            val claims = stockClaims(entries,mixing.key.id,requestId(request))
            if (claims.isEmpty()) {
                // A pull can deliver the anonymous undo after the replay sheet was shown.
                if (!source.hasStableStockRequest() && entries.hasUnidentifiedUndo()) throw GardenStockUncertain()
                return@commit wanted
            }
            val live = claims.filterNot { it.isDeleted() || it.data.isDeletedByNameOnly() }.associateBy { it.key }
            if (wanted.isNotEmpty() && wanted.size == live.size && wanted.all { write ->
                val next = (write as RecordWrite.New).record
                live[next.key]?.let { sameDeduction(it.data,next.data) } == true
            }) emptyList() else throw GardenStockRecorded()
        }
    }

    /** A copy writes only a new record. The original can have changed elsewhere, since nothing
     * is applied to it. The stable request also identifies the copy on a lost acknowledgement. */
    suspend fun saveSoilCopy(request: String, source: JsonObject, draft: JsonObject, monthAndYear: String) =
        commit(request) {
            // Copy the version the person opened, not a later edit to the original. Append
            // the form fields last so they win over any older casing of a known field.
            // FeedWrites discards all id/stamp spellings and stamps the new record.
            val copy = JsonObject((source - draft.keys) + draft)
            newOrReceipt(FeedCatalogue.SoilMix,soil.saveAsNew(copy,monthAndYear))
        }

    /** True only when this call wrote records; an already committed request is not a new save. */
    suspend fun commit(request: String, creates: String? = null, build: suspend Transaction.() -> List<RecordWrite>): Boolean {
        val (writes, _) = store.saveWrites(isCurrent = { current() && role == CollectionRole.Editor },
            saved = { if (current()) changed() }, gone = ::GardenGone) {
            var counter = 0
            val tx = Transaction(WriteContext(owner.space,clock.now(),zone,createdBy=owner.personId,newId={ requestId(request,counter++) }))
            // This screen previously committed the request but was killed before its success reached Compose.
            if (creates != null && tx.find(creates,requestId(request)) != null) {
                tx.live(creates,requestId(request))
                return@saveWrites emptyList<RecordWrite>() to Unit
            }
            val writes = tx.build().filterNot { it is RecordWrite.Edit && it.edits.isEmpty() }
            val newKeys = mutableSetOf<RecordKey>()
            for (write in writes) when (write) {
                is RecordWrite.New -> {
                    val key = write.record.key
                    check(key.space == owner.space && newKeys.add(key))
                    check(key == tx.broughtBack || store.find(key) == null)
                }
                is RecordWrite.Edit -> check(write.key.space == owner.space)
            }
            writes to Unit
        }
        return writes.isNotEmpty()
    }
}
