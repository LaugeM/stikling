package app.stikling.storage.backup

import app.stikling.core.backup.BackupFile
import app.stikling.core.backup.BackupFormatException
import app.stikling.core.sync.PhotoSize
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

/** ZIP files that are damaged, hostile or not a backup at all. */
class BackupZipDamagedTest : TempFolders() {

    /** A plant with one photo and one file. */
    private suspend fun data(): ByteArray {
        val source = Device()
        source.plant(1)
        source.photo(2, plant = 1)
        source.file(3, plant = 1)
        val into = folder()
        export(source, into)
        return entryBytes(File(into, "stikling-backup-2026-12-01.zip"), "data.json")
    }

    private suspend fun assertRefused(zip: File, message: String) {
        val device = Device()

        val refused = assertFailsWith<BackupFormatException> { restore(zip, device) }

        assertEquals(message, refused.message)
        assertEquals(emptyList(), device.store.list(collection, "plants"))
        assertEquals(emptyList(), device.store.list(collection, "photos"))
        assertEquals(emptyList(), device.uploadedPhotos())
        assertEquals(emptyList(), device.uploadedFiles())
        assertNull(device.media.photo(collection, uuid(2), PhotoSize.Full))
        assertNull(device.media.file(collection, uuid(3)))
    }

    /** Changes the unpacked size the ZIP claims for an entry, in its directory. */
    private fun claimSize(zip: File, name: String, size: Int) {
        val bytes = zip.readBytes()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val wanted = name.encodeToByteArray()
        var changed = 0
        for (at in 0..bytes.size - 46 - wanted.size) {
            if (buffer.getInt(at) != CENTRAL_HEADER) continue
            if (!bytes.copyOfRange(at + 46, at + 46 + wanted.size).contentEquals(wanted)) continue
            if (buffer.getShort(at + 28).toInt() != wanted.size) continue
            buffer.putInt(at + 24, size)
            changed++
        }
        assertEquals(1, changed)
        zip.writeBytes(bytes)
    }

    @Test
    fun anOversizedPhotoStopsTheRestoreBeforeItStarts() = runTest {
        val name = "photos/${uuid(2)}-small.jpg"
        val zip = File(folder(), "big.zip")
        writeZip(zip, listOf("data.json" to data(), name to ByteArray(32 * 1024 * 1024 + 1)))

        assertRefused(zip, "The backup holds something too big to restore: $name.")
    }

    @Test
    fun anOversizedEntryThatClaimsToBeSmallIsRefusedToo() = runTest {
        val name = "files/${uuid(3)}.pdf"
        val zip = File(folder(), "liar.zip")
        writeZip(zip, listOf("data.json" to data(), name to ByteArray(11 * 1024 * 1024 + 1)))
        claimSize(zip, name, 100)

        assertRefused(zip, "The backup holds something too big to restore: $name.")
    }

    @Test
    fun anEntryThatClaimsToBeTooBigIsRefused() = runTest {
        val zip = File(folder(), "claims.zip")
        writeZip(zip, listOf("data.json" to data()))
        claimSize(zip, "data.json", 200 * 1024 * 1024)

        assertRefused(zip, "The backup holds something too big to restore: data.json.")
        assertFailsWith<BackupFormatException> { BackupZipReader.read(zip, zone) }
    }

    @Test
    fun aZipWithoutDataIsNotABackup() = runTest {
        val zip = File(folder(), "other.zip")
        writeZip(zip, listOf("notes.txt" to "hello".encodeToByteArray()))

        assertRefused(zip, "This doesn't look like a Stikling backup: data.json is missing.")
    }

    @Test
    fun aFileThatIsNotAZipIsRefused() = runTest {
        val zip = File(folder(), "text.zip")
        zip.writeText(BackupFile(exportedAt = exportedAt, lists = emptyMap()).json())

        assertFailsWith<BackupFormatException> { BackupZipReader.read(zip, zone) }
        assertRefused(zip, "This doesn't look like a Stikling backup: the ZIP file can't be read.")
    }

    @Test
    fun anEntryThatIsNotAnImageIsSkipped() = runTest {
        val zip = File(folder(), "text-photo.zip")
        val text = "plain text".encodeToByteArray()
        writeZip(
            zip,
            listOf("data.json" to data(), "photos/${uuid(2)}.webp" to text, "files/${uuid(3)}.pdf" to text),
        )
        val device = Device()

        val result = restore(zip, device)

        assertEquals(0, result.photos)
        assertEquals(0, result.files)
        assertEquals(listOf(uuid(2)), device.store.list(collection, "photos").map { it.key.id })
        assertNull(device.media.photo(collection, uuid(2), PhotoSize.Full))
        assertNull(device.media.file(collection, uuid(3)))
    }

    @Test
    fun aThumbnailThatIsNotAnImageIsLeftOut() = runTest {
        val zip = File(folder(), "text-thumbnail.zip")
        writeZip(
            zip,
            listOf(
                "data.json" to data(),
                "photos/${uuid(2)}.jpg" to jpeg("full"),
                "photos/${uuid(2)}-small.jpg" to "plain text".encodeToByteArray(),
            ),
        )
        val device = Device()

        assertEquals(1, restore(zip, device).photos)
        assertContentEquals(jpeg("full"), device.media.photo(collection, uuid(2), PhotoSize.Full))
        assertNull(device.media.photo(collection, uuid(2), PhotoSize.Thumbnail))
    }

    private companion object {
        const val CENTRAL_HEADER = 0x02014b50
    }
}
