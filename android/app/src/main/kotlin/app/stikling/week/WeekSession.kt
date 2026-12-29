package app.stikling.week

import app.stikling.ActiveRecords
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.isDeleted
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import java.util.UUID
import kotlin.time.Clock
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonNull

/** A write-ahead list of IDs only. A receipt is shown only for rows that actually exist. */
internal interface WeekReceipts {
    var pending: WeekSignal?
    fun read(): WeekLogReceipt
    val companions: Set<String>
    fun replace(receipt: WeekLogReceipt, companions: Set<String>)
}

/** The SQLite transaction changes all of these log IDs together. */
internal data class WeekSignal(val ids: Set<String>, val deleted: Boolean)

/** A translated name or a plant nickname is not the identity of the action being confirmed. */
@Serializable
internal data class WeekAction(val water: String? = null, val care: String? = null,
    val own: String? = null, val feed: String? = null)

internal fun WeekDay.actions(): Map<WeekTick, WeekAction> = buildMap {
    water.forEach { due -> put(WeekTick(due.plant.id), WeekAction(water = due.guess.form.name)) }
    care.forEach { group -> group.items.forEach { item ->
        put(WeekTick(item.plant.id, item.interval.id), WeekAction(care = group.kind.name,
            own = group.ownKindId, feed = group.feedId))
    } }
}

internal class WeekChoicesChanged : IllegalStateException()

