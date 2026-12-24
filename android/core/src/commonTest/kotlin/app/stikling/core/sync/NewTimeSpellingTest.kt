package app.stikling.core.sync

import app.stikling.core.propagations.PotUpRequest
import app.stikling.core.propagations.PotUpWrites
import app.stikling.core.rooms.PlaceWrites
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.today.PlantCareWrites
import app.stikling.core.today.PlantLogWrites
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.RoundWrites
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * A record can hold its changed time under more than one spelling. Sync reads the exact name, so an edit's new time
 * has to pass every one of them, or the next pull undoes it.
 */
class NewTimeSpellingTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic-collection")
    private val now = Instant.parse("2026-12-18T07:15:42Z")
    private val today = LocalDate(2026, 12, 18)
    private var next = 100
    private val context = WriteContext(space, now, TimeZone.UTC, null) { id(next++) }

    private val ahead = Instant.parse("2026-12-18T07:16:42Z")
    private val exactAhead = """"updatedAt":"2026-12-18T07:16:42+00:00","UpdatedAt":"2026-12-17T07:15:42+00:00""""

    private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

    private fun record(kind: String, n: Int, fields: String) =
        RawRecord.read(space, kind, """{"id":"${id(n)}",$fields,$exactAhead}""")

    /** Every spelling of the changed time once [writes] are saved on [record]. */
    private fun assertPasses(record: RawRecord, writes: List<RecordWrite>) {
        val edits = writes.filterIsInstance<RecordWrite.Edit>().filter { it.key == record.key }.flatMap { it.edits }
        assertTrue(edits.isNotEmpty(), "No edit of ${record.key.kind}.")
        val times = record.editToSave(edits).data.times()
        assertEquals(2, times.size)
        assertTrue(times.all { it > ahead }, "${record.key.kind}: $times")
    }

    private fun JsonObject.times() = filterKeys { it.equals("updatedAt", ignoreCase = true) }.values
        .map { requireNotNull(timestamp(it.string, TimeZone.UTC)) }

    private val reading = """"plantId":"${id(1)}","kind":"MoistureReading","occurredOn":"$today","moisture":3"""

    @Test
    fun pottingUpIntoAPlantPassesEverySpelling() {
        val batch = RawRecord.read(space, "propagations", """{"id":"${id(2)}","nickname":"Cutting","initialCount":3,
            "startedOn":"2026-01-03","stage":"Started","type":"Cutting","medium":"Water"}""")
        val child = record("plants", 1, """"nickname":"Sprig","fromPropagationId":"${id(2)}"""")
        val writes = PotUpWrites(context, CollectionRole.Editor).potUp(batch,
            PotUpRequest(1, today, "Sprig", plantIds = listOf(id(1))), listOf(child), emptyList(), emptyList(), emptyList())

        assertPasses(child, writes)
    }

    @Test
    fun joiningAPlantWithItsRetryPassesEverySpelling() {
        val batch = RawRecord.read(space, "propagations", """{"id":"${id(2)}","nickname":"Cutting","initialCount":3,
            "startedOn":"2026-01-03","stage":"Started","type":"Cutting","medium":"Water"}""")
        val child = record("plants", 1, """"nickname":"Sprig","fromPropagationId":"${id(2)}"""")
        val pot = record("plants", 5, """"nickname":"Pot"""")
        val writes = PotUpWrites(context, CollectionRole.Editor).potUp(batch,
            PotUpRequest(1, today, "Sprig", intoPlantId = id(5), plantIds = listOf(id(1))), listOf(child, pot),
            emptyList(), emptyList(), emptyList())

        // The join is a second write of the same plant, so each of its writes has to pass
        writes.filterIsInstance<RecordWrite.Edit>().filter { it.key == child.key }
            .forEach { assertPasses(child, listOf(it)) }
        assertPasses(child, writes)
        assertPasses(pot, writes)
    }

    @Test
    fun renamingARoomPassesEverySpelling() {
        val room = record("places", 3, """"name":"Window"""")
        val saved = PlaceWrites(listOf(room), CollectionRole.Editor, context).rename(id(3), "Desk").single()

        assertTrue(saved.data.times().all { it > ahead }, saved.json)
    }

    @Test
    fun theRoundsReadingPassesEverySpelling() {
        val entry = record("careLogs", 4, reading)

        assertPasses(entry, listOf(RoundWrites.reading(id(1), 7, entry, today, context)))
    }

    @Test
    fun aCorrectedReadingPassesEverySpelling() {
        val entry = record("careLogs", 4, reading)
        val write = PlantLogWrites(context, CollectionRole.Editor).correctReading(id(1), entry, today, 7, null)

        assertPasses(entry, listOf(write))
    }

    @Test
    fun aDeletedCareEntryPassesEverySpelling() {
        val entry = record("careLogs", 4, reading)

        assertPasses(entry, PlantCareWrites(context, CollectionRole.Editor, listOf(entry)).delete(id(4)))
    }

    /** A time far ahead is corrected to the clock, which must not hide a small lead under another spelling. */
    @Test
    fun aTimeFarAheadDoesNotHideASmallLead() {
        val data = RawRecord.read(space, "plants", """{"id":"${id(1)}","updatedAt":"2030-01-01T00:00:00Z",
            "UpdatedAt":"2026-12-18T07:16:42+00:00","UPDATEDAT":"2026-12-17T00:00:00Z"}""").data

        assertTrue(nextUpdatedPast(data, now, TimeZone.UTC) > ahead)
    }
}
