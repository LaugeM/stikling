package app.stikling.core.backup

import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.guid
import app.stikling.core.sync.SyncRules
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Instant

data class MergeCounts(val added: Int, val updated: Int, val broughtBack: Int, val skipped: Int) {
    operator fun plus(other: MergeCounts) = MergeCounts(
        added + other.added,
        updated + other.updated,
        broughtBack + other.broughtBack,
        skipped + other.skipped,
    )
}

class MergeResult<T>(val toSave: List<T>, val counts: MergeCounts, val restoredIds: List<String>)

/** Restore decisions for one kind of record. No reads from or writes to the device. */
object BackupMerge {
    /**
     * [stampOf] reads a validated record's id and dates. [withUpdatedAt] must return a copy
     * with only updatedAt changed. Preserve all other fields, including unknown ones.
     */
    fun <T> merge(
        existing: Iterable<T>,
        incoming: Iterable<T>,
        now: Instant,
        stampOf: (T) -> RecordStamp,
        inferredWins: ((T, T) -> Boolean)? = null,
        localSyncUpdate: ((T) -> Instant?)? = null,
        withUpdatedAt: (T, Instant) -> T,
    ): MergeResult<T> {
        val mine = mutableMapOf<String, Pair<RecordStamp, T>>()
        for (item in existing) {
            val stamp = stampOf(item)
            require(mine.put(requireNotNull(guid(stamp.id)), stamp to item) == null) { "Duplicate local id" }
        }

        // Only inferred records use the sync tie breaker. Other equal dates keep the first copy.
        fun wins(stamp: RecordStamp, item: T, previous: Pair<RecordStamp, T>): Boolean =
            stamp.updatedAt > previous.first.updatedAt ||
                (stamp.updatedAt == SyncRules.adoptedAt && previous.first.updatedAt == stamp.updatedAt &&
                    inferredWins?.invoke(item, previous.second) == true)

        val newest = linkedMapOf<String, Pair<RecordStamp, T>>()
        for (item in incoming) {
            val stamp = stampOf(item)
            val id = requireNotNull(guid(stamp.id))
            val earlier = newest[id]
            if (earlier == null || wins(stamp, item, earlier)) newest[id] = stamp to item
        }

        val save = mutableListOf<T>()
        val restored = mutableListOf<String>()
        var added = 0
        var updated = 0
        var skipped = 0
        for ((id, candidate) in newest) {
            val (stamp, item) = candidate
            val current = mine[id]
            when {
                current == null -> added++
                current.first.deletedAt != null && stamp.deletedAt == null -> {
                    restored.add(id)
                    val typed = current.first.updatedAt
                    val at = broughtBackAt(now, maxOf(typed, localSyncUpdate?.invoke(current.second) ?: typed))
                    save.add(if (at > stamp.updatedAt) withUpdatedAt(item, at) else item)
                    continue
                }
                wins(stamp, item, current) -> updated++
                else -> {
                    skipped++
                    continue
                }
            }
            save.add(item)
        }
        return MergeResult(save, MergeCounts(added, updated, restored.size, skipped), restored)
    }

    private val lastTick = Instant.parse("9999-12-31T23:59:59.9999999Z")

    private fun broughtBackAt(now: Instant, deletedUpdate: Instant): Instant {
        // A clock may give nanoseconds; DateTimeOffset has one tick per 100 ns.
        val clock = Instant.fromEpochSeconds(now.epochSeconds, now.nanosecondsOfSecond / 100 * 100)
        val at = if (clock > deletedUpdate) clock else deletedUpdate + 100.nanoseconds
        require(at <= lastTick) { "Restore time is outside the record timestamp range" }
        return at
    }
}
