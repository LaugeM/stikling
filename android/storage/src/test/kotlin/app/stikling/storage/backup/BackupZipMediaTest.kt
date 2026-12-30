package app.stikling.storage.backup

import app.stikling.core.sync.PhotoSize
import app.stikling.storage.FileMediaStore
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.put

/** Images and files that are only partly there, from one device through a backup to an empty one. */
class BackupZipMediaTest : TempFolders() {
    private fun device() = Device(media = FileMediaStore(folder().toPath(), Dispatchers.IO) { restoredAt })

    private fun smallPicture(): ByteArray {
        val image = BufferedImage(4, 3, BufferedImage.TYPE_INT_RGB)
        image.setRGB(1, 1, Color.GREEN.rgb)
        return ByteArrayOutputStream().use { out ->
            check(ImageIO.write(image, "jpg", out))
            out.toByteArray()
        }
    }

    private suspend fun backUp(source: Device): Pair<BackupWriteResult, File> {
        val output = folder()
        val built = export(source, output)
        return built to File(output, built.fileNames.single())
    }

    @Test
    fun aBackupWithBothImagesRestoresBothIntoAnEmptyDevice() = runTest {
        val source = device()
        source.plant(1)
        source.photo(2, 1)
        val image = smallPicture()
        source.media.putPhoto(collection, uuid(2), image, image, queue = false)
        val (built, zip) = backUp(source)
        assertTrue(built.complete)

        val target = device()
        restore(zip, target)
        assertSameRecords(source.store, target.store)
        assertContentEquals(image, target.media.photo(collection, uuid(2), PhotoSize.Thumbnail))
        assertContentEquals(image, target.media.photo(collection, uuid(2), PhotoSize.Full))
    }

    @Test
    fun aThumbnailWithoutItsFullImageIsRestored() = runTest {
        val source = device()
        source.plant(1)
        source.photo(2, 1)
        val image = smallPicture()
        source.media.putFetchedPhoto(collection, uuid(2), PhotoSize.Thumbnail, image)
        val (built, zip) = backUp(source)
        assertEquals(1, built.missingPhotos)
        assertFalse(built.complete)
        val archived = entryBytes(zip, "photos/${uuid(2)}-small.jpg")
        assertContentEquals(image, archived)
        assertEquals(4, ImageIO.read(ByteArrayInputStream(archived)).width)

        val target = device()
        // As on the web, a photo that only got its thumbnail back counts and is sent to the server.
        assertEquals(1, restore(zip, target).photos)
        assertSameRecords(source.store, target.store)
        assertNull(target.media.photo(collection, uuid(2), PhotoSize.Full))
        assertEquals(listOf(uuid(2)), target.uploadedPhotos())
        assertContentEquals(archived, target.media.photo(collection, uuid(2), PhotoSize.Thumbnail))
    }

    @Test
    fun aFileThatIsNotHereCountsAsMissingAndItsRecordIsRestored() = runTest {
        val source = device()
        source.plant(1)
        source.file(2, 1)
        val (built, zip) = backUp(source)
        assertFalse(built.complete)
        assertEquals(1, built.missingFiles)
        val target = device()
        restore(zip, target)
        assertSameRecords(source.store, target.store)
        assertNull(target.media.file(collection, uuid(2)))
    }

    @Test
    fun anEmptyFileCountsAsMissing() = runTest {
        val source = device()
        source.plant(1)
        source.file(2, 1)
        // The record is whole, but the bytes on the device were cut off
        source.media.putFetchedFile(collection, uuid(2), byteArrayOf())
        assertTrue(source.media.hasFile(collection, uuid(2)))
        assertEquals(0L, source.media.fileBytes(collection, uuid(2)))

        val (built, zip) = backUp(source)
        val target = device()
        val restored = restore(zip, target)
        assertSameRecords(source.store, target.store)
        assertEquals(0, restored.files)
        assertNull(target.media.file(collection, uuid(2)))
        assertNotNull(source.media.file(collection, uuid(2)))
        assertEquals(1, built.missingFiles)
        assertFalse(built.complete)
    }

