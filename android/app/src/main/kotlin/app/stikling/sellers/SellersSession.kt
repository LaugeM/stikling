package app.stikling.sellers

import app.stikling.ActiveRecords
import app.stikling.core.sellers.SellerDetailData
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

/** What the seller was when the form was opened, so a save changes only what the person changed. */
@Serializable
internal data class OpenedSeller(val name: String?, val kind: SellerKind, val notes: String?)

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
     * them differ from what is stored, nothing is written.
     */
    suspend fun save(sellerId: String, name: String?, kind: SellerKind, notes: String?, opened: OpenedSeller) =
        write(sellerId) { rows, detail ->
            val writer = SellerWrites(rows.getValue("sellers"), context(), role)
            val current = detail.entry
            val effectiveName = if (name == opened.name) current.seller.name else name
            val effectiveKind = if (kind == opened.kind) current.kind else kind
            val effectiveNotes = if (notes == opened.notes) current.notes else notes
            if (effectiveName == current.seller.name && effectiveKind == current.kind && effectiveNotes == current.notes) {
                emptyList()
            } else {
                detail.save(writer, effectiveName, effectiveKind, effectiveNotes,
                    rows.getValue("plants"), rows.getValue("propagations"))
            }
        }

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

    /**
     * Reads the records again under the pull lock, loads the seller's detail from them, and saves
     * what [build] returns in one transaction. A seller that is gone or was merged since the page
     * was read fails with [SellerGoneException].
     */
    private suspend fun write(sellerId: String, build: suspend (Map<String, List<RawRecord>>, SellerDetailData) -> List<RecordWrite>) {
        store.saveWrites(isCurrent, saved, ::SellerGoneException) {
            val kinds = listOf("sellers", "plants", "propagations", "pestCases", "orders", "orderItems")
            val rows = kinds.associateWith { store.list(space, it) }
            val pages = SellerPageLoader.read(rows.mapValues { it.value.map { raw -> raw.data } }, zone, "en", role, sellerId)
            if (pages.redirect != null) throw SellerGoneException()
            val detail = pages.detail ?: throw SellerGoneException()
            build(rows, detail) to Unit
        }
    }
}
