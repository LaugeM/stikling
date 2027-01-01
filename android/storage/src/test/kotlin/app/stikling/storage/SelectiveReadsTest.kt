package app.stikling.storage

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.stikling.core.care.CareLog
import app.stikling.core.care.SitterSheetLoader
import app.stikling.core.plants.PlantReader
import app.stikling.core.plants.page
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.ReadRecords
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.ServerCopy
import app.stikling.core.storage.countPending
import app.stikling.core.storage.isLiveForLinks
import app.stikling.core.storage.mentioning
import app.stikling.core.storage.subjectId
import app.stikling.core.storage.signedInCollection
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayLoader
import app.stikling.storage.db.RecordDatabase
import app.stikling.storage.perf.CollectionSpec
import app.stikling.storage.perf.CountingStore
import app.stikling.storage.perf.LargeCollectionGenerator
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonPrimitive

/** Reading only what is needed gives the same as reading everything, whatever was written in between. */
class SelectiveReadsTest {
    private val drivers = mutableListOf<JdbcSqliteDriver>()
    private val store = newStore()
    private val home = signedInCollection("sam", "home")
    private val zone = TimeZone.UTC
    private val kept = ReadRecords()
    private val kind = "careLogs"

    private fun newStore(): SqlRecordStore {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        RecordDatabase.Schema.create(driver)
        drivers += driver
        return SqlRecordStore(RecordDatabase(driver), Dispatchers.IO)
    }

    @AfterTest
    fun close() = drivers.forEach { it.close() }

    private fun id(n: Int) = "550e8400-e29b-41d4-a716-" + n.toString().padStart(12, '0')

    private fun log(n: Int, day: Int = 1, space: RecordSpace = home, extra: String = "") = RawRecord.read(
        space, kind,
        """{"id":"${id(n)}","plantId":"${id(500)}","occurredOn":"2026-12-${day.toString().padStart(2, '0')}","kind":"Watered","updatedAt":"$OLD"$extra}""",
    )

    private suspend fun logs(kept: ReadRecords, space: RecordSpace = home, from: SqlRecordStore = store): List<CareLog> =
        TodayLoader(from, RecordSpace(RecordOwner.Person, "sam"), kept).careLogs(space, zone)

    /** What was kept from before, brought up to date, is what reading everything gives. */
    private suspend fun check(expected: Int, space: RecordSpace = home) {
        val fresh = logs(ReadRecords(), space)
        assertEquals(fresh, logs(kept, space))
        assertEquals(expected, fresh.size)
    }

    private fun day(day: Int) = listOf(JsonEdit.Set(listOf(JsonStep.Field("occurredOn")), JsonPrimitive("2026-12-$day")))

