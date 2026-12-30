package app.stikling.storage.backup

import app.stikling.core.sync.PhotoSize
import java.io.File
import java.util.zip.ZipEntry
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The backup the web app's code wrote, tests/golden-vectors/backup-web.zip. */
class BackupZipWebTest : TempFolders() {

    private val vectors = File(checkNotNull(System.getenv("STIKLING_GOLDEN_VECTORS")) { "Run the tests through Gradle." })
    private val webZip = File(vectors, "backup-web.zip")
    private val expected: JsonObject = Json.parseToJsonElement(File(vectors, "backup-zip.json").readText())
        .jsonObject.getValue("cases").jsonArray.single().jsonObject.getValue("expected").jsonObject

    private val expectedData = Json.parseToJsonElement(expected.getValue("data").jsonPrimitive.content)

    private fun bytes(of: JsonObject, name: String): ByteArray = Base64.decode(of.getValue(name).jsonPrimitive.content)

    @Test
    fun readsWhatTheWebWrote() {
        val file = BackupZipReader.read(listOf(webZip), zone)

        assertEquals(expectedData, Json.parseToJsonElement(file.json()))
        val plant = (Json.parseToJsonElement(file.json()).jsonObject.getValue("plants") as JsonArray).first().jsonObject
        assertNotNull(plant["future"])
    }

    @Test
    fun aMixedCaseExtensionPropertyKeepsItsSpellingThroughFullAndSmallBackups() = runTest {
        val added = Json.parseToJsonElement("""{"Count":9007199254740993,"units":["ø",null]}""")
        val data = expectedData.jsonObject
        val plants = data.getValue("plants").jsonArray.map { JsonObject(it.jsonObject + ("VendorID" to added)) }
        val extended = JsonObject(data + ("plants" to JsonArray(plants))).toString().encodeToByteArray()
        val source = File(folder(), "from-web.zip")
        writeZip(source, entryNames(webZip).map { it to if (it == "data.json") extended else entryBytes(webZip, it) })
        val device = Device()
        restore(source, device)
        for (small in listOf(false, true)) {
            val into = folder()
            val result = BackupZipWriter(device.store, device.media).export(
                collection, person, exportedAt, day, { File(into, it).outputStream() }, small = small,
            )
            val written = File(into, result.fileNames.single())
            val stored = Json.parseToJsonElement(entryBytes(written, "data.json").decodeToString())
                .jsonObject.getValue("plants").jsonArray.single().jsonObject
            assertEquals(added, stored["VendorID"])
            assertNull(stored["vendorID"])
            val sample = File("build/interop", if (small) "extensions-small.zip" else "extensions-full.zip")
            written.copyTo(sample, overwrite = true)
        }
    }

    @Test
    fun restoresWhatTheWebWrote() = runTest {
        val device = Device()

        val result = restore(webZip, device)

        val photos = expected.getValue("photos").jsonObject
        for ((id, images) in photos) {
            assertContentEquals(bytes(images.jsonObject, "full"), device.media.photo(collection, id, PhotoSize.Full))
            assertContentEquals(
                bytes(images.jsonObject, "thumbnail"),
                device.media.photo(collection, id, PhotoSize.Thumbnail),
            )
        }
        val files = expected.getValue("files").jsonObject
        for (id in files.keys) assertContentEquals(bytes(files, id), device.media.file(collection, id))

        val stored = device.store.list(collection, "photos").map { it.key.id }
        for (element in expected.getValue("deletedPhotos").jsonArray) {
            val id = element.jsonPrimitive.content
            assertEquals(true, id in stored)
            assertNull(device.media.photo(collection, id, PhotoSize.Full))
            assertNull(device.media.photo(collection, id, PhotoSize.Thumbnail))
        }

        assertEquals(photos.keys.sorted(), device.uploadedPhotos())
        assertEquals(files.keys.sorted(), device.uploadedFiles())
        assertEquals(photos.size, result.photos)
        assertEquals(files.size, result.files)
    }

    @Test
    fun smallKeepsTheWebRecordsAndAttachmentsAndOnlyTheThumbnails() = runTest {
        val device = Device()
        restore(webZip, device)
        val into = folder()
        val exported = Instant.parse(expectedData.jsonObject.getValue("exportedAt").jsonPrimitive.content)
        val result = BackupZipWriter(device.store, device.media).export(
            collection, person, exported, day, { File(into, it).outputStream() }, small = true,
            fetchFullPhoto = { error("A small backup never fetches full images") },
        )
        assertEquals(false, result.complete)
        assertEquals(0, result.missingThumbnails)
        val written = File(into, result.fileNames.single())
        // Keep the synthetic round trip available to the web reader after this test.
        val sample = File("build/interop", if (result.small) "small.zip" else "full.zip")
        written.copyTo(sample, overwrite = true)
        assertEquals(JsonObject(expectedData.jsonObject - "counts"),
            Json.parseToJsonElement(entryBytes(written, "data.json").decodeToString()))
        val names = entryNames(webZip).filter { !it.startsWith("photos/") || "-small." in it }
        assertEquals(names, entryNames(written))
        for (name in names.drop(1)) assertContentEquals(entryBytes(webZip, name), entryBytes(written, name))
        val next = Device()
        restore(written, next)
        for (id in expected.getValue("photos").jsonObject.keys) {
            assertNull(next.media.photo(collection, id, PhotoSize.Full))
            assertContentEquals(device.media.photo(collection, id, PhotoSize.Thumbnail),
                next.media.photo(collection, id, PhotoSize.Thumbnail))
        }
    }

    @Test
    fun writesWhatTheWebWrites() = runTest {
        val device = Device()
        restore(webZip, device)
        val into = folder()

        val exported = Instant.parse(expectedData.jsonObject.getValue("exportedAt").jsonPrimitive.content)
        val result = export(device, into, exported = exported)

        val written = File(into, result.fileNames.single())
        // Keep the synthetic round trip available to the web reader after this test.
        val sample = File("build/interop", if (result.small) "small.zip" else "full.zip")
        written.copyTo(sample, overwrite = true)
        val names = expected.getValue("entries").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(names, entryNames(written))
        assertEquals(ZipEntry.DEFLATED, entryMethod(written, "data.json"))
        for (name in names.drop(1)) {
            assertEquals(ZipEntry.STORED, entryMethod(written, name), name)
            assertContentEquals(entryBytes(webZip, name), entryBytes(written, name), name)
        }
        // The web also writes the counts of what the file holds, which nothing reads back
        assertEquals(
            JsonObject(expectedData.jsonObject - "counts"),
            Json.parseToJsonElement(entryBytes(written, "data.json").decodeToString()),
        )
        assertEquals(true, result.complete)
    }
}
