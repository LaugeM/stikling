package app.stikling.core.backup

import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.wireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

class BackupFileTest {
    private val zone = TimeZone.UTC
    private val now = Instant.parse("2026-11-22T12:00:00Z")
    private val plantId = "a0000000-0000-0000-0000-000000000001"
    private val photoId = "b0000000-0000-0000-0000-000000000002"

    // The names and the order of the file's lists, which are the format and not this app's choice
    private val lists =
        "plants,propagations,propagationCareLogs,timeline,photos,careLogs,pestCases,pestTreatments," +
            "pots,soilMixes,products,feeds,treatmentRecipes,places,settings,putOffs,growLights,receivedHistories," +
            "awayStretches,sitterSheets,floweringMarks,problems,problemUpdates,wishes,sellers,ownCareKinds,careIntervals," +
            "treatmentPlans,ownFields,orders,orderItems,leaves,photoMarks,supplies,supplyEntries,shoppingItems," +
            "measurements,ownMeasureKinds,photoMarkups,placeReadings,nameNotes,files,crosses,seedLots,pollen,soilBatches," +
            "batchMixings,feedMixings,savedViews,stocktakeEntries,germinationTests,promises,nameChecks"

    private val format = "version,app,exportedAt,$lists"

    private val writtenAt = "2026-11-01T12:00:00.0000000+00:00"

    private fun record(json: String): JsonObject = wireJson.parseToJsonElement(json).jsonObject

    private fun plant(id: String = plantId, extra: String = "") =
        record("""{"id":"$id","createdAt":"$writtenAt","updatedAt":"$writtenAt","nickname":"Coleus"$extra}""")

    private fun file(lists: Map<String, List<JsonObject>> = emptyMap(), unknown: Map<String, JsonElement> = emptyMap()) =
        BackupFile(exportedAt = now, lists = lists, unknown = unknown)

    @Test
    fun listsFollowTheFormatsOrderAndHoldEveryKind() {
        assertEquals(lists, BackupLists.all.joinToString(",") { it.property })
        assertEquals(RecordKinds.all.map { it.name }.toSet(), BackupLists.all.map { it.kind.name }.toSet())
        assertEquals(RecordKinds.all.size, BackupLists.all.size)
        assertTrue(BackupLists.all.contains(BackupLists.photos))
        assertTrue(BackupLists.all.contains(BackupLists.files))
    }

    @Test
    fun theFileWritesItsPropertiesInTheFormatsOrder() {
        val written = wireJson.parseToJsonElement(file().json()).jsonObject
        assertEquals(format, written.keys.joinToString(","))
    }

    @Test
    fun everyListAndAnUnknownFieldSurviveAWriteAndARead() {
        val unknown = mapOf<String, JsonElement>("counts" to record("""{"plants":1}"""))
        val written = file(lists = mapOf("plants" to listOf(plant()), "photos" to listOf(record("""{"id":"$photoId"}"""))), unknown = unknown)

        val read = BackupFile.read(written.json(), zone)

        assertEquals(BackupFile.CurrentVersion, read.version)
        assertEquals(BackupFile.AppName, read.app)
        assertEquals(now, read.exportedAt)
        assertEquals(written.records(BackupLists.plants), read.records(BackupLists.plants))
        assertEquals(written.records(BackupLists.photos), read.records(BackupLists.photos))
        assertEquals(emptyList(), read.records("pots"))
        assertEquals(unknown, read.unknown)
        // A file read and written back is the same file, unknown properties included
        assertEquals(written.json(), read.json())
    }

    @Test
    fun aLeadingUtf8ByteOrderMarkIsIgnored() {
        val written = file(mapOf("plants" to listOf(plant()))).json()
        assertEquals(written, BackupFile.read("\uFEFF" + written, zone).json())
    }

    @Test
    fun aNewerVersionIsRefused() {
        val text = """{"version":2,"app":"Stikling","exportedAt":"2026-11-22T12:00:00.0000000+00:00"}"""
        assertFailsWith<BackupTooNewException> { BackupFile.read(text, zone) }
    }

    @Test
    fun aMissingListReadsEmptyAndANullListIsRefused() {
        val read = BackupFile.read("""{"version":1,"app":"Stikling"}""", zone)
        assertEquals(emptyList(), read.records(BackupLists.plants))
        assertEquals(emptyList(), read.records("nameChecks"))

        assertFailsWith<BackupFormatException> {
            BackupFile.read("""{"version":1,"app":"Stikling","plants":null}""", zone)
        }
    }

    @Test
    fun aStrayFileIsRefused() {
        assertFailsWith<BackupFormatException> { BackupFile.read("not json", zone) }
        assertFailsWith<BackupFormatException> { BackupFile.read("[]", zone) }
        assertFailsWith<BackupFormatException> { BackupFile.read("""{"app":"Something else"}""", zone) }
        assertFailsWith<BackupFormatException> { BackupFile.read("""{"app":null}""", zone) }
        assertFailsWith<BackupFormatException> { BackupFile.read("""{"version":0}""", zone) }
        assertFailsWith<BackupFormatException> { BackupFile.read("""{"version":"1"}""", zone) }
        assertFailsWith<BackupFormatException> { BackupFile.read("""{"exportedAt":"yesterday"}""", zone) }
        assertFailsWith<BackupFormatException> { BackupFile.read("""{"plants":{}}""", zone) }
        assertFailsWith<BackupFormatException> { BackupFile.read("""{"plants":[1]}""", zone) }
    }

    @Test
    fun aRecordWithoutAnIdOrWithABrokenDateIsRefused() {
        assertFailsWith<BackupFormatException> {
            BackupFile.read("""{"plants":[{"nickname":"Coleus"}]}""", zone)
        }
        assertFailsWith<BackupFormatException> {
            BackupFile.read("""{"plants":[{"id":"00000000-0000-0000-0000-000000000000"}]}""", zone)
        }
        assertFailsWith<BackupFormatException> {
            BackupFile.read("""{"plants":[{"id":"$plantId","updatedAt":"yesterday"}]}""", zone)
        }
        assertFailsWith<BackupFormatException> {
            BackupFile.read("""{"plants":[{"id":"$plantId","deletedAt":"yesterday"}]}""", zone)
        }
        // A record without dates is one this app never wrote, and it reads with the earliest date
        val read = BackupFile.read("""{"plants":[{"id":"$plantId"}]}""", zone)
        assertEquals(listOf(plantId), read.records(BackupLists.plants).map { backupStamp(it, zone).id })
    }

    @Test
    fun aTimestampIsWrittenWithSevenFractionalDigitsAndAnOffset() {
        assertTrue(file().json().contains("\"exportedAt\":\"2026-11-22T12:00:00.0000000+00:00\""))

        val other = Instant.parse("2026-11-22T14:30:00.1234567Z")
        val text = BackupFile(exportedAt = other, lists = emptyMap()).json()
        assertTrue(text.contains("\"exportedAt\":\"2026-11-22T14:30:00.1234567+00:00\""))
        assertEquals(other, BackupFile.read(text, zone).exportedAt)
    }
}
