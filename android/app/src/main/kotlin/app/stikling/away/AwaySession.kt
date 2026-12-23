package app.stikling.away

import app.stikling.ActiveRecords
import app.stikling.core.care.AwayKind
import app.stikling.core.care.AwayStretch
import app.stikling.core.care.AwayWrites
import app.stikling.core.settings.SettingsWrites
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.latestSettings
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** What the list page shows: the stretches that are not deleted, and how many to look at first after a break. */
internal data class AwayData(val stretches: List<AwayStretch>, val backLength: Int)

/** A stretch the screen was going to change is not stored any more, or was deleted somewhere else. */
internal class AwayGoneException : Exception()

/** How long a quiet time lasts, as the form offers it. */
internal enum class QuietLength { Week, TwoWeeks, Month, Date }

/** One month on, as C#'s AddMonths(1) does it: 31 January gives 28 or 29 February. */
internal fun addMonth(day: LocalDate): LocalDate {
    val month = (day.month.ordinal + 1) % 12 + 1
    val year = day.year + if (day.month.ordinal == 11) 1 else 0
    val leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
    val lengths = intArrayOf(31, if (leap) 29 else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
    return LocalDate(year, month, minOf(day.day, lengths[month - 1]))
}

/** The day a quiet time ends and Today asks again: the picked date, or the length added to the first day. */
internal fun quietEnd(from: LocalDate, length: QuietLength, picked: LocalDate): LocalDate = when (length) {
    QuietLength.Week -> from.plus(7, DateTimeUnit.DAY)
    QuietLength.TwoWeeks -> from.plus(14, DateTimeUnit.DAY)
    QuietLength.Month -> addMonth(from)
    QuietLength.Date -> picked
}

/** The length that fits the days of a stretch already stored. */
internal fun quietLength(from: LocalDate, until: LocalDate): QuietLength = when (until) {
    from.plus(7, DateTimeUnit.DAY) -> QuietLength.Week
    from.plus(14, DateTimeUnit.DAY) -> QuietLength.TwoWeeks
    addMonth(from) -> QuietLength.Month
    else -> QuietLength.Date
}

/**
 * The reads and writes of the away page for one collection. Every write reads the records again,
 * builds the web's records with the rules in `:core` and saves them in one go, under the pull lock,
 * only while the same sign-in and collection are still open. It holds no Android and no texts, so it
 * is tested with the in-memory store.
 */
internal class AwaySession(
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
    private val json = Json { ignoreUnknownKeys = true }

    private fun context() = WriteContext(space, clock.now(), zone, createdBy = active.personId, newId = newId)

    /** The stretches that are not deleted, the last start first and then the last end, and the back list's length. */
    suspend fun load(): AwayData {
        val stretches = store.list(space, RecordKinds.awayStretches.name)
            .mapNotNull(::readStretch)
            .filterNot { it.isDeleted }
            .sortedWith(compareByDescending<AwayStretch> { it.from }.thenByDescending { it.until })
        return AwayData(stretches, backLength(store.latestSettings(active.person, zone)))
    }

    /**
     * Saves a new stretch, or an edit of one. An edit starts from what is stored now and sets only
     * the fields that differ from [opened], the stretch as the form opened, so a change another
     * device made in the meantime is kept. A stretch deleted elsewhere is not brought back.
     */
    suspend fun save(id: String?, from: LocalDate, until: LocalDate, kind: AwayKind, opened: AwayStretch? = null) {
        write {
            val context = context()
            if (id == null) return@write listOf(AwayWrites.create(from, until, kind, context, role))
            val stored = store.find(RecordKey(space, RecordKinds.awayStretches.name, id)) ?: throw AwayGoneException()
            if (stored.data["deletedAt"]?.let { it !is JsonNull } == true) throw AwayGoneException()
            val now = readStretch(stored)
            val effectiveFrom = if (now != null && opened != null && from == opened.from) now.from else from
            val effectiveUntil = if (now != null && opened != null && until == opened.until) now.until else until
            val effectiveKind = if (now != null && opened != null && kind == opened.kind) now.kind else kind
            listOf(AwayWrites.edit(stored, effectiveFrom, effectiveUntil, effectiveKind, context, role))
        }
    }

    /** Soft deletes a stretch, as the web's delete does. One already deleted gives no writes. */
    suspend fun remove(id: String) {
        write {
            val stored = store.find(RecordKey(space, RecordKinds.awayStretches.name, id)) ?: throw AwayGoneException()
            AwayWrites.delete(stored, context(), role)
        }
    }

    /** Ends the span that is on today, using the records as they stand inside the pull lock. */
    suspend fun imBack() {
        write {
            val stored = store.list(space, RecordKinds.awayStretches.name)
            val today = clock.now().toLocalDateTime(zone).date
            AwayWrites.imBack(stored, today, context(), role)
        }
    }

    /** The back list's length is a personal setting, so a viewer or a helper can change it too. */
    suspend fun setBackLength(value: Int) {
        write {
            val person = active.person
            val context = WriteContext(person, clock.now(), zone, createdBy = active.personId, newId = newId)
            listOf(SettingsWrites(context, store.latestSettings(person, zone)).setBackListLength(value))
        }
    }

    /**
     * Builds the writes from what is stored now and saves them in one transaction, so a failure
     * leaves nothing half done and the screen can simply be tried again.
     */
    private suspend fun write(build: suspend () -> List<RecordWrite>): List<RecordWrite> {
        val writes = store.withPullLock {
            check(isCurrent()) { "The collection was closed." }
            val writes = build()
            val changed = linkedMapOf<RecordKey, RawRecord>()
            for (write in writes) when (write) {
                is RecordWrite.New -> changed[write.record.key] = write.record
                is RecordWrite.Edit -> {
                    val base = changed[write.key] ?: store.find(write.key) ?: throw AwayGoneException()
                    changed[write.key] = base.edit(write.edits)
                }
            }
            check(isCurrent()) { "The collection was closed." }
            if (changed.isNotEmpty()) store.saveLocal(changed.values.toList())
            writes
        }
        if (writes.isNotEmpty()) saved()
        return writes
    }

    private fun readStretch(raw: RawRecord): AwayStretch? = try {
        json.decodeFromJsonElement(AwayStretch.serializer(), raw.data)
    } catch (_: SerializationException) {
        null
    }

    private fun backLength(settings: RawRecord?): Int {
        val data = settings?.data ?: return DEFAULT_BACK_LENGTH
        val value = data.entries.lastOrNull { it.key.equals("backListLength", ignoreCase = true) }?.value
        return (value as? JsonPrimitive)?.intOrNull ?: DEFAULT_BACK_LENGTH
    }

    private companion object {
        const val DEFAULT_BACK_LENGTH = 5
    }
}
