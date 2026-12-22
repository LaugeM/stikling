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
        restore(zip, target)
        assertSameRecords(source.store, target.store)
        assertNull(target.media.photo(collection, uuid(2), PhotoSize.Full))
        assertTrue(target.uploadedPhotos().isEmpty())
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

        val target = device()
        assertEquals(0, restore(zip, target).photos)
        assertNull(target.media.photo(collection, uuid(2), PhotoSize.Full))
        assertContentEquals(image, target.media.photo(collection, uuid(2), PhotoSize.Thumbnail))
        assertTrue(target.uploadedPhotos().isEmpty())
    }
}
