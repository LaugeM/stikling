package app.stikling.sellers

import app.stikling.ActiveRecords
import app.stikling.core.edits.EditAnswers
import app.stikling.core.sellers.SellerDetailData
import app.stikling.core.sellers.SellerEdits
import app.stikling.core.sellers.SellerForm
import app.stikling.core.sellers.SellerKind
import app.stikling.core.sellers.SellerPageLoader
import app.stikling.core.sellers.SellerPages
import app.stikling.core.sellers.SellerWrites
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.storage.saveWrites
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.datetime.TimeZone
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** What the seller was when the form was opened, so a save changes only what the person changed. */
@Serializable
internal data class OpenedSeller(
    val name: String?, val kind: SellerKind, val notes: String?,
    /** The whole seller, which is what comes back if it was deleted since. Null for a form kept from before the app remembered it. */
    val row: JsonObject? = null,
) {
    fun form() = SellerForm(name, kind, notes)
}

/** The seller a write was going to change is not stored any more, or was merged somewhere else. */
internal class SellerGoneException : Exception()

/** The seller a merge was going to move everything to is not on the list any more. */
internal class SellerTargetGoneException : Exception()

/**
 * The reads and writes of the sellers pages for one collection. Every write reads the records again
 * under the pull lock and changes only what the person changed. It holds no Android and no texts, so
 * it is tested with the in-memory store.
 */
internal class SellersSession(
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

    /** The list of sellers, or one seller's detail. A merged seller gives the id it was merged into. */
    suspend fun load(language: String, sellerId: String? = null): SellerPages =
        SellerPageLoader.load(store, space, zone, language, role, sellerId)

    /**
     * Saves an edit of the seller. Only the fields that differ from [opened], the seller as the form
     * started, are written, so a change another device made in the meantime is kept. When none of
     * them differ from what is stored, nothing is written. It stops to ask with AskFirst when the
     * seller was changed in the same place or deleted meanwhile and [answers] don't settle it. A
     * seller that was merged into another one is saved onto that one. Gives the id of the seller
     * that has it now.
     */
    suspend fun save(
        sellerId: String, name: String?, kind: SellerKind, notes: String?, opened: OpenedSeller, answers: EditAnswers = EditAnswers(),
    ): String = store.saveWrites(isCurrent, saved, ::SellerGoneException) {
        val rows = readRows()
        val context = context()
        fun edit(from: Map<String, List<RawRecord>>, detail: SellerDetailData, other: Boolean): List<RecordWrite> {
            val writer = SellerWrites(from.getValue("sellers"), context, role)
            val now = SellerForm(detail.entry.seller.name, detail.entry.kind, detail.entry.notes)
            val next = SellerEdits.merged(opened.form(), SellerForm(name, kind, notes), now, other, answers)
            return if (next == now) emptyList()
            else detail.save(writer, next.name, next.kind, next.notes, from.getValue("plants"), from.getValue("propagations"))
        }
        val pages = readPages(rows, sellerId)
        val into = pages.redirect
        val detail = pages.detail ?: into?.let { readPages(rows, it).detail }
        if (detail != null) edit(rows, detail, other = into != null) to detail.entry.seller.id
        else {
            val row = opened.row?.let { RawRecord.read(space, "sellers", it.toString()) } ?: throw SellerGoneException()
            val base = SellerEdits.deleted(rows.getValue("sellers").firstOrNull { it.key == row.key }, row, answers, context)
            val back = rows + ("sellers" to rows.getValue("sellers").filter { it.key != row.key } + base.row)
            base.writes(edit(back, checkNotNull(readPages(back, sellerId).detail), other = false), context) to sellerId
        }
    }.second

    /** Merges the seller into another one. Everything moves, and the seller is taken off the list. */
    suspend fun merge(sellerId: String, target: String) = write(sellerId) { rows, detail ->
        if (detail.mergeChoices.none { it.seller.id == target }) throw SellerTargetGoneException()
        val writer = SellerWrites(rows.getValue("sellers"), context(), role)
        detail.merge(writer, target, rows.getValue("plants"), rows.getValue("propagations"))
    }

    /** Deletes the seller. Plants and propagations keep the name written on them. */
    suspend fun remove(sellerId: String, confirmedId: String?) = write(sellerId) { rows, detail ->
        val writer = SellerWrites(rows.getValue("sellers"), context(), role)
        detail.delete(writer, confirmedId, rows.getValue("plants"), rows.getValue("propagations"))
    }

    private fun context() = WriteContext(space, clock.now(), zone, active.personId, newId)

    private suspend fun readRows() =
        listOf("sellers", "plants", "propagations", "pestCases", "orders", "orderItems").associateWith { store.list(space, it) }

    private fun readPages(rows: Map<String, List<RawRecord>>, sellerId: String) =
        SellerPageLoader.read(rows.mapValues { it.value.map { raw -> raw.data } }, zone, "en", role, sellerId)

    /**
     * Reads the records again under the pull lock, loads the seller's detail from them, and saves
     * what [build] returns in one transaction. A seller that is gone or was merged since the page
     * was read fails with [SellerGoneException].
     */
    private suspend fun write(sellerId: String, build: suspend (Map<String, List<RawRecord>>, SellerDetailData) -> List<RecordWrite>) {
        store.saveWrites(isCurrent, saved, ::SellerGoneException) {
            val rows = readRows()
            val pages = readPages(rows, sellerId)
            if (pages.redirect != null) throw SellerGoneException()
            val detail = pages.detail ?: throw SellerGoneException()
            build(rows, detail) to Unit
        }
    }
}
