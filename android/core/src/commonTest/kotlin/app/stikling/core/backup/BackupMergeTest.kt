package app.stikling.core.backup

import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.SyncRules
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Instant
import kotlinx.datetime.TimeZone

class BackupMergeTest {
    private val zone = TimeZone.UTC
    private val first = "a0000000-0000-0000-0000-000000000001"
    private val second = "b0000000-0000-0000-0000-000000000002"
    private val now = Instant.parse("2026-11-01T12:00:00.1234567Z")
    private val tick = 100.nanoseconds
    private data class Item(val stamp: RecordStamp, val name: String, val extra: List<Int> = listOf(2, 4))

    private fun live(id: String = first, at: Instant = now, name: String = "A") =
        Item(RecordStamp(id, at, null), name)

    private fun merge(local: List<Item>, backup: List<Item>, clock: Instant = now): MergeResult<Item> =
        BackupMerge.merge(local, backup, clock, Item::stamp) { item, at ->
            item.copy(stamp = item.stamp.copy(updatedAt = at))
        }

    @Test
    fun firstWinnerAtTheNewestTimeKeepsFirstPositionAndUnknownFields() {
        val early = live(at = now - tick)
        val later = live(id = second)
        val win = live(id = first.uppercase())
        val tie = live(name = "Z")
        val merged = merge(emptyList(), listOf(early, later, win, tie))
        assertEquals(listOf(win, later), merged.toSave)
        assertSame(win, merged.toSave.first())
        assertEquals(MergeCounts(2, 0, 0, 0), merged.counts)
    }

    @Test
    fun restoreDoesNotApplyTheSyncTiebreaker() {
        val local = live(name = "A")
        val backup = live(name = "Z")
        fun raw(name: String) = """{"id":"$first","updatedAt":"$now","name":"$name"}"""
        assertTrue(SyncRules.replaces(raw(backup.name), raw(local.name), zone))
        val merged = merge(listOf(local), listOf(backup))
        assertEquals(emptyList(), merged.toSave)
        assertEquals(MergeCounts(0, 0, 0, 1), merged.counts)
    }

    @Test
    fun restoringAnInferredRecordBringsItBackAfterALocalDeletion() {
        val local = Item(RecordStamp(first, now, now), "Deleted")
        val inferred = live(at = SyncRules.adoptedAt)
        val merged = BackupMerge.merge(
            existing = listOf(local),
            incoming = listOf(inferred),
            now = now,
            stampOf = Item::stamp,
            inferredWins = { a, b ->
                SyncRules.replaces(
                    """{"id":"${a.stamp.id}","updatedAt":"${a.stamp.updatedAt}","name":"${a.name}"}""",
                    """{"id":"${b.stamp.id}","updatedAt":"${b.stamp.updatedAt}","name":"${b.name}"}""",
                    zone,
                )
            },
            withUpdatedAt = { item, at -> item.copy(stamp = item.stamp.copy(updatedAt = at)) },
        )

        assertEquals(listOf(first), merged.restoredIds)
        assertTrue(merged.toSave.single().stamp.updatedAt > now)
        assertEquals(MergeCounts(0, 0, 1, 0), merged.counts)
    }

    @Test
    fun inferredContainerCountsCompareAsNumbersDuringRestore() {
        data class Container(val stamp: RecordStamp, val owned: Int)
        fun raw(value: Container) =
            """{"id":"${value.stamp.id}","updatedAt":"${value.stamp.updatedAt}","forPropagation":true,"owned":${value.owned}}"""
        fun merge(local: Container, backup: Container) = BackupMerge.merge(
            existing = listOf(local),
            incoming = listOf(backup),
            now = now,
            stampOf = Container::stamp,
            inferredWins = { a, b -> SyncRules.replaces(raw(a), raw(b), zone) },
            withUpdatedAt = { item, at -> item.copy(stamp = item.stamp.copy(updatedAt = at)) },
        )
        fun container(owned: Int) = Container(RecordStamp(first, SyncRules.adoptedAt, null), owned)

        assertEquals(10, merge(container(2), container(10)).toSave.single().owned)
        assertEquals(10, merge(container(9), container(10)).toSave.single().owned)
        assertTrue(merge(container(10), container(2)).toSave.isEmpty())
        assertTrue(merge(container(10), container(9)).toSave.isEmpty())
    }

    @Test
    fun restoreBeatsTheLocalUpdateEvenWhenDeletionWasEarlier() {
        val local = Item(RecordStamp(first, now, now - 1.days), "Gone")
        val backup = live(at = now - 2.days)
        val merged = merge(listOf(local), listOf(backup), now + 99.nanoseconds)
        val saved = merged.toSave.single()
        assertEquals(now + tick, saved.stamp.updatedAt)
        assertEquals(backup.extra, saved.extra)
        assertEquals(now - 2.days, backup.stamp.updatedAt)
        assertEquals(listOf(first), merged.restoredIds)
        assertEquals(MergeCounts(0, 0, 1, 0), merged.counts)
    }

    @Test
    fun restoreRoundsTheClockDownToTicksAndKeepsLaterIncomingTime() {
        val local = Item(RecordStamp(first, now - 1.days, now - 1.days), "Gone")
        val early = live(at = now - 2.days)
        val later = live(at = now + tick)
        val clock = now + 99.nanoseconds
        assertEquals(now, merge(listOf(local), listOf(early), clock).toSave.single().stamp.updatedAt)
        val merged = merge(listOf(local), listOf(later), clock)
        assertSame(later, merged.toSave.single())
        assertEquals(listOf(first), merged.restoredIds)
    }

    @Test
    fun newDeletionIsAnUpdateAndAnOlderOneIsSkipped() {
        val deleted = Item(RecordStamp(first, now, now), "Gone")
        val update = merge(listOf(live(at = now - tick)), listOf(deleted))
        assertSame(deleted, update.toSave.single())
        assertTrue(update.restoredIds.isEmpty())
        val skip = merge(listOf(live(at = now + tick)), listOf(deleted))
        assertTrue(skip.toSave.isEmpty())
        assertEquals(MergeCounts(0, 1, 0, 1), update.counts + skip.counts)
    }

    @Test
    fun aSingleTickCanRollOverToNextYear() {
        val boundary = Instant.parse("2026-12-31T23:59:59.9999999Z")
        val local = Item(RecordStamp(first, boundary, boundary), "Gone")
        val saved = merge(listOf(local), listOf(live()), boundary).toSave.single()
        assertEquals(Instant.parse("2027-01-01T00:00:00Z"), saved.stamp.updatedAt)
    }

    @Test
    fun refusesDuplicateLocalIdsAndUnrepresentableRestoreTimes() {
        assertFailsWith<IllegalArgumentException> {
            merge(listOf(live(), live(id = first.uppercase())), emptyList())
        }
        val last = Instant.parse("9999-12-31T23:59:59.9999999Z")
        val local = Item(RecordStamp(first, last, last), "Gone")
        assertFailsWith<IllegalArgumentException> { merge(listOf(local), listOf(live())) }
    }
}
