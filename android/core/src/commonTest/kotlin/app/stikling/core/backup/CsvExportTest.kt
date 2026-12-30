package app.stikling.core.backup

import app.stikling.core.model.displayNameOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

class CsvExportTest {
    private val at = "2026-09-20T12:00:00.0000000+00:00"

    private val p1 = "a0000000-0000-0000-0000-000000000001"
    private val p2 = "a0000000-0000-0000-0000-000000000002"
    private val p3 = "a0000000-0000-0000-0000-000000000003"
    private val c1 = "b0000000-0000-0000-0000-000000000001"
    private val c2 = "b0000000-0000-0000-0000-000000000002"
    private val c3 = "b0000000-0000-0000-0000-000000000003"
    private val f1 = "f0000000-0000-0000-0000-000000000001"
    private val f2 = "f0000000-0000-0000-0000-000000000002"

    private fun plant(
        id: String,
        nickname: String? = null,
        createdAt: String = at,
        deleted: Boolean = false,
        extra: JsonObjectBuilder.() -> Unit = {},
    ) = buildJsonObject {
        put("id", id)
        put("updatedAt", at)
        put("createdAt", createdAt)
        if (nickname != null) put("nickname", nickname)
        if (deleted) put("deletedAt", at)
        extra()
    }

    private fun propagation(
        id: String,
        nickname: String? = null,
        deleted: Boolean = false,
        extra: JsonObjectBuilder.() -> Unit = {},
    ) = buildJsonObject {
        put("id", id)
        put("updatedAt", at)
        if (nickname != null) put("nickname", nickname)
        if (deleted) put("deletedAt", at)
        extra()
    }

    private fun ownField(id: String, name: String) = buildJsonObject {
        put("id", id)
        put("updatedAt", at)
        put("name", name)
    }

    private fun file(
        plants: List<JsonObject> = emptyList(),
        propagations: List<JsonObject> = emptyList(),
        ownFields: List<JsonObject> = emptyList(),
    ) = BackupFile(
        exportedAt = Instant.parse("2026-09-20T12:00:00Z"),
        lists = buildMap {
            put("plants", plants)
            put("propagations", propagations)
            put("ownFields", ownFields)
        },
    )

    private fun text(bytes: ByteArray): String = bytes.decodeToString().removePrefix("\uFEFF")

    private fun lines(csv: String): List<String> = csv.split("\r\n").filter { it.isNotEmpty() }

    @Test
    fun plantsStartWithAHeaderRowAndUseCrlf() {
        val csv = text(CsvExport.plants(file(plants = listOf(plant(p1, "Basil"))), TimeZone.UTC))

        assertEquals(
            "Name,Number,Nickname,Genus,Species,Cultivar,Name sure,Locality or code,Status,Room,Acquired,Origin,Raised,Source,Price paid,How many,Potted with,Tags,Notes,Added",
            lines(csv)[0],
        )
        assertTrue(csv.endsWith("\r\n"))
        assertFalse(csv.replace("\r\n", "").contains("\n"))
    }

    @Test
    fun plantsHaveThePricePaidWithoutACurrencyOrTrailingZeros() {
        val csv = text(CsvExport.plants(file(plants = listOf(
            plant(p1, "A") { put("pricePaid", 79.50) },
            plant(p2, "B"),
        )), TimeZone.UTC))

        val rows = lines(csv)
        assertTrue(rows[1].contains(",79.5,"))
        assertFalse(rows[2].contains("79.5,"))
    }

    @Test
    fun fieldsWithCommasQuotesAndNewlinesAreQuoted() {
        val csv = text(CsvExport.plants(file(plants = listOf(plant(p1, "Big, green") {
            put("notes", "She said \"hi\"\nsecond line")
        })), TimeZone.UTC))

        assertTrue(csv.contains("\"Big, green\""))
        assertTrue(csv.contains("\"She said \"\"hi\"\"\nsecond line\""))
    }

    @Test
    fun textASpreadsheetWouldRunAsAFormulaGetsAQuoteInFront() {
        val cases = listOf(
            "=HYPERLINK(\"http://x\")" to "'=HYPERLINK(\"http://x\")",
            "+1+2" to "'+1+2",
            "-2+3" to "'-2+3",
            "@SUM(A1)" to "'@SUM(A1)",
            "- water weekly" to "'- water weekly",
            "\tindent" to "'\tindent",
            "\rline" to "'\rline",
            "Plain" to "Plain",
            "a=b" to "a=b",
            "-5" to "-5",
            "+5" to "+5",
            "-2.5" to "-2.5",
            "-2,5" to "-2,5",
            "12" to "12",
        )
        for ((field, expected) in cases) assertEquals(expected, CsvExport.neutralised(field), field)
    }