    @Test
    fun theSitterSheetRereadsOnlyChangesAndMatchesAFreshLoad() = runBlocking {
        val counting = CountingStore(store)
        val loader = SitterSheetLoader(counting)
        fun row(kind: String, fields: String) = RawRecord.read(home, kind, """{"id":"${id(500)}",$fields}""")
        val plant = row("plants", """"Nickname":"Fern","future":1.50""")
        val prop = row("propagations", """"nickname":"Cutting"""")
        val photo = row("photos", """"deletedAt":"$OLD"""")
        store.saveLocal(listOf(plant, prop, photo, log(1)))
        val first = loader.load(home, CollectionRole.Editor, zone)
        assertEquals(4, counting.records)
        assertEquals(2, first.extra.size)
        assertEquals(setOf(id(500)), first.hiddenCoverIds)
        counting.records = 0
        assertEquals(first.extra, loader.load(home, CollectionRole.Editor, zone).extra)
        assertEquals(0, counting.records)
        store.saveLocal(listOf(log(1, 21), row("plants", """"status":999"""), row("photos", """"isReference":false""")))
        val next = loader.load(home, CollectionRole.Editor, zone)
        assertEquals(3, counting.records)
        val fresh = SitterSheetLoader(store).load(home, CollectionRole.Editor, zone)
        assertEquals(fresh.collection.careLogs, next.collection.careLogs)
        assertEquals(fresh.extra, next.extra)
        assertTrue(next.collection.plants.isEmpty())
        assertTrue(next.hiddenCoverIds.isEmpty())
        store.saveLocal(listOf(row("plants", """"status":"Unknown"""")))
        assertFails { loader.load(home, CollectionRole.Editor, zone) }
        assertFails { SitterSheetLoader(store).load(home, CollectionRole.Editor, zone) }
        assertTrue(loader.load(RecordSpace(RecordOwner.Collection, "away"), CollectionRole.Editor, zone).extra.isEmpty())
    }

    @Test
    fun everyWayToWriteShowsInTheNextRead() = runBlocking {
        check(0)
        store.saveLocal(listOf(log(2), log(4)))
        check(2)
        store.saveLocal(listOf(log(1), log(3)))
        check(4)
        store.edit(log(3).key, day(20))
        check(4)
        assertEquals(LocalDate(2026, 12, 20), logs(kept).first { it.id == id(3) }.occurredOn)

        store.saveFromServer(listOf(ServerCopy(log(4, 21), OLD), ServerCopy(log(5), null), ServerCopy(log(1, 22), "another version")))
        check(5)
        assertEquals(LocalDate(2026, 12, 21), logs(kept).first { it.id == id(4) }.occurredOn)
        assertEquals(LocalDate(2026, 12, 1), logs(kept).first { it.id == id(1) }.occurredOn)

        // Deleted, and put back
        store.saveLocal(listOf(log(2, extra = ""","deletedAt":"$OLD"""")))
        check(4)
        store.saveLocal(listOf(log(2)))
        check(5)

        val change = store.pending(home, setOf(kind), 1, null).single()
        store.replaceLocal(change, log(9))
        check(5)

        store.saveRestore(listOf(log(6)), mapOf(log(6).key to null)) {}
        check(6)
        assertFails { store.saveRestore(listOf(log(7)), mapOf(log(7).key to null)) { error("stopped") } }
        check(6)
    }

    @Test
    fun aLogThatCantBeReadIsCountedUntilItCan() = runBlocking {
        val loader = TodayLoader(store, RecordSpace(RecordOwner.Person, "sam"), kept)
        suspend fun unreadable() = loader.load(home, LocalDate(2026, 12, 22), zone).unreadable
        store.saveLocal(listOf(log(1), RawRecord.read(home, kind, """{"id":"${id(2)}","occurredOn":"soon"}""")))
        assertEquals(1, unreadable())
        store.saveLocal(listOf(log(3)))
        assertEquals(1, unreadable())
        check(2)
        store.saveLocal(listOf(log(2)))
        assertEquals(0, unreadable())
        check(3)
    }

    @Test
    fun moreWritesThanTheStoreRemembersAreReadInFull() = runBlocking {
        store.saveLocal(listOf(log(1)))
        check(1)
        store.saveLocal((2..2_600).map { log(it) })
        check(2_600)
        store.saveLocal(listOf(log(5, 9)))
        check(2_600)
    }

    @Test
    fun anotherCollectionOrStoreNeverGetsWhatWasKept() = runBlocking {
        val work = signedInCollection("sam", "work")
        store.saveLocal(listOf(log(1), log(2)))
        store.saveLocal(listOf(log(3, space = work)))
        check(2)
        check(1, work)
        store.saveLocal(listOf(log(4)))
        check(3)

        val other = newStore()
        assertTrue(logs(kept, from = other).isEmpty())
    }

    @Test
    fun aRemovedPersonsRecordsAreGoneAndASignInAgainStartsFromNothing() = runBlocking {
        store.saveDirectory(CollectionDirectory("sam", emptyList()))
        store.saveFromServer(listOf(ServerCopy(log(1), null), ServerCopy(log(2), null)))
        check(2)
        assertTrue(store.removePerson("sam", emptySet()))
        check(0)
        store.saveFromServer(listOf(ServerCopy(log(3), null)))
        check(1)
    }

    @Test
    fun signedOutRecordsThatMoveLeaveOneCollectionAndShowInTheOther() = runBlocking {
        val signedOut = RecordSpace(RecordOwner.Collection, "signed-out")
        store.saveLocal(listOf(log(1, space = signedOut), log(2, space = signedOut)))
        check(2, signedOut)
        store.moveSignedOut(signedOut, home, zone)
        check(0, signedOut)
        check(2)
    }

    @Test
    fun recordsAreFoundByAnIdInAnyFieldAndCaseAndStayInOrder() = runBlocking {
        val wanted = "ab0e8400-e29b-41d4-a716-446655440000"
        fun other(n: Int, plant: String) = RawRecord.read(home, kind, """{"id":"${id(n)}","plantId":"$plant"}""")
        store.saveLocal(listOf(other(3, wanted), other(2, id(7)), other(1, wanted.uppercase())))
        assertEquals(listOf(id(1), id(3)), store.mentioning(home, kind, wanted).map { it.key.id })
        assertEquals(listOf(id(2)), store.mentioning(home, kind, id(2)).map { it.key.id })
        assertTrue(store.mentioning(home, "timeline", wanted).isEmpty())
    }

    @Test
    fun severalSubjectsReadOnlyTheirHistoryInRecordOrderAcrossQueryBatches() = runBlocking {
        fun entry(n: Int, subject: Int) = RawRecord.read(
            home, "timeline", """{"id":"${id(n)}","subjectId":"${id(subject).uppercase()}"}""",
        )
        store.saveLocal(listOf(entry(3, 1), entry(2, 502), entry(1, 501)))
        val counting = CountingStore(store)
        val subjects = (1..501).mapTo(linkedSetOf(), ::id)
        val found = counting.selectSubjects(home, "timeline", subjects) { it.key.id }
        assertEquals(listOf(id(1), id(3)), found)
        assertEquals(1, counting.lists)
        assertEquals(2, counting.records)
    }

    @Test
    fun waitingChangesAreCountedWithoutReadingThem() = runBlocking {
        store.saveLocal((1..120).map { log(it) })
        assertEquals(120, store.countPending(home, setOf(kind, "plants")))
        assertEquals(0, store.countPending(home, setOf("plants")))
        store.markSent(store.pending(home, setOf(kind), 20, null))
        assertEquals(100, store.countPending(home, setOf(kind)))
    }

    /** Fails when Today, a round or a plant's page goes back to reading the whole collection. */
    @Test
    fun aChangeInALargerCollectionOnlyReadsWhatItTouches() = runBlocking {
        val made = LargeCollectionGenerator.generate(CollectionSpec.scaled(0.02))
        made.populate(store)
        val selected = mutableListOf<String>()
        val counting = CountingStore(store) { if (it.key.kind == "timeline") selected += it.key.id }
        val loader = TodayLoader(counting, made.personSpace, kept)
        val first = loader.load(made.collectionSpace, made.today, zone)
        assertTrue(counting.records > 1_000)

        val row = store.list(made.collectionSpace, kind).first()
        store.edit(row.key, day(22))
        counting.records = 0
        val second = loader.load(made.collectionSpace, made.today, zone)
        // The care log and the settings
        assertEquals(2, counting.records)
        assertEquals(first.careLogs.size, second.careLogs.size)
        val fresh = TodayLoader(store, made.personSpace).load(made.collectionSpace, made.today, zone)
        // Places and what is due have no equality of their own
        assertEquals(
            fresh.copy(places = second.places, putOffs = second.putOffs, orders = second.orders).toString(),
            second.toString(),
        )

        val liveBatches = store.list(made.collectionSpace, "propagations").filter { it.isLiveForLinks() }
        val plant = (liveBatches.first().data.getValue("parentPlantId") as JsonPrimitive).content
        fun mentions(records: List<RawRecord>) = records.count { plant in it.json }
        // The profile also needs the handovers of this plant's batches to calculate income.
        val batches = liveBatches.filter {
            it.data["parentPlantId"] == JsonPrimitive(plant)
        }.mapTo(mutableSetOf()) { it.key.id }
        val subjects = batches + plant
        val history = store.list(made.collectionSpace, "timeline").filter { it.data.subjectId() in subjects }
        val long = mentions(store.list(made.collectionSpace, kind)) + history.size
        val short = listOf("plants", "photos", "places", "problems", "pots", "pestCases", "pestTreatments", "propagations", "feeds",
            "products", "ownCareKinds").sumOf { store.list(made.collectionSpace, it).size }
        selected.clear()
        counting.records = 0
        PlantReader(counting, made.collectionSpace, zone).page(plant, "en", null, CollectionRole.Editor, made.today)
        assertTrue(history.any { it.data.subjectId() in batches })
        assertEquals(history.map { it.key.id }, selected)
        // Each short list once, the plants again as parents, and only the history checked above.
        val plants = store.list(made.collectionSpace, "plants").size
        assertTrue(counting.records <= short + plants + long, "${counting.records} records for one plant")
    }

    private companion object {
        const val OLD = "2026-12-01T10:00:00.0000000+00:00"
    }
}
