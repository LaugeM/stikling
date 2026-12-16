package app.stikling.core.backup

import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.wireJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

class BackupGoldenVectorsTest {
    // The .NET fixture reads each input as a Seller and writes its two optional fields.
    private val defaults = mapOf("notes" to JsonNull, "mergedIntoId" to JsonNull)

    private fun JsonObject.sellers(key: String) =
        getValue(key).jsonArray.map { JsonObject(defaults + it.jsonObject) }

    private fun restamp(record: JsonObject, at: Instant): JsonObject {
        val time = at.toString().substringBefore('.').removeSuffix("Z")
        val digits = (at.nanosecondsOfSecond / 100).toString().padStart(7, '0').trimEnd('0')
        val fraction = if (digits.isEmpty()) "" else ".$digits"
        return JsonObject(record + ("updatedAt" to JsonPrimitive("$time$fraction+00:00")))
    }

    @Test
    fun mergeSellers() {
        val location = System.getenv("STIKLING_GOLDEN_VECTORS")
        val dir = if (location != null) File(location) else File("../../tests/golden-vectors")
        if (location == null) assumeTrue("Shared golden vectors not present in this checkout", dir.isDirectory)
        val root = wireJson.parseToJsonElement(dir.resolve("backup-merge.json").readText()).jsonObject
        val rows = root.getValue("cases").jsonArray
        assertTrue(rows.isNotEmpty())
        for (row in rows) {
            val case = row.jsonObject
            val input = case.getValue("input").jsonObject
            val result = BackupMerge.merge(
                input.sellers("existing"),
                input.sellers("incoming"),
                Instant.parse(input.getValue("now").jsonPrimitive.content),
                stampOf = { requireNotNull(RecordStamp.read(it)) },
                withUpdatedAt = ::restamp,
            )
            val actual = buildJsonObject {
                put("toSave", JsonArray(result.toSave))
                putJsonObject("counts") {
                    put("added", result.counts.added)
                    put("updated", result.counts.updated)
                    put("broughtBack", result.counts.broughtBack)
                    put("skipped", result.counts.skipped)
                }
                put("restoredIds", JsonArray(result.restoredIds.map { JsonPrimitive(it) }))
            }
            assertEquals(case.getValue("expected"), actual, case.getValue("name").jsonPrimitive.content)
        }
    }
}
