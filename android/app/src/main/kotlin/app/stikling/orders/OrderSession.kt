package app.stikling.orders

import app.stikling.ActiveRecords
import app.stikling.core.edits.EditAnswers
import app.stikling.core.orders.OpenOrder
import app.stikling.core.orders.OrderPageData
import app.stikling.core.orders.OrderPageLoader
import app.stikling.core.orders.OrderPageRules
import app.stikling.core.orders.OrderWrites
import app.stikling.core.orders.ParcelChoice
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.storage.saveWrites
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

/** The order that was going to be changed is not stored any more. */
internal class OrderGoneException : Exception()

/**
 * The reads and writes of the orders of one collection. Every write reads the records again and is saved in one go. It holds
 * no Android and no texts, so it is tested with the in-memory store.
 */
internal class OrderSession(
    private val store: RecordStore, private val active: ActiveRecords, private val clock: Clock, private val zone: () -> TimeZone,
    private val language: String, private val isCurrent: () -> Boolean, private val saved: () -> Unit,
) {
    constructor(
        store: RecordStore, active: ActiveRecords, clock: Clock, zone: TimeZone,
        language: String, isCurrent: () -> Boolean, saved: () -> Unit,
    ) : this(store, active, clock, { zone }, language, isCurrent, saved)

    private val role = if (active.canEdit) CollectionRole.Editor else active.role ?: CollectionRole.Viewer

    private fun context() = WriteContext(active.space, clock.now(), zone(), createdBy = active.personId, newId = { Uuid.random().toString() })

    private suspend fun records() = OrderPageLoader(store, context()).records()

    suspend fun load(): OrderPageData = OrderPageLoader(store, context()).load(role, language)

    /** Throws `AskFirst` when something has to be asked before it can be saved. */
    suspend fun save(form: OpenOrder, answers: EditAnswers = EditAnswers()) {
        write { (OrderPageRules.save(form, records().rows, context(), role, answers) ?: throw OrderGoneException()) to Unit }
    }

    suspend fun delete(id: String) {
        write { OrderWrites.delete(id, records().rows, context(), role) to Unit }
    }

    /** Gives how many of the items were left alone, because another device had changed them. */
    suspend fun unpack(id: String, choices: List<ParcelChoice>, day: LocalDate, place: String?): Int = write {
        val done = OrderPageRules.unpack(id, choices, day, place, records(), store.list(active.space, RecordKinds.photos.name), context(), role)
            ?: throw OrderGoneException()
        done.result.writes to done.skipped
    }.second

    private suspend fun <T> write(build: suspend () -> Pair<List<RecordWrite>, T>) = store.saveWrites(isCurrent, saved, ::OrderGoneException, build)
}
