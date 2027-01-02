package app.stikling.core.backup

import app.stikling.core.goldenVectors
import app.stikling.core.sync.wireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class PhotoFoldersGoldenVectorsTest {
    @Test
    fun photoFolders() {
        val root = wireJson.parseToJsonElement(goldenVectors("photo-folders")).jsonObject
        val rows = root.getValue("cases").jsonArray
        assertTrue(rows.isNotEmpty())
        for (row in rows) {
            val case = row.jsonObject
            val input = case.getValue("input").jsonObject
            val file = BackupFile(
                exportedAt = Instant.parse("2026-11-01T12:00:00Z"),
                lists = listOf("plants", "propagations", "pots", "photos", "places")
                    .associateWith { list -> input.getValue(list).jsonArray.map { it.jsonObject } },
            )
            val actual = PhotoFolders.plan(
                file,
                UtcOffset(seconds = input.getValue("offsetMinutes").jsonPrimitive.int * 60).asTimeZone(),
                input.getValue("includeGone").jsonPrimitive.boolean,
                input.getValue("includeReferences").jsonPrimitive.boolean,
                input.getValue("language").jsonPrimitive.content,
            )
            val expected = case.getValue("expected").jsonArray.map {
                it.jsonObject.getValue("id").jsonPrimitive.content to it.jsonObject.getValue("path").jsonPrimitive.content
            }
            assertEquals(expected, actual, case.getValue("name").jsonPrimitive.content)
        }
    }
}