    @Test
    fun formulasInAnyCellAreNeutralisedAndQuotingStillWorks() {
        val csv = text(CsvExport.plants(file(
            plants = listOf(plant(p1, "=1+1") {
                put("notes", "@cmd, \"run\"")
                put("source", "+shop")
                put("ownFields", buildJsonObject {
                    put(f1, "-a")
                    put(f2, "-5")
                })
            }),
            ownFields = listOf(ownField(f1, "=Field"), ownField(f2, "Lowest")),
        ), TimeZone.UTC))

        val rows = lines(csv)
        assertTrue(rows[1].startsWith("'=1+1,"))
        assertTrue(rows[1].contains(",'+shop,"))
        assertTrue(rows[1].contains(",\"'@cmd, \"\"run\"\"\","))

        // The own field columns follow the sorted field names, and their cells are neutralised too.
        val fields = listOf(f1 to "=Field", f2 to "Lowest")
            .sortedWith(compareBy(displayNameOrder("en")) { it.second })
        assertEquals(fields.map { CsvExport.neutralised(it.second) }, rows[0].split(',').takeLast(2))
        assertEquals(
            fields.map { CsvExport.neutralised(if (it.first == f1) "-a" else "-5") },
            rows[1].split(',').takeLast(2),
        )
    }

    @Test
    fun theDayAPlantWasAddedIsTheOneInTheZone() {
        val late = plant(p1, "Basil", createdAt = "2026-09-20T23:30:00.0000000+00:00")

        val utc = lines(text(CsvExport.plants(file(plants = listOf(late)), TimeZone.UTC)))[1]
        val plusTwo = lines(text(CsvExport.plants(file(plants = listOf(late)), UtcOffset.parse("+02:00").asTimeZone())))[1]

        assertTrue(utc.endsWith(",2026-09-20"))
        assertTrue(plusTwo.endsWith(",2026-09-21"))
    }

    @Test
    fun deletedPlantsAreSkippedAndTheRestSortedByName() {
        val rows = lines(text(CsvExport.plants(file(plants = listOf(
            plant(p1, "Zebra"),
            plant(p2, "Gone", deleted = true),
            plant(p3, "Aloe") { put("status", "Died") },
        )), TimeZone.UTC)))

        assertEquals(3, rows.size)
        assertTrue(rows[1].startsWith("Aloe,"))
        assertTrue(rows[1].contains(",Died,"))
        assertTrue(rows[2].startsWith("Zebra,"))
    }

    @Test
    fun tagsAreJoinedAndTheAddedDateHasNoTime() {
        val row = lines(text(CsvExport.plants(file(plants = listOf(plant(p1, "Basil") {
            putJsonArray("tags") {
                add("rare")
                add("for swap")
            }
        })), TimeZone.UTC)))[1]

        assertTrue(row.contains(",rare; for swap,"))
        assertTrue(Regex(",\\d{4}-\\d{2}-\\d{2}$").containsMatchIn(row))
    }

    @Test
    fun propagationsNameTheirParentPlant() {
        val rows = lines(text(CsvExport.propagations(file(
            plants = listOf(plant(p1, "Mother, big")),
            propagations = listOf(
                propagation(c1, "Cutting") {
                    put("parentPlantId", p1)
                    put("startedOn", "2026-09-01")
                },
                propagation(c2, "Seeds"),
                propagation(c3, "Gone", deleted = true),
            ),
        ))))

        assertEquals("Name,Number,Parent plant,Stage,Medium,Started,Room,Notes", rows[0])
        assertEquals(3, rows.size)
        assertEquals("Cutting,,\"Mother, big\",Started,Water,2026-09-01,,", rows[1])
        assertTrue(rows[2].startsWith("Seeds,,,"))
    }

    @Test
    fun encodedBytesStartWithAByteOrderMark() {
        val bytes = CsvExport.plants(file(plants = listOf(plant(p1, "æ"))), TimeZone.UTC)

        assertEquals(0xEF.toByte(), bytes[0])
        assertEquals(0xBB.toByte(), bytes[1])
        assertEquals(0xBF.toByte(), bytes[2])
        assertTrue(bytes.decodeToString().startsWith("\uFEFF"))
        assertTrue(bytes.decodeToString().contains("æ"))
    }
}