    @Test
    fun aDamagedFullImageCountsAsMissingAndItsThumbnailIsRestored() = runTest {
        val source = device()
        source.plant(1)
        source.photo(2, 1)
        val image = smallPicture()
        source.media.putPhoto(collection, uuid(2), "not an image".encodeToByteArray(), image, queue = false)
        val (built, zip) = backUp(source)
        assertEquals(1, built.missingPhotos)
        assertFalse(built.complete)

        assertEquals(listOf("data.json", "photos/${uuid(2)}-small.jpg"), entryNames(zip))

        val target = device()
        assertEquals(1, restore(zip, target).photos)
        assertNull(target.media.photo(collection, uuid(2), PhotoSize.Full))
        assertContentEquals(image, target.media.photo(collection, uuid(2), PhotoSize.Thumbnail))
        assertEquals(listOf(uuid(2)), target.uploadedPhotos())
    }

    @Test
    fun aDeletedPhotoWithOnlyAThumbnailHereIsSentWhenItComesBack() = runTest {
        val device = device()
        device.plant(1)
        device.photo(2, 1)
        val (_, zip) = backUp(device)
        device.media.putFetchedPhoto(collection, uuid(2), PhotoSize.Thumbnail, smallPicture())
        device.photo(2, 1, deletedAt = LATER, updatedAt = LATER)

        val result = restore(zip, device)

        assertEquals(1, result.counts.broughtBack)
        assertEquals(0, result.photos)
        assertEquals(listOf(uuid(2)), device.uploadedPhotos())
    }

    @Test
    fun damagedBytesHereAreFetchedAgainForABackup() = runTest {
        val source = device()
        source.plant(1)
        source.photo(2, 1)
        source.file(3, 1)
        for (size in PhotoSize.entries) source.media.putFetchedPhoto(collection, uuid(2), size, byteArrayOf())
        source.media.putFetchedFile(collection, uuid(3), "cut".encodeToByteArray())
        val image = smallPicture()
        val output = folder()

        val result = BackupZipWriter(source.store, source.media).export(
            collection, person, exportedAt, day, { File(output, it).outputStream() },
            fetchFullPhoto = { source.media.putFetchedPhoto(collection, it, PhotoSize.Full, image) },
            fetchThumbnail = { source.media.putFetchedPhoto(collection, it, PhotoSize.Thumbnail, image) },
            fetchFile = { source.media.putFetchedFile(collection, it, pdf("whole")) },
        )

        assertTrue(result.complete)
        val zip = File(output, result.fileNames.single())
        assertContentEquals(image, entryBytes(zip, "photos/${uuid(2)}.jpg"))
        assertContentEquals(pdf("whole"), entryBytes(zip, "files/${uuid(3)}.pdf"))
    }

    @Test
    fun damagedBytesThatCannotBeFetchedAreLeftOutOfTheBackupAndStayHere() = runTest {
        val source = device()
        source.plant(1)
        source.photo(2, 1)
        source.file(3, 1)
        val damaged = "not an image".encodeToByteArray()
        for (size in PhotoSize.entries) source.media.putFetchedPhoto(collection, uuid(2), size, damaged)
        source.media.putFetchedFile(collection, uuid(3), damaged)

        val (built, zip) = backUp(source)

        assertEquals(listOf("data.json"), entryNames(zip))
        assertEquals(listOf(1, 1), listOf(built.missingPhotos, built.missingFiles))
        assertContentEquals(damaged, source.media.photo(collection, uuid(2), PhotoSize.Full))
        assertContentEquals(damaged, source.media.file(collection, uuid(3)))
    }

    @Test
    fun damagedBytesHereAreReplacedByTheOnesInABackup() = runTest {
        val source = device()
        source.plant(1)
        source.photo(2, 1)
        source.photo(4, 1)
        source.file(3, 1)
        for (n in listOf(2, 4)) source.media.putPhoto(collection, uuid(n), webp("full"), webp("small"))
        source.media.putFile(collection, uuid(3), pdf("whole"))
        val (_, zip) = backUp(source)
        val target = device()
        for (size in PhotoSize.entries) target.media.putFetchedPhoto(collection, uuid(2), size, byteArrayOf())
        target.media.putFetchedPhoto(collection, uuid(4), PhotoSize.Full, webp("full"))
        target.media.putFetchedPhoto(collection, uuid(4), PhotoSize.Thumbnail, byteArrayOf())
        target.media.putFetchedFile(collection, uuid(3), byteArrayOf())

        val result = restore(zip, target)

        assertEquals(listOf(2, 1), listOf(result.photos, result.files))
        for (n in listOf(2, 4)) assertSameImages(source.media, target.media, uuid(n))
        assertContentEquals(pdf("whole"), target.media.file(collection, uuid(3)))
        assertEquals(listOf(uuid(2), uuid(4)), target.uploadedPhotos().sorted())
        assertEquals(listOf(uuid(3)), target.uploadedFiles())
    }

