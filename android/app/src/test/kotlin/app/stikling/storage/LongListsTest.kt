package app.stikling.storage

import app.stikling.ActiveRecords
import app.stikling.core.care.CareKind
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.ReadRecords
import app.stikling.core.storage.RecordChanges
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.SelectiveStore
import app.stikling.core.storage.countPending
import app.stikling.core.storage.forSubject
import app.stikling.core.today.TodayLoader
import app.stikling.plants.PlantPagePhase
import app.stikling.plants.PlantPageSession
import app.stikling.round.RoundPhase
import app.stikling.round.RoundRequest
import app.stikling.round.RoundSession
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import app.stikling.today.TodayRecords.wateringReminderOn
import app.stikling.today.TodayRecords.weeklyWatering
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The care logs and the history are the long lists. A round or a plant's page never reads all of one again. */
class LongListsTest {
    private val store = MemoryRecordStore()
    private val long = LongLists(store)
    private val kept = ReadRecords()
    private val clock = object : Clock {
        override fun now(): Instant = TodayRecords.now
    }
    private var made = 0

    /** Says which long lists were read in full. What changed is worked out from the records of each version. */
    private class LongLists(private val store: RecordStore) : RecordStore by store, SelectiveStore {
        val full = mutableListOf<String>()
        private val versions = mutableListOf<List<RawRecord>>()

        private fun note(kind: String) {
            if (kind == "careLogs" || kind == "timeline") full += kind
        }

        override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
            note(kind)
            return store.list(space, kind)
        }

        override suspend fun forSubject(space: RecordSpace, kind: String, id: String) = store.forSubject(space, kind, id)

        override suspend fun <T : Any> select(
            space: RecordSpace, kind: String, mentioning: String?, read: (RawRecord) -> T?,
        ): List<T> {
            if (mentioning == null) note(kind)
            return store.list(space, kind).filter { mentioning == null || mentioning in it.json }.mapNotNull(read)
        }

        override suspend fun <T : Any> changes(
            space: RecordSpace, kind: String, since: Long?, read: (RawRecord) -> T,
        ): RecordChanges<T> {
            val now = store.list(space, kind)
            versions += now
            val version = versions.lastIndex.toLong()
            if (since == null) {
                note(kind)
                return RecordChanges(version, null, now.map(read))
            }
            val before = versions[since.toInt()]
            val ids = ((now - before.toSet()) + (before - now.toSet())).map { it.key.id }.toSet()
            return RecordChanges(version, ids, now.filter { it.key.id in ids }.map(read))
        }

        override suspend fun countPending(space: RecordSpace, kinds: Set<String>) = store.countPending(space, kinds)
    }

    private suspend fun plants() {
        store.wateringReminderOn()
        for (number in 1..3) {
            store.put("plants", """{"id":"${id(number)}","nickname":"Plant $number"}""")
            store.weeklyWatering(plant = number)
        }
    }

    @Test
    fun aRoundStartedFromTodayOnlyReadsWhatItWrites() = runBlocking {
        plants()
        TodayLoader(long, MainSpaces.person, kept).load(MainSpaces.collection, TodayRecords.today, TimeZone.UTC)
        assertEquals(listOf("careLogs", "timeline"), long.full.sorted())
        long.full.clear()

        val round = RoundSession(
            long, RoundRequest.Due, clock, { TimeZone.UTC }, "en", newId = { id(9000 + ++made) }, kept = kept,
        )
        round.load()
        assertEquals(3, round.snapshot.cards.size)
        round.water()
        round.lookedOver()
        round.skip()

        assertEquals(RoundPhase.Round, round.snapshot.phase)
        assertTrue(round.snapshot.done)
        assertNotNull(round.snapshot.days[0].wateredId)
        assertNotNull(round.snapshot.days[1].lookedOverId)
        assertEquals(emptyList<String>(), long.full)
    }

    @Test
    fun aPlantsPageOnlyReadsItsOwnHistory() = runBlocking {
        plants()
        val page = PlantPageSession(
            long, clock, TimeZone.UTC, "en", id(1), ActiveRecords(), isCurrent = { true }, saved = {}, newId = { id(9000 + ++made) },
        )
        page.load()
        assertEquals(PlantPagePhase.Ready, page.state.phase)
        assertEquals(5, page.state.page!!.diary.size)
        assertTrue(page.addNote("A new leaf", day(0)))
        assertTrue(page.water(CareKind.Watered))
        val note = page.state.page!!.diary.first().entries.first { it.id == id(9001) }
        assertTrue(page.correctNote(note.id) { _, _ -> "Two new leaves" to day(0) })
        assertTrue(page.delete(page.state.page!!.diary.first().entries.first { it.id == id(9001) }))
        assertEquals(6, page.state.page!!.diary.size)
        assertEquals(emptyList<String>(), long.full)
    }
}
