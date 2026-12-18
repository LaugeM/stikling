package app.stikling.storage.backup

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.stikling.core.backup.BackupLists
import app.stikling.core.backup.space
import app.stikling.core.media.MediaStore
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.PhotoSize
import app.stikling.storage.contract.MemoryMediaStore
import app.stikling.storage.contract.MemoryRecordStore
import java.io.File
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.test.AfterTest
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal val collection = RecordSpace(RecordOwner.Collection, "c1")
internal val person = RecordSpace(RecordOwner.Person, "p1")
internal val zone = TimeZone.UTC
internal val exportedAt = Instant.parse("2026-12-01T12:00:00Z")
internal val restoredAt = Instant.parse("2026-12-10T12:00:00Z")
internal val day = LocalDate(2026, 12, 1)

internal const val BEFORE = "2026-11-01T12:00:00.0000000+00:00"
internal const val LATER = "2026-11-05T12:00:00.0000000+00:00"

internal fun uuid(number: Int): String = "abcdef00-1234-4567-89ab-" + number.toString().padStart(12, '0')

internal fun jpeg(text: String): ByteArray =
    byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + text.encodeToByteArray()

internal fun webp(text: String): ByteArray = "RIFF\u0004\u0000\u0000\u0000WEBP$text".encodeToByteArray()

internal fun pdf(text: String): ByteArray = "%PDF-1.4\n$text".encodeToByteArray()

/** A device: its records and its images and files. */
internal class Device(
    val store: RecordStore = MemoryRecordStore(),
    val media: MediaStore = MemoryMediaStore { restoredAt },
) {
    suspend fun save(
        kind: String,
        id: String,
        updatedAt: String = BEFORE,
        deletedAt: String? = null,
        fields: JsonObjectBuilder.() -> Unit = {},
    ) {
        val json = buildJsonObject {
            put("id", id)
            put("updatedAt", updatedAt)
            put("deletedAt", deletedAt)
            fields()
        }
        val space = BackupLists.all.first { it.kind.name == kind }.space(collection, person)
        store.saveLocal(listOf(RawRecord.read(space, kind, json.toString())))
    }

    suspend fun plant(number: Int, deletedAt: String? = null, updatedAt: String = BEFORE) =
        save("plants", uuid(number), updatedAt, deletedAt) { put("nickname", "Plant $number") }

    suspend fun photo(number: Int, plant: Int, deletedAt: String? = null, updatedAt: String = BEFORE) =
        save("photos", uuid(number), updatedAt, deletedAt) {
            put("subjectType", "Plant")
            put("subjectId", uuid(plant))
        }

    suspend fun file(number: Int, plant: Int, deletedAt: String? = null, updatedAt: String = BEFORE) =
        save("files", uuid(number), updatedAt, deletedAt) {
            put("subjectType", "Plant")
            put("subjectId", uuid(plant))
            put("size", 100)
        }

    suspend fun images(number: Int) {
        media.putPhoto(collection, uuid(number), webp("full $number"), webp("small $number"), queue = false)
    }

    suspend fun uploadedPhotos() = media.photoUploads(collection, null, 100).map { it.id }

    suspend fun uploadedFiles() = media.fileUploads(collection, null, 100).map { it.id }
}

internal suspend fun assertSameRecords(expected: RecordStore, actual: RecordStore) {
    for (list in BackupLists.all) {
        val space = list.space(collection, person)
        assertEquals(expected.list(space, list.kind.name), actual.list(space, list.kind.name), list.property)
    }
}

internal suspend fun assertSameImages(expected: MediaStore, actual: MediaStore, id: String) {
    for (size in PhotoSize.entries) {
        assertContentEquals(expected.photo(collection, id, size), actual.photo(collection, id, size), "$id $size")
    }
}

internal suspend fun export(
    device: Device,
    into: File,
    maxPartBytes: Long = Long.MAX_VALUE,
    exported: Instant = exportedAt,
    fetchFullPhoto: suspend (String) -> Unit = {},
    fetchFile: suspend (String) -> Unit = {},
): BackupWriteResult = BackupZipWriter(device.store, device.media).export(
    collection = collection,
    person = person,
    exportedAt = exported,
    day = day,
    open = { File(into, it).outputStream() },
    maxPartBytes = maxPartBytes,
    fetchFullPhoto = fetchFullPhoto,
    fetchFile = fetchFile,
)

internal suspend fun restore(zip: File, device: Device) =
    BackupZipReader.restore(zip, device.store, device.media, collection, person, restoredAt, zone)

internal fun entryNames(zip: File): List<String> =
    ZipFile(zip).use { archive -> archive.entries().asSequence().map { it.name }.toList() }

internal fun entryBytes(zip: File, name: String): ByteArray =
    ZipFile(zip).use { archive -> archive.getInputStream(archive.getEntry(name)).use { it.readBytes() } }

internal fun entryMethod(zip: File, name: String): Int = ZipFile(zip).use { it.getEntry(name).method }

/** A ZIP made by hand, every entry deflated. */
internal fun writeZip(zip: File, entries: List<Pair<String, ByteArray>>) {
    ZipOutputStream(zip.outputStream()).use { out ->
        for ((name, bytes) in entries) {
            out.putNextEntry(ZipEntry(name).apply { crc = CRC32().apply { update(bytes) }.value })
            out.write(bytes)
            out.closeEntry()
        }
    }
}

/** Temporary folders, removed after each test. */
abstract class TempFolders {
    private val folders = mutableListOf<File>()

    internal fun folder(): File = Files.createTempDirectory("stikling-backup-zip-").toFile().also { folders += it }

    @AfterTest
    fun deleteFolders() {
        folders.forEach { check(it.deleteRecursively()) }
    }
}