    @Test
    fun aThumbnailCutOffInABackupDoesNotReplaceAWholeOneHere() = runTest {
        val source = device()
        source.plant(1)
        source.photo(2, 1)
        // The header says 100 bytes, but only the start is there.
        val cut = "RIFF\u0064\u0000\u0000\u0000WEBPsmall".encodeToByteArray()
        source.media.putPhoto(collection, uuid(2), webp("full"), cut)
        val (_, zip) = backUp(source)
        assertContentEquals(cut, entryBytes(zip, "photos/${uuid(2)}-small.webp"))
        val target = device()
        target.media.putFetchedPhoto(collection, uuid(2), PhotoSize.Thumbnail, webp("small"))

        assertEquals(1, restore(zip, target).photos)

        assertContentEquals(webp("small"), target.media.photo(collection, uuid(2), PhotoSize.Thumbnail))
        assertContentEquals(webp("full"), target.media.photo(collection, uuid(2), PhotoSize.Full))
    }

    @Test
    fun whatOnlyOneSpellingCallsDeletedKeepsItsImagesInTheBackup() = runTest {
        val source = device()
        source.plant(1)
        // Photo 2 and file 4 are deleted to sync alone, photo 3 and file 5 to the web alone
        for ((number, syncDeleted) in listOf(2 to LATER, 3 to null)) {
            source.save("photos", uuid(number), deletedAt = syncDeleted) {
                put("subjectType", "Plant")
                put("subjectId", uuid(1))
                put("DeletedAt", if (syncDeleted == null) LATER else null)
            }
        }
        for ((number, syncDeleted) in listOf(4 to LATER, 5 to null)) {
            source.save("files", uuid(number), deletedAt = syncDeleted) {
                put("subjectType", "Plant")
                put("subjectId", uuid(1))
                put("size", 100)
                put("DeletedAt", if (syncDeleted == null) LATER else null)
            }
        }
        val image = smallPicture()
        for (number in 2..3) source.media.putPhoto(collection, uuid(number), image, image, queue = false)
        for (number in 4..5) source.media.putFile(collection, uuid(number), pdf("both"))
        val (_, zip) = backUp(source)

        val saved = entryNames(zip)
        for (number in 2..3) assertContentEquals(image, entryBytes(zip, "photos/${uuid(number)}.jpg"))
        for (number in 4..5) assertContentEquals(pdf("both"), entryBytes(zip, "files/${uuid(number)}.pdf"))
        assertEquals(7, saved.size)
    }

    @Test
    fun whatOnlyOneSpellingCallsDeletedIsNotMissedWhenItIsNotHere() = runTest {
        val source = device()
        source.plant(1)
        for ((number, syncDeleted) in listOf(2 to LATER, 3 to null)) {
            source.save("photos", uuid(number), deletedAt = syncDeleted) {
                put("subjectType", "Plant")
                put("subjectId", uuid(1))
                put("DeletedAt", if (syncDeleted == null) LATER else null)
            }
        }
        for ((number, syncDeleted) in listOf(4 to LATER, 5 to null)) {
            source.save("files", uuid(number), deletedAt = syncDeleted) {
                put("subjectType", "Plant")
                put("subjectId", uuid(1))
                put("size", 100)
                put("DeletedAt", if (syncDeleted == null) LATER else null)
            }
        }
        val (built, zip) = backUp(source)

        assertEquals(listOf(0, 0, 0), listOf(built.missingPhotos, built.missingFiles, built.missingThumbnails))
        assertTrue(built.complete)
        assertEquals(1, entryNames(zip).size)
    }
}
