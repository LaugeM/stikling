package app.stikling.storage.backup

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.stikling.core.backup.protectRestore
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.isDeleted
import app.stikling.storage.RestoreSourceChanged
import app.stikling.storage.SqlRecordStore
import app.stikling.storage.db.RecordDatabase
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.put

class BackupSafetyCopyTest : TempFolders() {
    @Test
    fun aSecondSpellingOfIdCannotMoveARecordToAnotherKey() = runTest {
        for (kind in listOf("plants", "files")) {
            val source = Device()
            source.save(kind, uuid(1)) { put("Id", uuid(2)) }
            if (kind == "files") source.media.putFile(collection, uuid(1), pdf("receipt"))
            val out = folder()
            val saved = export(source, out)
            assertTrue(saved.complete)
            val zip = File(out, saved.fileNames.single())
            assertFailsWith<IncompleteBackup> {
                BackupZipReader.verify(listOf(zip), source.store, collection, person, zone)
            }
        }
    }

    @Test
    fun safetyCopyRejectsALiveSyncAttachmentReadAsDeletedByTheBackup() = runTest {
        val source = Device()
        val id = uuid(1)
        source.save("files", id) { put("DeletedAt", LATER) } // exact deletedAt is null
        source.media.putFile(collection, id, pdf("keep"))
        val before = source.store.list(collection, "files").single()
        val out = folder()
        val saved = export(source, out)
        val zip = File(out, saved.fileNames.single())
        // checkRestoreRows in db.js refuses this too: a restore reads the last
        // spelling, and cannot guarantee to bring back the attachment as live.
        assertFailsWith<IncompleteBackup> {
            BackupZipReader.verify(listOf(zip), source.store, collection, person, zone)
        }
        assertEquals(before, source.store.list(collection, "files").single())
        assertContentEquals(pdf("keep"), source.media.file(collection, id))
    }

    @Test
    fun safetyCopyRejectsAnExactDeletionThatTheZipWouldReadAsLive() = runTest {
        // With no media, a boolean comparison used to pass: false == false.
        for (kind in listOf("plants", "files")) {
            val source = Device()
            val id = uuid(1)
            source.save(kind, id, updatedAt = LATER, deletedAt = LATER) { put("DeletedAt", JsonNull) }
            if (kind == "files") source.media.putFile(collection, id, pdf("keep"))
            val before = source.store.list(collection, kind).single()
            val out = folder()
            val zip = File(out, export(source, out).fileNames.single())
            assertFailsWith<IncompleteBackup> {
                BackupZipReader.verify(listOf(zip), source.store, collection, person, zone)
            }
            assertEquals(before, source.store.list(collection, kind).single())
            if (kind == "files") assertContentEquals(pdf("keep"), source.media.file(collection, id))
            // The same ZIP is still readable when the user explicitly skips a safety copy.
            val target = Device()
            restore(zip, target)
            assertFalse(target.store.list(collection, kind).single().isDeleted())
        }
    }

    @Test
    fun safetyCopyRejectsDifferentUpdateOrDeletionTimesEvenOneTickApart() = runTest {
        for (field in listOf("UpdatedAt", "DeletedAt")) {
            val source = Device()
            val id = uuid(1)
            val oneTickLater = "2026-11-05T12:00:00.0000001Z"
            // The exact stamp is later than the last spelling in the row.
            source.save("files", id, updatedAt = oneTickLater, deletedAt = oneTickLater.takeIf { field == "DeletedAt" }) {
                put(field, LATER)
            }
            source.media.putFile(collection, id, pdf("keep"))
            val before = source.store.list(collection, "files").single()
            val out = folder()
            val zip = File(out, export(source, out).fileNames.single())
            assertFailsWith<IncompleteBackup> {
                BackupZipReader.verify(listOf(zip), source.store, collection, person, zone)
            }
            assertEquals(before, source.store.list(collection, "files").single())
            assertContentEquals(pdf("keep"), source.media.file(collection, id))
        }
    }

    @Test
    fun safetyCopyAllowsEquivalentStampsWithAnotherOffsetAndFractionSpelling() = runTest {
        val source = Device()
        val exact = "2026-11-05T12:00:00.1250040Z"
        val same = "2026-11-05T13:00:00.125004+01:00"
        source.save("plants", uuid(1), updatedAt = exact, deletedAt = exact) {
            put("UpdatedAt", same)
            put("DeletedAt", same)
        }
        val out = folder()
        val zip = File(out, export(source, out).fileNames.single())
        BackupZipReader.verify(listOf(zip), source.store, collection, person, zone)
    }

    @Test
    fun aLivePhotoItsThumbnailAndAnAttachmentAreRequiredOnlyForSafetyCopies() = runTest {
        val source = Device()
        source.plant(1)
        source.photo(2, 1)
        source.images(2)
        source.file(3, 1)
        source.media.putFile(collection, uuid(3), pdf("receipt"))
        val out = folder()
        val zip = File(out, export(source, out).fileNames.single())
        BackupZipReader.verify(listOf(zip), source.store, collection, person, zone)
        val entries = entryNames(zip).map { it to entryBytes(zip, it) }
        val media = entries.filter { it.first != DATA_ENTRY }
        assertEquals(3, media.size)
        for (missing in media) {
            val partial = File(out, "older.zip")
            writeZip(partial, entries.filter { it.first != missing.first })
            assertFailsWith<IncompleteBackup> {
                BackupZipReader.verify(listOf(partial), source.store, collection, person, zone)
            }
            val target = Device()
            restore(partial, target)
            assertSameRecords(source.store, target.store)
        }
    }

    @Test
    fun aDataSizeLimitInTheWriterOffersRetryBeforeRestoring() = runTest {
        val source = Device()
        source.plant(1)
        val actions = mutableListOf<String>()
        val out = folder()
        // Exercise the writer's require for data.json with a tiny ZIP limit instead of allocating 100 MiB.
        protectRestore(
            hasContent = { true },
            saveWholeCopy = {
                val limit = if (actions.isEmpty()) 1L else Long.MAX_VALUE
                actions += "save"
                BackupZipWriter(source.store, source.media).export(collection, person, exportedAt, day,
                    open = { File(out, it).outputStream() }, maxZipBytes = limit).complete
            },
            retryRatherThanSkip = {
                assertEquals(listOf("save"), actions)
                actions += "retry"
                true
            },
            restore = { actions += "restore" },
        )
        assertEquals(listOf("save", "retry", "save", "restore"), actions)
    }

    @Test
    fun anEditAlreadyHoldingThePullLockFinishesBeforeTheGuardedCommit() = runTest {
        val source = Device()
        source.plant(1, updatedAt = LATER)
        val out = folder()
        val zip = File(out, export(source, out).fileNames.single())
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            RecordDatabase.Schema.create(driver)
            val store = SqlRecordStore(RecordDatabase(driver), StandardTestDispatcher(testScheduler))
            Device(store).plant(1)
            val guarded = store.forRestore(collection, person)
            val restoring = store.withPullLock {
                val old = store.list(collection, "plants").single()
                val edit = RawRecord.read(collection, "plants", old.json.replace("Plant 1", "Edited"))
                val job = async {
                    assertFailsWith<RestoreSourceChanged> { restore(zip, Device(guarded)) }
                }
                // Run every ready task. Only the edit's lock can hold the restore back now.
                testScheduler.runCurrent()
                assertFalse(job.isCompleted)
                store.saveLocal(listOf(edit))
                job
            }
            restoring.await()
            assertTrue("Edited" in store.list(collection, "plants").single().json)
        } finally {
            driver.close()
        }
    }
}
