package app.stikling.core.backup

import app.stikling.core.goldenVectors
import app.stikling.core.sync.wireJson
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class CsvExportGoldenVectorsTest {
    @Test
    fun csvExport() {
        val root = wireJson.parseToJsonElement(goldenVectors("csv-export")).jsonObject
        val rows = root.getValue("cases").jsonArray
        assertTrue(rows.isNotEmpty())
        for (row in rows) {
            val case = row.jsonObject
            val name = case.getValue("name").jsonPrimitive.content
            val input = case.getValue("input").jsonObject
            val expected = case.getValue("expected").jsonObject
            val language = input.getValue("language").jsonPrimitive.content
            val zone = UtcOffset(seconds = input.getValue("offsetMinutes").jsonPrimitive.int * 60).asTimeZone()
            val file = BackupFile(
                exportedAt = Instant.parse("2026-11-01T12:00:00Z"),
                lists = listOf("plants", "propagations", "places", "ownFields")
                    .associateWith { list -> input.getValue(list).jsonArray.map { it.jsonObject } },
            )

            assertCsv(expected.getValue("plants").jsonPrimitive.content, CsvExport.plants(file, zone, language), "$name, plants")
            assertCsv(
                expected.getValue("propagations").jsonPrimitive.content,
                CsvExport.propagations(file, language),
                "$name, propagations",
            )
        }
    }

    private fun assertCsv(expected: String, actual: ByteArray, message: String) {
        assertContentEquals(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()), actual.copyOfRange(0, 3), message)
        assertEquals(expected, actual.copyOfRange(3, actual.size).decodeToString(), message)
    }
}
