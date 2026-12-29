package app.stikling.week

import app.stikling.core.settings.DateStyle
import app.stikling.core.sync.latestSettings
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
import kotlin.time.Instant
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import app.stikling.storage.recordsForWrites

internal data class WeekRead(val today: LocalDate, val week: WeekPageData? = null,
    val flowers: FloweringCalendarRows? = null, val receipt: WeekLogReceipt = WeekLogReceipt(),
    val zone: TimeZone = TimeZone.currentSystemDefault(), val dateStyle: DateStyle = week?.dateStyle ?: DateStyle.DayFirst) {
    fun needsReload(instant: Instant, currentZone: TimeZone) =
        zone != currentZone || today != instant.toLocalDateTime(currentZone).date
}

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
    /** Anchor the labels and both readers to the same local day, even across a slow midnight read. */
    suspend fun snapshot(flowers: Boolean, language: String): WeekRead {
        val day = today()
        if (!flowers) return WeekRead(day, week = week(language, day), receipt = receipt(), zone = zone)
        val rows = flowers(language, day)
        val style = WeekPageLoader.dateStyle(store.latestSettings(active.person, zone))
        owner()
        return WeekRead(day, flowers = rows, zone = zone, dateStyle = style)
    }

    private fun owner() = check(current()) { "Collection changed." }
    private fun writer() { owner(); check(active.canLog) }

    suspend fun week(language: String, day: LocalDate = today()): WeekPageData {
        writer()
        return WeekPageLoader(store, active.person).load(space, role, day, zone, language).also { owner() }
    }

    suspend fun flowers(language: String, day: LocalDate = today()): FloweringCalendarRows {
        owner()
        return FloweringCalendarLoader(store, zone).load(space, day, language).also { owner() }
    }

    // A correction made on the plant or another device now belongs to that edit.
    private fun RawRecord.unchanged() = !isDeleted() && data.webField("updatedAt") == data.webField("createdAt")

    private suspend fun unchanged(id: String) = store.find(RecordKey(space, "careLogs", id))?.unchanged() == true

    private suspend fun committed(): WeekLogReceipt {
        val r = receipts.read()
        return WeekLogReceipt(r.waterings.distinct().filter { unchanged(it) }, r.care.distinct().filter { unchanged(it) })
    }

    suspend fun receipt(): WeekLogReceipt = locked {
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
        locked {
            // WeekPageLoader normally takes the pull lock itself. Here its entire read
            // already belongs to this critical section, including the subsequent writes.
            val locked = object : RecordStore by store {
                override suspend fun <T> withPullLock(block: suspend () -> T): T = block()
            }
            // Validate and log on one local day. The read can straddle midnight.
            val now = clock.now()
            val fresh = WeekPageLoader(locked, active.person).load(space, role, now.toLocalDateTime(zone).date, zone, language)
            val found = fresh.days.find { it.day == day && !it.away }
            val already = selected.filter { store.find(RecordKey(space, "careLogs", logId(token, it, 0))) != null }.toSet()
            if (already == selected) return@locked
            if (found == null) throw WeekChoicesChanged()
            val todo = selected - already
            val actions = found.actions()
            if (todo.any { it !in expected || actions[it] != expected[it] }) throw WeekChoicesChanged()
            val rows = kinds.flatMap { store.list(space, it) }.toMutableList()
            val changes = mutableListOf<RecordWrite>()
            var next = committed()
            for (step in WeekPageRules.steps(found, todo, language)) {
                for ((key, single) in step.entries()) {
                    var index = 0
                    val ctx = WriteContext(space, now, zone, active.personId) { logId(token, key, index++) }
                    val planned = single.writes(rows, ctx, role)
                    // Later steps see the earlier logs, but the whole day commits together.
                    rows += planned.writes.map { (it as RecordWrite.New).record }
                    changes += planned.writes
                    next = next.after(single, planned.entryIds)
                }
            }
            writer()
            val companions = changes.filterIsInstance<RecordWrite.New>().map { it.record.key }
                .filter { it.kind == "careLogs" && it.id !in next.waterings && it.id !in next.care }
                .map { it.id }
            receipts.replace(next, receipts.companions + companions)
            apply(changes)
        }
    }

    suspend fun undo() {
        locked {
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

    // A save can throw after committing. Check the journal under the pull lock,
    // then tell sync about the original collection only after releasing the lock.
    private suspend fun <T> locked(block: suspend () -> T): T {
        var changed = false
        try {
            return store.withPullLock {
                writer()
                changed = finishPending()
                try {
                    block()
                } finally {
                    withContext(NonCancellable) {
                        changed = finishPending() || changed
                    }
                }
            }
        } finally {
            if (changed) notify()
        }
    }

    private suspend fun finishPending(): Boolean {
        val signal = receipts.pending ?: return false
        val committed = signal.ids.all { id ->
            store.find(RecordKey(space, "careLogs", id))?.isDeleted() == signal.deleted
        }
        receipts.pending = null
        return committed
    }

    private suspend fun apply(writes: List<RecordWrite>) {
        val changed = store.recordsForWrites(writes) { IllegalStateException() }
        writer()
        if (changed.isEmpty()) return
        val logs = changed.filter { it.key.kind == "careLogs" }
        check(logs.isNotEmpty())
        receipts.pending = WeekSignal(logs.mapTo(mutableSetOf()) { it.key.id }, logs.all { it.isDeleted() })
        store.saveLocal(changed)
    }
}
