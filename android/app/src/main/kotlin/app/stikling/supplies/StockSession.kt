package app.stikling.supplies

import app.stikling.ActiveRecords
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.propagations.usesInches
import app.stikling.core.sellers.SellerKind
import app.stikling.core.sellers.SellerWrites
import app.stikling.core.stock.*
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKind
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.storage.saveWrites
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What was going to be changed is not stored any more. */
internal class StockGoneException : Exception()

/**
 * The reads and writes of the supplies, the stock and the shopping list for one collection. Every write reads the
 * records again under the pull lock and changes only what the person changed. It holds no Android and no texts, so it is
 * tested with the in-memory store.
 */
internal class StockSession(
    private val store: RecordStore,
    private val active: ActiveRecords,
    private val clock: Clock,
    private val zone: TimeZone,
    private val isCurrent: () -> Boolean,
    private val saved: () -> Unit,
    private val newId: () -> String = { Uuid.random().toString() },
) {
    private val space = active.space
    private val role = if (active.canEdit) CollectionRole.Editor else active.role ?: CollectionRole.Viewer

    private fun today() = clock.now().toLocalDateTime(zone).date

    private fun loader(language: String, words: StockWords) = SupplyScreenLoader(store, space, today(), zone, language, words)

    suspend fun usesInches() = store.usesInches(active.person)
    suspend fun supplies(language: String, words: StockWords) = loader(language, words).supplies(role)
    suspend fun stock(language: String, words: StockWords) = loader(language, words).stock(role)
    suspend fun shopping(language: String, words: StockWords) = loader(language, words).shopping(role)

    fun boughtStart(line: ShoppingLine) = SupplyScreenRules.boughtStart(line, context())

    /** Stops to ask with AskFirst when somebody else changed the same thing or deleted the supply, until [answers] settle it. */
    suspend fun save(sheet: SupplySheet, answers: EditAnswers = EditAnswers()) = write {
        val typed = sheet.fields.form
        if (sheet.id != null) return@write onto(RecordKinds.supplies, sheet.id, sheet.row, answers) { row ->
            val now = row.supplyForm(product(row.supplyForm(null))?.takeIf { it.liveOnShelf() })
            val form = typed.onto(sheet.opened.form, now, answers, today())
            actions().save(form, row, product(form), editing = true, ShelfLevel.Have)
        }
        val id = typed.productId?.let(StockWrites::productSupplyId) ?: sheet.key
        val stored = store.find(key(RecordKinds.supplies, id))
        val now = shelf().supplies.firstOrNull { it.raw.key.id == id }
        val form = if (now == null) {
            // An earlier try was saved without the sheet hearing about it, and the supply was deleted since
            if (stored != null && typed.productId == null) throw StockGoneException()
            typed
        } else if (typed.productId == null) typed.again(now.raw, now.form, answers, today()) else {
            // A product has one supply on every device, so another one can have made it since the sheet was opened
            val untouched = SupplyForm(typed.name, StockKind.Water, SupplyScreenRules.defaultUnit(StockKind.Water), typed.productId)
            typed.onto(untouched, now.form, answers, today())
        }
        actions(sheet.key).save(form, stored, product(form), editing = now?.level == sheet.level, sheet.level)
    }

    /** Asks like the one for a supply. A new purchase is a record of its own, so there is nothing to ask about it. */
    suspend fun save(sheet: BoughtSheet, answers: EditAnswers = EditAnswers()) = write {
        val rules = actions(sheet.key)
        val sellers = SellerWrites(store.list(space, RecordKinds.sellers.name), context(), role)
        fun seller(current: String?) =
            if (sheet.fields.seller == sheet.opened.seller) null
            else sellers.choose(sheet.fields.seller, SellerKind.Shop, current, form = sheet.key)
        if (sheet.supplyId != null) {
            if (store.find(key(RecordKinds.supplyEntries, sheet.key)) != null) return@write emptyList()
            val row = row(sheet.supplyId)
            val choice = seller(null)
            return@write choice?.writes.orEmpty() + rules.bought(row, sheet.details(today(), choice?.sellerId))
        }
        val isEntry = sheet.entryId != null
        val kind = if (isEntry) RecordKinds.supplyEntries else RecordKinds.shoppingItems
        // A purchase is only shown with its supply, so a deleted supply comes back with it
        val supply = sheet.supplyRow?.let { opened ->
            val context = context()
            val was = RawRecord.read(space, RecordKinds.supplies.name, opened.toString())
            EditBase.of(store.find(was.key), was, answers, context).writes(emptyList(), context)
        }
        supply.orEmpty() + onto(kind, checkNotNull(sheet.entryId ?: sheet.itemId), sheet.row, answers) { row ->
            val line = ShoppingLine(sheet.name, null, row.takeIf { !isEntry }, row.takeIf { isEntry })
            val opened = sheet.start(today())
            val now = boughtStart(line)
            val choice = seller(now.sellerId)
            val details = sheet.details(today(), if (choice == null) opened.sellerId else choice.sellerId).onto(opened, now, answers)
            val pot = line.potId?.let { store.find(key(RecordKinds.pots, it)) }
            // A new seller is only made when the purchase is from it
            choice?.takeIf { it.sellerId == details.sellerId }?.writes.orEmpty() + rules.details(line, details, pot)
        }
    }

    /** What [build] writes onto the record as it is stored now, or onto the [opened] one when it was deleted and may come back. */
    private suspend fun onto(
        kind: RecordKind, id: String, opened: JsonObject?, answers: EditAnswers, build: suspend (RawRecord) -> List<RecordWrite>,
    ): List<RecordWrite> {
        // A sheet that was open before an update of the app doesn't have what it opened with
        if (opened == null) return build(live(kind, id))
        val context = context()
        val base = EditBase.of(store.find(key(kind, id)), RawRecord.read(space, kind.name, opened.toString()), answers, context)
        return base.writes(build(base.row), context)
    }

    suspend fun save(sheet: CountSheet) = write {
        if (store.find(key(RecordKinds.supplyEntries, sheet.key)) != null) emptyList()
        else listOf(actions(sheet.key).count(row(sheet.supplyId), checkNotNull(sheet.counted)))
    }

    suspend fun delete(supplyId: String) = write {
        val row = shelf().supplies.firstOrNull { it.raw.key.id == supplyId } ?: return@write emptyList()
        actions().delete(row, store.list(space, RecordKinds.supplyEntries.name))
    }

    suspend fun setLevel(supplyId: String, level: ShelfLevel) = write { listOf(actions().setLevel(row(supplyId), level)) }

    /** Puts [text] on the list as the line with the id [lineId]. */
    suspend fun add(lineId: String, text: String) = write {
        if (store.find(key(RecordKinds.shoppingItems, lineId)) != null) emptyList() else actions(lineId).addLine(text)
    }

    /** Ticks off a line. One that another device has ticked off or removed since is left as it is. */
    suspend fun tick(line: ShoppingLine) = write {
        listOfNotNull(shelf().toBuy.firstOrNull { it.id == line.id }?.let(actions()::tick))
    }

    /**
     * Takes a purchase back by the record it was, also on a page that was read on an earlier day. One that another device
     * has taken back or removed since is left as it is.
     */
    suspend fun undo(line: ShoppingLine) = write {
        val now = if (line.entry != null) {
            found(RecordKinds.supplyEntries, line.entry!!.key.id)?.let { line.copy(entry = it) }
        } else {
            found(RecordKinds.shoppingItems, requireNotNull(line.item).key.id)
                ?.takeIf { (it.data.webField("boughtAt") as? JsonPrimitive)?.isString == true }?.let { line.copy(item = it) }
        }
        now?.let(actions()::undo).orEmpty()
    }

    suspend fun remove(line: ShoppingLine) = write {
        shelf().toBuy.firstOrNull { it.id == line.id }?.let(actions()::remove).orEmpty()
    }

    /** The first new record gets the id [first], when there is one. */
    private fun context(first: String? = null): WriteContext {
        var next = first
        return WriteContext(space, clock.now(), zone, active.personId) { next?.also { next = null } ?: newId() }
    }

    private fun actions(first: String? = null) = context(first).let { SupplyScreenActions(StockWrites(it, role), it) }

    private suspend fun shelf() = loader("en", noWords).shopping(role).shelf
    private suspend fun row(id: String) = shelf().supplies.firstOrNull { it.raw.key.id == id } ?: throw StockGoneException()
    private suspend fun product(form: SupplyForm) = form.productId?.let { store.find(key(RecordKinds.products, it)) }
    private fun key(kind: RecordKind, id: String) = RecordKey(space, kind.name, id)
    private suspend fun found(kind: RecordKind, id: String) = store.find(key(kind, id))?.takeIf { it.liveOnShelf() }
    private suspend fun live(kind: RecordKind, id: String): RawRecord = found(kind, id) ?: throw StockGoneException()

    private suspend fun write(build: suspend () -> List<RecordWrite>) {
        store.saveWrites(isCurrent, saved, ::StockGoneException) { build() to Unit }
    }

    private companion object {
        // What is written never depends on how the names are shown
        val noWords = StockWords(emptyList(), emptyList()) { "" }
    }
}
