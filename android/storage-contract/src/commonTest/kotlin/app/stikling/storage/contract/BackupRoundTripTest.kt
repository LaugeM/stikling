package app.stikling.storage.contract

import app.stikling.core.backup.BackupExport
import app.stikling.core.backup.BackupFile
import app.stikling.core.backup.BackupFormatException
import app.stikling.core.backup.BackupLists
import app.stikling.core.backup.BackupRestore
import app.stikling.core.backup.MergeCounts
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A backup written from one store and restored into another, which is what moving a collection
 * between two devices amounts to.
 */
class BackupRoundTripTest {
    private val collection = RecordSpace(RecordOwner.Collection, "local")
    private val person = RecordSpace(RecordOwner.Person, "local")
    private val zone = TimeZone.UTC
    private val now = Instant.parse("2026-11-22T12:00:00Z")

    private val plantId = "550e8400-e29b-41d4-a716-446655440000"
    private val otherPlantId = "550e8400-e29b-41d4-a716-446655440001"
    private val photoId = "550e8400-e29b-41d4-a716-446655440002"
    private val settingId = "550e8400-e29b-41d4-a716-446655440003"
    private val goneId = "550e8400-e29b-41d4-a716-446655440004"

    private val first = "2026-11-01T12:00:00.0000000+00:00"
    private val later = "2026-11-05T12:00:00.0000000+00:00"
    private val earlier = "2026-10-01T12:00:00.0000000+00:00"
    private val deletion = "2026-10-20T12:00:00.0000000+00:00"

    private fun record(
        space: RecordSpace,
        kind: String = "plants",
        id: String,
        updatedAt: String = first,
        deletedAt: String? = null,
        unknown: String? = null,
    ): RawRecord {
        val json = buildJsonObject {
            put("id", id)
            put("createdAt", first)
            put("updatedAt", updatedAt)
            if (deletedAt != null) put("deletedAt", deletedAt)
            if (unknown != null) put("futureField", unknown)
        }
        return RawRecord.read(space, kind, json.toString())
    }

    /** A store saves one space per call. */
    private suspend fun RecordStore.saveAll(records: List<RawRecord>) {
        records.groupBy { it.key.space }.values.forEach { saveLocal(it) }
    }

    private fun text(record: RawRecord, field: String) = (record.data[field] as JsonPrimitive).content

    @Test
    fun aBackupRestoredIntoAnEmptyStoreAddsEveryRecord() = runTest {
        val source = MemoryRecordStore()
        source.saveAll(
            listOf(
                record(collection, id = plantId),
                record(collection, id = otherPlantId),
                record(collection, kind = "photos", id = photoId),
                record(person, kind = "settings", id = settingId),
            ),
        )

        val backup = BackupExport.export(source, collection, person, now)
        val target = MemoryRecordStore()
        val result = BackupRestore.restore(target, backup, collection, person, now, zone)

        assertEquals(MergeCounts(4, 0, 0, 0), result.counts)
        assertEquals(listOf(plantId, otherPlantId), target.list(collection, "plants").map { it.key.id })
        assertEquals(listOf(photoId), target.list(collection, "photos").map { it.key.id })
        // Settings belong to the person, and everything else to the collection
        assertEquals(listOf(settingId), target.list(person, "settings").map { it.key.id })
        assertTrue(target.list(collection, "settings").isEmpty())
        assertTrue(target.list(person, "plants").isEmpty())
    }

    @Test
    fun aTombstoneAndAnUnknownFieldTravelWithTheBackup() = runTest {
        val source = MemoryRecordStore()
        source.saveAll(
            listOf(
                record(collection, id = plantId, unknown = "kept"),
                record(collection, id = goneId, deletedAt = deletion),
            ),
        )

        val backup = BackupExport.export(source, collection, person, now)
        val target = MemoryRecordStore()
        BackupRestore.restore(target, backup, collection, person, now, zone)

        val live = target.list(collection, "plants").single { it.key.id == plantId }
        assertEquals("kept", text(live, "futureField"))
        assertEquals(first, text(live, "updatedAt"))

        // A delete in the file is carried over, so a restore doesn't bring back what was deleted elsewhere
        val gone = target.list(collection, "plants").single { it.key.id == goneId }
        assertEquals(deletion, text(gone, "deletedAt"))
    }