internal class WeekSession(
    private val store: RecordStore, private val active: ActiveRecords, private val clock: Clock,
    private val zone: TimeZone, private val current: () -> Boolean,
    private val receipts: WeekReceipts, private val notify: () -> Unit,
) {
    private val space = active.space
    private val role = if (active.canEdit) CollectionRole.Editor else active.role ?: CollectionRole.Viewer
    private val kinds = listOf("plants", "careLogs", "feeds", "products", "ownCareKinds", "timeline")
    fun today() = clock.now().toLocalDateTime(zone).date
    private fun owner() = check(current()) { "Collection changed." }
    private fun writer() { owner(); check(active.canLog) }

    suspend fun week(language: String): WeekPageData {
        writer()
        return WeekPageLoader(store, active.person).load(space, role, today(), zone, language).also { owner() }
    }

    suspend fun flowers(language: String): FloweringCalendarRows {
        owner()
        return FloweringCalendarLoader(store, zone).load(space, today(), language).also { owner() }
    }

    // A correction made on the plant or another device now belongs to that edit.
    private fun RawRecord.unchanged() = !isDeleted() && data.webField("updatedAt") == data.webField("createdAt")

    private suspend fun unchanged(id: String) = store.find(RecordKey(space, "careLogs", id))?.unchanged() == true

    private suspend fun committed(): WeekLogReceipt {
        val r = receipts.read()
        return WeekLogReceipt(r.waterings.distinct().filter { unchanged(it) }, r.care.distinct().filter { unchanged(it) })
    }

    suspend fun receipt(): WeekLogReceipt = store.withPullLock {
        writer()
        finishPending()
        committed().also { owner() }
    }

    // One operation token is generated when the sheet opens and survives recreation. If a
    // process dies just after committing, another tap cannot create a second copy of this log.
    private fun logId(token: String, tick: WeekTick, index: Int) = UUID.nameUUIDFromBytes(
        ("stikling.week|" + token + "|" + tick.plantId + "|" + tick.intervalId.orEmpty() + "|" + index).toByteArray(Charsets.UTF_8)
    ).toString()

    private fun WeekMarkStep.entries(): List<Pair<WeekTick, WeekMarkStep>> = when (this) {
        is WeekMarkStep.Water -> listOf(WeekTick(due.plant.id) to this)
        is WeekMarkStep.Care -> group.items.distinctBy { it.plant.id }.map { item ->
            WeekTick(item.plant.id, item.interval.id) to WeekMarkStep.Care(group.copy(items = listOf(item)))
        }
    }

    suspend fun mark(day: LocalDate, selected: Set<WeekTick>, language: String, token: String,
        expected: Map<WeekTick, WeekAction>) {
        require(selected.isNotEmpty())
        store.withPullLock {
            writer()
            finishPending()
            // WeekPageLoader normally takes the pull lock itself. Here its entire read
            // already belongs to this critical section, including the subsequent writes.
            val locked = object : RecordStore by store {
                override suspend fun <T> withPullLock(block: suspend () -> T): T = block()
            }
            val fresh = WeekPageLoader(locked, active.person).load(space, role, today(), zone, language)
            val found = fresh.days.find { it.day == day && !it.away }
            val already = selected.filter { store.find(RecordKey(space, "careLogs", logId(token, it, 0))) != null }.toSet()
            if (already == selected) return@withPullLock
            if (found == null) throw WeekChoicesChanged()
            val todo = selected - already
            val actions = found.actions()
            if (todo.any { it !in expected || actions[it] != expected[it] }) throw WeekChoicesChanged()
            for (step in WeekPageRules.steps(found, todo, language)) {
                writer()
                val rows = kinds.flatMap { store.list(space, it) }
                val changes = mutableListOf<RecordWrite>()
                var next = committed()
                for ((key, single) in step.entries()) {
                    var index = 0
                    val ctx = WriteContext(space, clock.now(), zone, active.personId) { logId(token, key, index++) }
                    val planned = single.writes(rows, ctx, role)
                    changes += planned.writes
                    next = next.after(single, planned.entryIds)
                }
                // Store the prospective IDs before the transaction. An interrupted or
                // failed step is filtered out by committed(); earlier steps remain undoable.
                writer()
                val companions = changes.filterIsInstance<RecordWrite.New>().map { it.record.key }
                    .filter { it.kind == "careLogs" && it.id !in next.waterings && it.id !in next.care }
                    .map { it.id }
                receipts.replace(next, receipts.companions + companions)
                apply(changes)
            }
        }
    }

    suspend fun undo() {
        store.withPullLock {
            writer()
            finishPending()
            val receipt = committed()
            // The shared watering rule pairs feeds by time. Only offer it this visit's
            // own entries, even if another feed was logged in the same second.
            val ids = receipt.waterings.toSet() + receipt.care + receipts.companions
            val stored = store.list(space, "careLogs").filter { it.key.id in ids && it.unchanged() }
            val ctx = WriteContext(space, clock.now(), zone, active.personId) { UUID.randomUUID().toString() }
            val writes = receipt.undo(stored, ctx, role)
            apply(writes)
            receipts.replace(WeekLogReceipt(), emptySet())
        }
    }

    // Only the confirmed outcome is announced. If a transaction committed but its return was
    // lost, this same durable marker is checked here or by a later receipt/read/retry.
    private suspend fun finishPending() {
        val signal = receipts.pending ?: return
        val committed = signal.ids.all { id ->
            val row = store.find(RecordKey(space, "careLogs", id)) ?: return@all false
            val deleted = row.data.entries.lastOrNull { it.key.equals("deletedAt", true) }?.value
            (deleted != null && deleted != JsonNull) == signal.deleted
        }
        if (committed) notify()
        receipts.pending = null
    }

    private suspend fun apply(writes: List<RecordWrite>) {
        val changed = linkedMapOf<RecordKey, RawRecord>()
        for (write in writes) when (write) {
            is RecordWrite.New -> changed[write.record.key] = write.record
            is RecordWrite.Edit -> changed[write.key] = (changed[write.key] ?: checkNotNull(store.find(write.key))).edit(write.edits)
        }
        writer()
        if (changed.isEmpty()) return
        val logs = changed.values.filter { it.key.kind == "careLogs" }
        check(logs.isNotEmpty())
        receipts.pending = WeekSignal(logs.mapTo(mutableSetOf()) { it.key.id },
            logs.all { log -> log.data.entries.lastOrNull { it.key.equals("deletedAt", true) }?.value
                .let { it != null && it != JsonNull } })
        try {
            store.saveLocal(changed.values.toList())
        } catch (failure: Exception) {
            // A storage error can arrive after the write. A failed verification keeps pending.
            withContext(NonCancellable) {
                try { finishPending() } catch (verification: Exception) { failure.addSuppressed(verification) }
            }
            throw failure
        }
        // AppSync receives the owner that actually wrote, even after a collection change.
        notify()
        receipts.pending = null
    }
}
