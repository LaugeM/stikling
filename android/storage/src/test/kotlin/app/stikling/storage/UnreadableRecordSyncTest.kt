package app.stikling.storage

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.DeletedMedia
import app.stikling.core.sync.Me
import app.stikling.core.sync.Membership
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.PullResponse
import app.stikling.core.sync.PushResponse
import app.stikling.core.sync.SyncEngine
import app.stikling.core.sync.SyncKinds
import app.stikling.core.sync.SyncRecord
import app.stikling.core.sync.SyncServer
import app.stikling.core.sync.SyncState
import app.stikling.storage.contract.MemoryMediaStore
import app.stikling.storage.db.RecordDatabase
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone

/** A whole sync with the real store, where one stored row can't be read. */
class UnreadableRecordSyncTest {
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { RecordDatabase.Schema.create(it) }
    private val queries = RecordDatabase(driver).rawRecordsQueries
    private val store = SqlRecordStore(RecordDatabase(driver), Dispatchers.IO)
    private val home = RecordSpace(RecordOwner.Collection, "home")
    private val me = RecordSpace(RecordOwner.Person, "me")
    private val plants = setOf("plants")

    private val changes = mutableListOf<SyncRecord>()
    private val pulls = mutableListOf<Long>()
    private val pushed = mutableListOf<SyncRecord>()
    private var settings: String? = null

    private val server = object : SyncServer {
        override suspend fun getMe() = Me("me", listOf(Membership("home", "Home", CollectionRole.Editor)))

        override suspend fun pull(collectionId: String, after: Long): PullResponse {
            pulls += after
            return PullResponse(changes.drop(after.toInt()), changes.size.toLong(), more = false)
        }

        override suspend fun push(collectionId: String, records: List<SyncRecord>): PushResponse {
            pushed += records
            return PushResponse(emptyList(), emptyList())
        }

        override suspend fun getSettings() = settings
        override suspend fun putSettings(settings: String, first: Boolean) = settings
    }

    private val engine = SyncEngine(store, server, TimeZone.UTC) { Instant.parse("2026-12-01T10:00:00Z") }

    private fun id(n: Int) = "550e8400-e29b-41d4-a716-" + n.toString().padStart(12, '0')

    private fun plant(n: Int, name: String, day: Int) = RawRecord.read(
        home, "plants", """{"id":"${id(n)}","updatedAt":"2026-11-0${day}T10:00:00Z","nickname":"$name"}""",
    )

    /** JSON that can't be read, and a body that belongs to another record. */
    private val damaged = listOf("{", plant(9, "Elsewhere", 5).json)

    private suspend fun synced() = store.saveSyncState(home, SyncState(0, SyncKinds.all.joinToString(",")))

    private suspend fun syncHome() {
        val run = engine.syncAll()
        assertEquals(emptyMap(), run.failed)
    }

    @AfterTest
    fun close() = driver.close()

    @Test
    fun marksLeftByOlderVersionsSendOnlyTheCurrentRecordsAfterThePull() = runBlocking {
        synced()
        // The old app kept the record but moved its only change mark to a separate owner.
        for (n in 1..3) {
            queries.putRaw("collection", home.id, "plants", id(n), plant(n, "Original", 2).json, null)
            queries.putMark("dropped-collection", home.id, "plants", id(n), "old$n")
        }
        assertEquals(3, store.onlyHere(home).turnedAway.size)
        val local = plant(2, "Edited again", 3)
        val remote = plant(3, "Edited elsewhere", 4)
        store.saveLocal(listOf(local))
        changes += SyncRecord("plants", plant(1, "Older", 1).json)
        changes += SyncRecord("plants", remote.json)
        syncHome()

        assertEquals(listOf(plant(1, "Original", 2).json, local.json), pushed.map { it.data })
        assertEquals(local, store.find(local.key))
        assertEquals(remote, store.find(remote.key))
        assertTrue(store.onlyHere(home).records.isEmpty())
        syncHome()
        assertEquals(2, pushed.size)
    }