    @Test
    fun aNewerCopyHereIsKeptAndAnOlderOneIsReplaced() = runTest {
        val source = MemoryRecordStore()
        source.saveAll(
            listOf(
                record(collection, id = plantId),
                record(collection, id = otherPlantId),
            ),
        )

        val backup = BackupExport.export(source, collection, person, now)
        val target = MemoryRecordStore()
        target.saveAll(
            listOf(
                record(collection, id = plantId, updatedAt = later, unknown = "here"),
                record(collection, id = otherPlantId, updatedAt = earlier),
            ),
        )

        val result = BackupRestore.restore(target, backup, collection, person, now, zone)

        assertEquals(MergeCounts(0, 1, 0, 1), result.counts)
        val kept = target.list(collection, "plants").single { it.key.id == plantId }
        assertEquals(later, text(kept, "updatedAt"))
        assertEquals("here", text(kept, "futureField"))
        val replaced = target.list(collection, "plants").single { it.key.id == otherPlantId }
        assertEquals(first, text(replaced, "updatedAt"))
    }

    @Test
    fun aPlantDeletedHereComesBackWithTheTimeOfTheRestore() = runTest {
        val source = MemoryRecordStore()
        source.saveAll(listOf(record(collection, id = plantId, unknown = "kept")))

        val backup = BackupExport.export(source, collection, person, now)
        val target = MemoryRecordStore()
        target.saveAll(listOf(record(collection, id = plantId, updatedAt = deletion, deletedAt = deletion)))

        val result = BackupRestore.restore(target, backup, collection, person, now, zone)

        assertEquals(MergeCounts(0, 0, 1, 0), result.counts)
        val broughtBack = target.list(collection, "plants").single()
        assertEquals("2026-11-22T12:00:00.0000000+00:00", text(broughtBack, "updatedAt"))
        assertNull(broughtBack.data["deletedAt"])
        // Only updatedAt changed: the rest of the record is as the file had it
        assertEquals(first, text(broughtBack, "createdAt"))
        assertEquals("kept", text(broughtBack, "futureField"))
    }

    @Test
    fun aPlantBroughtBackGetsTheSameDateInEverySpelling() = runTest {
        val json = """{"id":"$plantId","createdAt":"$first","updatedAt":"$first","UpdatedAt":"$first"}"""
        val source = MemoryRecordStore()
        source.saveLocal(listOf(RawRecord.read(collection, "plants", json)))
        val backup = BackupExport.export(source, collection, person, now)
        val target = MemoryRecordStore()
        target.saveAll(listOf(record(collection, id = plantId, updatedAt = deletion, deletedAt = deletion)))

        val result = BackupRestore.restore(target, backup, collection, person, now, zone)

        assertEquals(MergeCounts(0, 0, 1, 0), result.counts)
        val broughtBack = target.list(collection, "plants").single()
        assertEquals("2026-11-22T12:00:00.0000000+00:00", text(broughtBack, "updatedAt"))
        assertEquals("2026-11-22T12:00:00.0000000+00:00", text(broughtBack, "UpdatedAt"))
    }

    @Test
    fun aPhotoDeletedHereIsListedAsBroughtBack() = runTest {
        val source = MemoryRecordStore()
        source.saveAll(listOf(record(collection, kind = "photos", id = photoId)))

        val backup = BackupExport.export(source, collection, person, now)
        val target = MemoryRecordStore()
        target.saveAll(listOf(record(collection, kind = "photos", id = photoId, updatedAt = deletion, deletedAt = deletion)))

        val result = BackupRestore.restore(target, backup, collection, person, now, zone)

        assertEquals(listOf(photoId), result.restoredPhotoIds)
        assertTrue(result.restoredFileIds.isEmpty())
        assertEquals(MergeCounts(0, 0, 1, 0), result.counts)
    }

