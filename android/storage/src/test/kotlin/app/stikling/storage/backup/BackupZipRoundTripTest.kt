package app.stikling.storage.backup

import app.stikling.core.media.MediaStore
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.PhotoSize
import app.stikling.storage.FileMediaStore
import java.io.File
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class BackupZipRoundTripTest : TempFolders() {

    @Test
    fun aTemporaryZipWithoutPartNumbersIsNeverAWholeBackup() = runTest {
        val source = Device()
        source.plant(1)
        val into = folder()
        val saved = File(into, export(source, into).fileNames.single())
        val partial = File(into, "stikling-${uuid(5)}.partial")
        saved.copyTo(partial)
        val target = Device()
        assertFailsWith<IncompleteBackup> { restore(partial, target) }
        assertTrue(target.store.list(collection, "plants").isEmpty())
    }

    @Test
    fun aWishOnAnOrderAndItsReceiptAreRestoredAndQueuedTogether() = runTest {
        val source = Device()
        val receipt = pdf("Order receipt")
        source.save("wishes", uuid(1)) { put("genus", "Hoya") }
        source.save("orders", uuid(2)) { put("sellerName", "Leaf") }
        source.save("orderItems", uuid(3)) {
            put("orderId", uuid(2))
            put("wishId", uuid(1))
            put("genus", "Hoya")
            put("future", true)
        }
        source.save("files", uuid(4)) {
            put("subjectType", "Order")
            put("subjectId", uuid(2))
            put("name", "receipt.pdf")
            put("contentType", "application/pdf")
            put("size", receipt.size)
            put("future", true)
        }
        source.media.putFile(collection, uuid(4), receipt)
        val into = folder()
        val archive = export(source, into)
        val restored = Device()
        restore(File(into, archive.fileNames.single()), restored)
        assertSameRecords(source.store, restored.store)
        assertContentEquals(receipt, restored.media.file(collection, uuid(4)))
        assertEquals(listOf(uuid(4)), restored.uploadedFiles())
        for (kind in listOf("orders", "orderItems", "wishes", "files")) {
            assertEquals(1, restored.store.pending(collection, setOf(kind), 10, null).size)
        }
    }

    private suspend fun seeded(): Device {
        val device = Device()
        device.save("plants", uuid(1)) {
            put("nickname", "Monstera")
            put("future", buildJsonObject { put("keep", 1.5) })
        }
        device.store.saveLocal(listOf(RawRecord.read(
            collection, "futureKind", """{"id":"${uuid(11)}","updatedAt":"$BEFORE","nested":{"future":[3]}}""",
        )))
        device.plant(2, deletedAt = LATER, updatedAt = LATER)
        device.save("propagations", uuid(3)) { put("nickname", "Cutting") }
        device.photo(4, plant = 1)
        device.photo(5, plant = 1, deletedAt = LATER, updatedAt = LATER)
        device.save("photos", uuid(6)) {
            put("subjectType", "Propagation")
            put("subjectId", uuid(3))
        }
        device.file(7, plant = 1)
        device.save("careLogs", uuid(8)) { put("plantId", uuid(1)) }
        device.save("timeline", uuid(9)) { put("subjectId", uuid(1)) }
        device.save("settings", uuid(10)) {
            put("theme", "Dark")
            put("easyDay", "2026-12-01")
            put("future", buildJsonObject { put("keep", true) })
        }
        device.images(4)
        device.images(5)
        device.media.putPhoto(collection, uuid(6), jpeg("full 6"), jpeg("small 6"), queue = false)
        device.media.putFile(collection, uuid(7), pdf("receipt"))
        return device
    }

    @Test
    fun potCoverAndPhotoSurviveRestoreAndQueueForSync() = runTest {
        val source = Device()
        source.save("pots", uuid(1)) { put("coverPhotoId", uuid(2)) }
        source.save("photos", uuid(2)) {
            put("subjectType", "Pot")
            put("subjectId", uuid(1))
            put("future", "keep")
        }
        source.images(2)
        val into = folder()
        val backup = export(source, into)
        val destination = Device()
        restore(File(into, backup.fileNames.single()), destination)
        assertSameRecords(source.store, destination.store)
        assertSameImages(source.media, destination.media, uuid(2))
        assertEquals(listOf(uuid(2)), destination.uploadedPhotos())
        assertEquals(2, destination.store.pending(collection, setOf("pots", "photos"), 10, null).size)
    }

    private suspend fun roundTrip(destination: Device) {
        val source = seeded()
        val into = folder()
        val result = export(source, into)
        val zip = File(into, "stikling-backup-2026-12-01.zip")

        assertEquals(listOf(zip.name), result.fileNames)
        assertEquals(true, result.complete)
        restore(zip, destination)

        assertSameRecords(source.store, destination.store)
        assertFalse("futureKind" in entryBytes(zip, "data.json").decodeToString())
        assertEquals(2, destination.store.pending(collection, setOf("plants"), 10, null).size)
        assertEquals(1, destination.store.pending(person, setOf("settings"), 10, null).size)
        assertEquals(listOf(uuid(4), uuid(6)), destination.uploadedPhotos())
        assertEquals(listOf(uuid(7)), destination.uploadedFiles())
        for (number in listOf(4, 6)) assertSameImages(source.media, destination.media, uuid(number))
        assertNull(destination.media.photo(collection, uuid(5), PhotoSize.Full))
        assertContentEquals(source.media.file(collection, uuid(7)), destination.media.file(collection, uuid(7)))
    }

    @Test
    fun unknownListsAreIgnoredWithoutQueuingChangesOrReplacingLocalRecords() = runTest {
        val zip = File(folder(), "new.zip")
        val data = """{"plants":[{"id":"${uuid(1)}","newField":7}],"futureKind":[{"id":"${uuid(2)}"}]}"""
        writeZip(zip, listOf("data.json" to data.encodeToByteArray()))
        val device = Device()
        restore(zip, device)
        assertEquals(emptyList(), device.store.pending(collection, setOf("futureKind"), 10, null))
        assertEquals(emptyList(), device.store.list(collection, "futureKind"))
        assertEquals("7", device.store.list(collection, "plants").single().data["newField"].toString())
    }

    @Test
    fun everythingComesBack() = runTest { roundTrip(Device()) }

    @Test
    fun everythingComesBackIntoFiles() = runTest {
        roundTrip(Device(media = FileMediaStore(folder().toPath(), Dispatchers.IO) { restoredAt }))
    }

    @Test
    fun fullSizeWithoutThumbnailCanBeExportedAgainButDoesNotCountAsComplete() = runTest {
        val source = Device()
        source.photo(2, plant = 1)
        source.media.putFetchedPhoto(collection, uuid(2), PhotoSize.Full, jpeg("original"))
        val into = folder()
        val device = Device()
        restore(File(into, export(source, into).fileNames.single()), device)
        val saved = export(device, into)
        assertEquals(0, saved.missingPhotos)
        assertFalse(saved.complete)
        assertEquals(1, saved.missingThumbnails)
        assertContentEquals(jpeg("original"), entryBytes(File(into, saved.fileNames.single()), "photos/${uuid(2)}.jpg"))
    }

    @Test
    fun aPhotoWithoutItsFullSizeAndAnotherWithoutItsThumbnailAreTwoMissingPhotos() = runTest {
        val source = Device()
        source.plant(1)
        source.photo(2, plant = 1)
        source.photo(3, plant = 1)
        source.media.putFetchedPhoto(collection, uuid(2), PhotoSize.Thumbnail, webp("small 2"))
        source.media.putFetchedPhoto(collection, uuid(3), PhotoSize.Full, webp("full 3"))
        val into = folder()

        val result = export(source, into)

        assertEquals(1, result.missingPhotos)
        assertEquals(1, result.missingThumbnails)
        assertFalse(result.complete)
    }

    @Test
    fun oneLargePlantSplitsAtThePickerLimitWithoutSeparatingThumbnails() = runTest {
        val source = Device()
        source.plant(1)
        for (number in 2..4) {
            source.photo(number, plant = 1)
            source.media.putPhoto(collection, uuid(number), jpeg("x".repeat(12_000)), jpeg("thumb"))
        }
        val into = folder()
        val limit = 20_000L
        val result = BackupZipWriter(source.store, source.media).export(
            collection, person, exportedAt, day, { File(into, it).outputStream() }, maxZipBytes = limit,
        )
        val parts = result.fileNames.map { File(into, it) }
        assertEquals(3, parts.size)
        assertTrue(parts.all { it.length() <= limit })
        BackupZipReader.read(parts, zone)
        val target = Device()
        BackupZipReader.restore(parts, target.store, target.media, collection, person, restoredAt, zone)
        for (number in 2..4) assertSameImages(source.media, target.media, uuid(number))
    }

    @Test
    fun aWebSmallBackupWithThumbnailsOnlyRestoresItsRecords() = runTest {
        val source = Device()
        source.plant(1)
        source.photo(2, plant = 1)
        source.images(2)
        source.file(3, plant = 1)
        source.media.putFile(collection, uuid(3), pdf("attached"))
        val into = folder()
        val whole = File(into, export(source, into).fileNames.single())
        // The web names a thumbnails-only backup with "-small" and writes no full-size photos or files.
        val small = File(into, "stikling-backup-small-2026-12-01.zip")
        writeZip(small, listOf(
            "data.json" to entryBytes(whole, "data.json"),
            "photos/${uuid(2)}-small.webp" to entryBytes(whole, "photos/${uuid(2)}-small.webp"),
        ))

        BackupZipReader.read(listOf(small), zone)
        val device = Device()
        val result = restore(small, device)

        assertSameRecords(source.store, device.store)
        assertEquals(1, result.photos)
        assertEquals(0, result.files)
        assertEquals(listOf(uuid(2)), device.uploadedPhotos())
        assertNull(device.media.photo(collection, uuid(2), PhotoSize.Full))
        assertNull(device.media.file(collection, uuid(3)))
    }

    @Test
    fun aBackupMissingAFullSizePhotoAndAFileStillRestoresWhatItHolds() = runTest {
        val source = Device()
        source.plant(1)
        source.photo(2, plant = 1)
        source.photo(3, plant = 1)
        source.images(3)
        source.file(4, plant = 1)
        source.file(5, plant = 1)
        source.media.putFile(collection, uuid(5), pdf("kept"))
        val into = folder()
        val made = export(source, into)
        assertEquals(1, made.missingPhotos)
        assertEquals(1, made.missingFiles)
        val zip = File(into, made.fileNames.single())

        BackupZipReader.read(listOf(zip), zone)
        val device = Device()
        val result = restore(zip, device)

        assertSameRecords(source.store, device.store)
        assertEquals(1, result.photos)
        assertEquals(1, result.files)
        assertSameImages(source.media, device.media, uuid(3))
        assertContentEquals(pdf("kept"), device.media.file(collection, uuid(5)))
        assertNull(device.media.photo(collection, uuid(2), PhotoSize.Full))
        assertNull(device.media.file(collection, uuid(4)))
    }

    @Test
    fun aLargeBackupIsSeveralWholeBackups() = runTest {
        val source = Device()
        for (number in 1..3) {
            source.plant(number)
            source.photo(number + 10, plant = number)
            source.images(number + 10)
        }
        val into = folder()

        val result = export(source, into, maxPartBytes = 50_000)

        assertEquals((1..3).map { "stikling-backup-2026-12-01-part-$it-of-3.zip" }, result.fileNames)
        val parts = result.fileNames.map { File(into, it) }
        val data = entryBytes(parts.first(), "data.json")
        for ((index, part) in parts.withIndex()) {
            val photo = uuid(index + 11)
            assertContentEquals(data, entryBytes(part, "data.json"))
            assertEquals(listOf("data.json", "photos/$photo.webp", "photos/$photo-small.webp"), entryNames(part))
        }

        val destination = Device()
        val resultTogether = BackupZipReader.restore(
            parts.reversed(), destination.store, destination.media, collection, person, restoredAt, zone,
        )
        assertEquals(3, resultTogether.photos)
        assertEquals(6, resultTogether.counts.added)
        val incomplete = Device()
        assertFailsWith<IncompleteBackup> { restore(parts.first(), incomplete) }
        assertEquals(emptyList(), incomplete.store.list(collection, "plants"))
        assertFailsWith<IncompleteBackup> { BackupZipReader.read(parts.drop(1), zone) }
        assertFailsWith<IncompleteBackup> { BackupZipReader.read(parts.map { parts.first() }, zone) }
        BackupZipReader.read(parts, zone)
        BackupZipReader.checkPartNames(parts.map { it.name.replace(".zip", " (1).zip") })
        assertFailsWith<IncompleteBackup> { BackupZipReader.checkPartNames(listOf(parts.first().name + ".partial")) }
        assertSameRecords(source.store, destination.store)
        for (number in 11..13) assertSameImages(source.media, destination.media, uuid(number))
    }

    @Test
    fun failureAfterWritingMediaRollsBackBytesAndBothUploadLists() = runTest {
        val into = folder()
        val zip = File(into, export(seeded(), into).fileNames.single())
        for (device in listOf(Device(), Device(media = FileMediaStore(folder().toPath(), Dispatchers.IO)))) {
            device.plant(42)
            val original = device.store.pending(collection, setOf("plants"), 10, null)
            device.media.putFetchedPhoto(collection, uuid(4), PhotoSize.Thumbnail, jpeg("old"))
            val failing = object : MediaStore by device.media {
                override suspend fun putFile(space: RecordSpace, id: String, bytes: ByteArray) {
                    device.media.putFile(space, id, bytes)
                    error("Storage full")
                }
            }
            assertFailsWith<IllegalStateException> { restore(zip, Device(device.store, failing)) }
            assertEquals(original, device.store.pending(collection, setOf("plants"), 10, null))
            assertEquals(emptyList(), device.store.list(person, "settings"))
            assertNull(device.media.photo(collection, uuid(4), PhotoSize.Full))
            assertContentEquals(jpeg("old"), device.media.photo(collection, uuid(4), PhotoSize.Thumbnail))
            assertNull(device.media.file(collection, uuid(7)))
            assertEquals(emptyList(), device.uploadedPhotos())
            assertEquals(emptyList(), device.uploadedFiles())
        }
    }

    @Test
    fun cancellationAtCommitUndoesEveryPart() = runTest {
        val into = folder()
        val parts = export(seeded(), into, maxPartBytes = 1).fileNames.map { File(into, it) }
        val device = Device()
        var checks = 0
        assertFailsWith<CancellationException> {
            BackupZipReader.restore(parts, device.store, device.media, collection, person, restoredAt, zone) {
                if (++checks == parts.size + 2) throw CancellationException()
            }
        }
        assertEquals(emptyList(), device.store.list(collection, "plants"))
        assertEquals(emptyList(), device.store.list(person, "settings"))
        assertEquals(emptyList(), device.uploadedPhotos())
        assertEquals(emptyList(), device.uploadedFiles())
        assertNull(device.media.photo(collection, uuid(4), PhotoSize.Full))
        assertNull(device.media.file(collection, uuid(7)))
    }

    @Test
    fun whatWasDeletedHereSinceComesBack() = runTest {
        val device = Device()
        device.plant(1)
        device.photo(2, plant = 1)
        device.photo(3, plant = 1)
        device.images(2)
        device.images(3)
        // Deleted when the backup was made
        device.file(4, plant = 1, deletedAt = LATER, updatedAt = LATER)
        val into = folder()
        export(device, into)

        device.plant(1, deletedAt = LATER, updatedAt = LATER)
        device.photo(2, plant = 1, deletedAt = LATER, updatedAt = LATER)
        device.photo(3, plant = 1, deletedAt = LATER, updatedAt = LATER)
        device.media.removePhoto(collection, uuid(3))
        // Alive here with its bytes, and older than the delete the backup has
        device.file(4, plant = 1)
        device.media.putFile(collection, uuid(4), pdf("old"))

        val result = restore(File(into, "stikling-backup-2026-12-01.zip"), device)

        assertEquals(3, result.counts.broughtBack)
        assertEquals(1, result.photos)
        assertEquals(listOf(uuid(2), uuid(3)), device.uploadedPhotos())
        assertContentEquals(webp("full 3"), device.media.photo(collection, uuid(3), PhotoSize.Full))
        assertNull(device.media.file(collection, uuid(4)))
        assertEquals(emptyList(), device.uploadedFiles())
    }

    @Test
    fun aFileBroughtBackWithItsBytesHereIsSentAgain() = runTest {
        val device = Device()
        device.plant(1)
        device.file(2, plant = 1)
        device.media.putFile(collection, uuid(2), pdf("kept"))
        device.media.unlistFileUploads(collection, device.media.fileUploads(collection, null, 100))
        val into = folder()
        export(device, into)
        // Deleted here since, with its bytes still kept
        device.file(2, plant = 1, deletedAt = LATER, updatedAt = LATER)
        device.media.putFetchedFile(collection, uuid(2), pdf("kept"))

        val result = restore(File(into, "stikling-backup-2026-12-01.zip"), device)

        assertEquals(0, result.files)
        assertEquals(listOf(uuid(2)), device.uploadedFiles())
        assertContentEquals(pdf("kept"), device.media.file(collection, uuid(2)))
    }

    @Test
    fun twoPartsThatRestoreBothSizesOfOnePhotoCountThePhotoOnceInEitherOrder() = runTest {
        val source = Device()
        source.plant(1)
        source.photo(2, plant = 1)
        source.images(2)
        val into = folder()
        val written = export(source, into)
        val original = File(into, written.fileNames.single())
        val data = "data.json" to entryBytes(original, "data.json")
        val fullName = "photos/${uuid(2)}.webp"
        val smallName = "photos/${uuid(2)}-small.webp"
        val full = File(into, "test-part-1-of-2.zip").also {
            writeZip(it, listOf(data, fullName to entryBytes(original, fullName)))
        }
        val thumbnail = File(into, "test-part-2-of-2.zip").also {
            writeZip(it, listOf(data, smallName to entryBytes(original, smallName)))
        }
        for (order in listOf(listOf(thumbnail, full), listOf(full, thumbnail))) {
            val target = Device()
            val result = BackupZipReader.restore(order, target.store, target.media, collection, person, restoredAt, zone)
            assertEquals(1, result.photos)
            assertSameImages(source.media, target.media, uuid(2))
            assertEquals(listOf(uuid(2)), target.uploadedPhotos())
        }
    }

    @Test
    fun aMissingThumbnailComesBackBesideAFullImageHere() = runTest {
        val source = Device()
        source.plant(1)
        source.photo(2, plant = 1)
        source.images(2)
        val into = folder()
        export(source, into)
        val device = Device()
        device.plant(1)
        device.photo(2, plant = 1)
        device.media.putFetchedPhoto(collection, uuid(2), PhotoSize.Full, webp("full here"))

        val result = restore(File(into, "stikling-backup-2026-12-01.zip"), device)

        // The web counts the newly restored thumbnail, and the next sync must see it even
        // when an earlier restore or an offline copy had already put the full image here.
        assertEquals(1, result.photos)
        assertContentEquals(webp("full here"), device.media.photo(collection, uuid(2), PhotoSize.Full))
        assertContentEquals(webp("small 2"), device.media.photo(collection, uuid(2), PhotoSize.Thumbnail))
        assertEquals(listOf(uuid(2)), device.uploadedPhotos())
        assertEquals(0, restore(File(into, "stikling-backup-2026-12-01.zip"), device).photos)
    }

    @Test
    fun bytesThatArentHereAreAskedForAndCounted() = runTest {
        val source = Device()
        source.plant(1)
        for (number in 2..4) source.photo(number, plant = 1)
        source.file(5, plant = 1)
        source.file(6, plant = 1)
        source.images(2)
        source.media.putFetchedPhoto(collection, uuid(3), PhotoSize.Thumbnail, webp("small 3"))
        source.media.putFile(collection, uuid(5), pdf("here"))
        val photosAsked = mutableListOf<String>()
        val filesAsked = mutableListOf<String>()
        val into = folder()

        val result = export(
            source,
            into,
            fetchFullPhoto = { photosAsked += it },
            fetchFile = { filesAsked += it },
        )

        assertEquals(listOf(uuid(3), uuid(4)), photosAsked)
        assertEquals(listOf(uuid(6)), filesAsked)
        assertEquals(2, result.missingPhotos)
        assertEquals(1, result.missingFiles)
        assertEquals(false, result.complete)
        assertEquals(
            listOf(
                "data.json",
                "photos/${uuid(2)}.webp",
                "photos/${uuid(2)}-small.webp",
                "photos/${uuid(3)}-small.webp",
                "files/${uuid(5)}.pdf",
            ),
            entryNames(File(into, result.fileNames.single())),
        )
    }

    @Test
    fun bytesThatCanBeFetchedGoIn() = runTest {
        val source = Device()
        source.plant(1)
        source.photo(2, plant = 1)
        source.file(3, plant = 1)
        source.media.putFetchedPhoto(collection, uuid(2), PhotoSize.Thumbnail, webp("small"))

        val result = export(
            source,
            folder(),
            fetchFullPhoto = { source.media.putFetchedPhoto(collection, it, PhotoSize.Full, webp("full")) },
            fetchFile = { source.media.putFetchedFile(collection, it, pdf("fetched")) },
        )

        assertEquals(true, result.complete)
    }

    @Test
    fun anExportThatFailsLeavesNoReadableFile() = runTest {
        val source = Device()
        source.plant(1)
        source.file(2, plant = 1)
        val into = folder()

        runCatching { export(source, into, fetchFile = { error("No network") }) }
            .let { assertEquals("No network", it.exceptionOrNull()?.message) }

        val written = File(into, "stikling-backup-2026-12-01.zip")
        assertEquals(true, runCatching { ZipFile(written).close() }.isFailure)
    }
}