    @Test
    fun theServersCopyTakesThePlaceOfAnUnreadableRowAndTheRestOfThePageIsSaved() = runBlocking {
        for (body in damaged) for (waiting in listOf(true, false)) {
            changes.clear()
            pulls.clear()
            pushed.clear()
            synced()
            store.saveLocal(listOf(plant(1, "Edited here", 2)))
            if (!waiting) store.markSent(store.pending(home, plants, 10, null))
            queries.putRaw("collection", home.id, "plants", id(1), body, null)
            val page = listOf(plant(1, "From the server", 1), plant(2, "New", 1))
            changes += page.map { SyncRecord("plants", it.json) }

            syncHome()

            assertEquals(page.map { it.json }, store.list(home, "plants").map { it.json })
            assertEquals(2, store.syncState(home)?.cursor)
            assertTrue(store.pending(home, plants, 10, null).isEmpty())
            assertTrue(store.onlyHere(home).records.isEmpty())
            assertTrue(pushed.isEmpty())
            syncHome()
            assertEquals(listOf(0L, 2L), pulls)
            queries.deleteSpaceRecords(home.id)
        }
    }

    @Test
    fun theSweepFreesTheOtherPhotosAndKeepsTheImagesOfAnUnreadableRow() = runBlocking {
        val now = Instant.parse("2026-12-01T10:00:00Z")
        for (body in damaged) {
            val media = MemoryMediaStore { now }
            store.saveLocal((1..2).map {
                RawRecord.read(home, "photos", """{"id":"${id(it)}","updatedAt":"2026-10-01T10:00:00Z","deletedAt":"2026-10-01T10:00:00Z"}""")
            })
            for (n in 1..2) media.putPhoto(home, id(n), byteArrayOf(1), byteArrayOf(2))
            queries.putRaw("collection", home.id, "photos", id(1), body, null)

            DeletedMedia(store, media, TimeZone.UTC).freeDeleted(home, now)

            assertEquals(listOf(true, false), (1..2).map { media.hasPhoto(home, id(it), PhotoSize.Full) })
            queries.deleteSpaceRecords(home.id)
        }
    }

    @Test
    fun anUnreadableRowTheServerDoesNotHaveKeepsItsBodyAndItsChange() = runBlocking {
        for (body in damaged) {
            changes.clear()
            pushed.clear()
            synced()
            store.saveLocal(listOf(plant(1, "Only here", 1), plant(3, "Fine", 1)))
            queries.putRaw("collection", home.id, "plants", id(1), body, null)
            changes += SyncRecord("plants", plant(2, "New", 1).json)

            syncHome()

            assertEquals(1, store.syncState(home)?.cursor)
            assertEquals(listOf(plant(3, "Fine", 1).json), pushed.map { it.data })
            val left = store.pending(home, plants, 10, null).single()
            assertEquals(id(1), left.key.id)
            assertTrue(left.unreadable)
            assertEquals(body, queries.selectRaw("collection", home.id, "plants", id(1)).executeAsOne())
            // Every other read says so instead of leaving the record out of a list or a backup.
            assertFails { store.list(home, "plants") }
            assertFails { store.findMany(home, "plants", listOf(id(1))) }
            queries.deleteSpaceRecords(home.id)
        }
    }

    @Test
    fun unreadableSettingsDoNotStopTheCollections() = runBlocking {
        fun settings(n: Int) = """{"id":"${id(n)}","updatedAt":"2026-11-01T10:00:00Z"}"""
        for (n in listOf(1, 2)) {
            changes.clear()
            changes += SyncRecord("plants", plant(1, "Fern", 1).json)
            synced()
            settings = settings(1)
            queries.putRaw("person", me.id, "settings", id(n), "{", null)

            syncHome()

            assertEquals(settings, store.find(RawRecord.read(me, "settings", settings(1)).key)?.json)
            assertEquals(1, store.list(home, "plants").size)
            queries.deleteSpaceRecords(me.id)
            queries.deleteSpaceRecords(home.id)
        }
    }
}