    @Test
    fun restoredRecordsAreOnTheChangeList() = runTest {
        val source = MemoryRecordStore()
        source.saveAll(
            listOf(
                record(collection, id = plantId),
                record(collection, kind = "photos", id = photoId),
                record(person, kind = "settings", id = settingId),
            ),
        )

        val backup = BackupExport.export(source, collection, person, now)
        val target = MemoryRecordStore()
        BackupRestore.restore(target, backup, collection, person, now, zone)

        val collected = target.pending(collection, setOf("plants", "photos"), 10, null).map { it.key.id }
        assertEquals(listOf(photoId, plantId), collected)
        val personal = target.pending(person, setOf("settings"), 10, null).map { it.key.id }
        assertEquals(listOf(settingId), personal)
    }

    @Test
    fun unreadableLocalDatesDoNotStopRestoreOrHideAValidUpdate() = runTest {
        val target = MemoryRecordStore()
        val broken = record(collection, id = plantId, updatedAt = "bad")
        val photo = record(collection, "photos", photoId, updatedAt = earlier, deletedAt = "bad")
        val newer = record(collection, id = otherPlantId, updatedAt = later, deletedAt = "bad")
        target.saveLocal(listOf(broken, photo, newer))
        val plants = listOf(record(collection, id = plantId), record(collection, id = otherPlantId))
        val repaired = record(collection, "photos", photoId)
        val source = MemoryRecordStore()
        source.saveLocal(plants + repaired)
        val file = BackupExport.export(source, collection, person, now)

        val result = BackupRestore.restore(target, file, collection, person, now, zone)

        assertEquals(MergeCounts(0, 2, 0, 1), result.counts)
        assertEquals(plants.first().data, target.find(broken.key)?.data)
        assertEquals(repaired.data, target.find(photo.key)?.data)
        assertEquals(newer.data, target.find(newer.key)?.data)
    }

    @Test
    fun aBadDateInALaterListPreventsEveryWriteEvenForADirectlyConstructedFile() = runTest {
        val target = MemoryRecordStore()
        val plant = record(collection, id = plantId)
        val settings = record(person, "settings", settingId, deletedAt = "bad")
        val file = BackupFile(exportedAt = now, lists = mapOf(
            "plants" to listOf(plant.data),
            "settings" to listOf(settings.data),
        ))

        assertFailsWith<BackupFormatException> {
            BackupRestore.restore(target, file, collection, person, now, zone)
        }
        assertNull(target.find(plant.key))
        assertTrue(target.pending(collection, setOf("plants"), 10, null).isEmpty())
    }

    @Test
    fun exportAndRestoreRequireBothSpacesToHaveTheRightOwner() = runTest {
        val store = MemoryRecordStore()
        val file = BackupFile.read("""{"plants":[{"id":"$plantId"}]}""", zone)
        for ((plants, settings) in listOf(person to person, collection to collection)) {
            assertFailsWith<IllegalArgumentException> { BackupExport.export(store, plants, settings, now) }
            assertFailsWith<IllegalArgumentException> {
                BackupRestore.restore(store, file, plants, settings, now, zone)
            }
        }
    }

    @Test
    fun aMissingUpdateDateGetsTheMinimumTimestampOnTheChangeList() = runTest {
        val target = MemoryRecordStore()
        val file = BackupFile.read("""{"plants":[{"id":"$plantId","futureField":"kept"}]}""", zone)

        BackupRestore.restore(target, file, collection, person, now, zone)

        val plant = target.pending(collection, setOf("plants"), 10, null).single().record!!
        assertEquals("0001-01-01T00:00:00+00:00", text(plant, "updatedAt"))
        assertEquals("kept", text(plant, "futureField"))
    }

    @Test
    fun anEmptyStoreExportsEveryListEmpty() = runTest {
        val source = MemoryRecordStore()
        val backup = BackupExport.export(source, collection, person, now)

        assertEquals(BackupLists.all.size, backup.lists.size)
        assertTrue(backup.records(BackupLists.plants).isEmpty())
        assertEquals(BackupLists.all.map { it.property }.toSet(), backup.lists.keys)
    }
}
