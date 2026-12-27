package app.stikling.core.backup

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class BackupPartsTest {
    private val at = "2026-11-22T12:00:00.0000000+00:00"

    private val monstera = "a0000000-0000-0000-0000-000000000001"
    private val alocasia = "a0000000-0000-0000-0000-000000000002"
    private val fern = "a0000000-0000-0000-0000-000000000003"
    private val cutting = "b0000000-0000-0000-0000-000000000001"
    private val pot = "c0000000-0000-0000-0000-000000000001"
    private val order = "d0000000-0000-0000-0000-000000000001"

    private fun photoId(number: Int) = "e0000000-0000-0000-0000-00000000000$number"
    private fun fileId(number: Int) = "f0000000-0000-0000-0000-00000000000$number"

    private fun record(id: String, deleted: Boolean = false) = buildJsonObject {
        put("id", id)
        put("updatedAt", at)
        if (deleted) put("deletedAt", at)
    }

    private fun photo(
        id: String,
        subject: String,
        subjectId: String,
        deleted: Boolean = false,
        width: Int = 100,
        height: Int = 100,
    ) = buildJsonObject {
        put("id", id)
        put("updatedAt", at)
        put("subjectType", subject)
        put("subjectId", subjectId)
        put("width", width)
        put("height", height)
        if (deleted) put("deletedAt", at)
    }

    private fun attachment(id: String, subject: String, subjectId: String, size: Long, deleted: Boolean = false) =
        buildJsonObject {
            put("id", id)
            put("updatedAt", at)
            put("subjectType", subject)
            put("subjectId", subjectId)
            put("size", size)
            if (deleted) put("deletedAt", at)
        }

    private fun file(
        plants: List<JsonObject> = emptyList(),
        propagations: List<JsonObject> = emptyList(),
        photos: List<JsonObject> = emptyList(),
        files: List<JsonObject> = emptyList(),
    ) = BackupFile(
        exportedAt = Instant.parse("2026-11-22T12:00:00Z"),
        lists = buildMap {
            put("plants", plants)
            put("propagations", propagations)
            put("photos", photos)
            put("files", files)
        },
    )

    @Test
    fun sharedIdsAndLeftoverGroupsKeepTheirOrderAndPartBoundaries() {
        val backup = file(
            plants = listOf(record(monstera)),
            propagations = listOf(record(monstera)),
            photos = listOf(
                photo(photoId(1), "Pot", pot),
                photo(photoId(2), "Propagation", monstera),
                photo(photoId(3), "Plant", fern),
                photo(photoId(4), "Plant", monstera.uppercase()),
                photo(photoId(5), "Pot", pot),
            ),
            files = listOf(
                attachment(fileId(1), "Order", order, 1),
                attachment(fileId(2), "Plant", monstera, 1),
            ),
        )
        val visited = mutableListOf<String>()
        val plan = BackupParts.plan(backup, maxBytes = 2) {
            visited += (it.getValue("id") as JsonPrimitive).content
            1
        }
        assertEquals(listOf(4, 2, 1, 5, 3).map(::photoId), visited)
        assertEquals(listOf(
            BackupPart(1, setOf(monstera), emptySet(), setOf(photoId(4)), setOf(fileId(2))),
            BackupPart(2, emptySet(), setOf(monstera), setOf(photoId(2)), emptySet()),
            BackupPart(3, emptySet(), emptySet(), setOf(photoId(1), photoId(5)), emptySet()),
            BackupPart(4, emptySet(), emptySet(), setOf(photoId(3)), setOf(fileId(1))),
        ), plan.parts)
    }

    @Test
    fun thousandsOfPlantsKeepTheirPhotosAndFilesInPlantOrder() {
        fun id(prefix: String, n: Int) = prefix + "0000000-0000-0000-0000-" + n.toString().padStart(12, '0')
        val numbers = 1..3000
        val backup = file(
            plants = numbers.map { record(id("a", it)) },
            photos = numbers.reversed().map { photo(id("e", it), "Plant", id("a", it)) },
            files = numbers.reversed().map { attachment(id("f", it), "Plant", id("a", it), 1) },
        )
        val parts = BackupParts.plan(backup, maxBytes = 200) { 1 }.parts
        assertEquals(30, parts.size)
        assertEquals(numbers.map { id("a", it) }, parts.flatMap { it.plantIds })
        assertEquals(numbers.map { id("e", it) }, parts.flatMap { it.photoIds })
        assertEquals(numbers.map { id("f", it) }, parts.flatMap { it.fileIds })
        assertTrue(parts.all { it.photoIds.size == 100 && it.fileIds.size == 100 })
    }

    @Test
    fun legacyAndMixedCaseSubjectsKeepTheirOrderAndFitExactlyAtTheLimit() {
        val legacy = JsonObject(photo(photoId(3), "Plant", monstera.uppercase()) - "subjectType")
        val backup = file(
            plants = listOf(record(monstera), record(alocasia)),
            propagations = listOf(record(monstera)),
            photos = listOf(
                photo(photoId(1), "Propagation", monstera),
                legacy,
                photo(photoId(2), "pLaNt", monstera),
            ),
            files = listOf(
                attachment(fileId(1), "Plant", alocasia, 10),
                attachment(fileId(2), "PLANT", monstera.uppercase(), 40),
                attachment(fileId(3), "Propagation", monstera, 30),
            ),
        )

        val parts = BackupParts.plan(backup, maxBytes = 250) { 100 }.parts

        assertEquals(2, parts.size)
        assertEquals(listOf(monstera, alocasia), parts[0].plantIds.toList())
        assertEquals(listOf(photoId(3), photoId(2)), parts[0].photoIds.toList())
        assertEquals(listOf(fileId(2), fileId(1)), parts[0].fileIds.toList())
        assertEquals(BackupPart(2, emptySet(), setOf(monstera), setOf(photoId(1)), setOf(fileId(3))), parts[1])
        assertEquals(setOf(monstera), BackupParts.plan(backup, maxBytes = 249) { 100 }.parts.first().plantIds)
    }

    @Test
    fun leftoverGroupsStartAtTheFirstUnusedValidIdAndKeepMissingOwnersTogether() {
        val backup = file(
            plants = listOf(record(monstera), record(fern, deleted = true)),
            photos = listOf(
                photo(photoId(1), "Pot", pot),
                photo("invalid", "Pot", pot),
                photo(photoId(2), "Plant", "invalid"),
                photo(photoId(1), "Plant", monstera),
                photo(photoId(3), "Plant", fern),
                JsonObject(photo(photoId(4), "Plant", fern) - "subjectId"),
                photo(photoId(5), "Pot", pot),
            ),
            files = listOf(
                attachment(fileId(1), "Plant", fern, 60),
                attachment(fileId(2), "Order", order, 100),
                attachment(fileId(3), "Plant", fern, 60),
            ),
        )

        val parts = BackupParts.plan(backup, maxBytes = 100) { 100 }.parts

        assertEquals(
            listOf(listOf(photoId(1)), listOf(photoId(2), photoId(4)), listOf(photoId(3)), listOf(photoId(5))),
            parts.take(4).map { it.photoIds.toList() },
        )
        assertEquals(listOf(listOf(fileId(1), fileId(3)), listOf(fileId(2))), parts.drop(4).map { it.fileIds.toList() })
    }

    @Test
    fun numberedPhotosAndFilesStayWithTheirCutting() {
        fun numbered(row: JsonObject) = JsonObject(row + ("SubjectType" to JsonPrimitive(1)))
        val backup = file(propagations = listOf(record(cutting)),
            photos = listOf(numbered(photo(photoId(1), "Plant", cutting))),
            files = listOf(numbered(attachment(fileId(1), "Plant", cutting, 100))))
        val parts = BackupParts.plan(backup, maxBytes = 50, sizeOf = { 100 }).parts
        assertEquals(1, parts.size)
        assertEquals(setOf(photoId(1)), parts.single().photoIds)
        assertEquals(setOf(fileId(1)), parts.single().fileIds)
    }

    @Test
    fun aCollectionThatFitsIsOnePartWithEverything() {
        val backup = file(
            plants = listOf(record(monstera)),
            propagations = listOf(record(cutting)),
            photos = listOf(photo(photoId(1), "Plant", monstera)),
        )

        val plan = BackupParts.plan(backup)

        val part = plan.parts.single()
        assertEquals(1, plan.count)
        assertTrue(part.plantIds.contains(monstera))
        assertTrue(part.propagationIds.contains(cutting))
        assertEquals(setOf(photoId(1)), part.photoIds)
        assertEquals(1, plan.partOf(monstera))
        assertEquals(1, plan.partOf(cutting))
    }

    @Test
    fun aLargeCollectionIsSplitAndAPhotoStaysWithItsRecord() {
        val backup = file(
            plants = listOf(record(monstera), record(alocasia), record(fern)),
            propagations = listOf(record(cutting)),
            photos = listOf(
                photo(photoId(1), "Plant", monstera),
                photo(photoId(2), "Plant", monstera),
                photo(photoId(3), "Plant", alocasia),
                photo(photoId(4), "Plant", fern),
                photo(photoId(5), "Propagation", cutting),
                photo(photoId(6), "Pot", pot),
                photo(photoId(9), "Plant", fern, deleted = true),
            ),
        )

        // Each photo counts as 100, and a part takes 250
        val plan = BackupParts.plan(backup, maxBytes = 250, sizeOf = { 100 })

        assertTrue(plan.count > 1)
        // Each plant and cutting is in exactly one part
        for (id in listOf(monstera, alocasia, fern, cutting)) {
            assertEquals(1, plan.parts.count { id in it.plantIds || id in it.propagationIds })
        }
        // Each live photo is in exactly one part, and it is the part its record is in
        for ((number, id) in listOf(1 to monstera, 2 to monstera, 3 to alocasia, 4 to fern, 5 to cutting)) {
            assertEquals(1, plan.parts.count { photoId(number) in it.photoIds })
            assertTrue(plan.parts.single { id in it.plantIds || id in it.propagationIds }.photoIds.contains(photoId(number)))
        }
        // A photo of a pot has no record to travel with, and a deleted photo isn't saved again
        assertEquals(1, plan.parts.count { photoId(6) in it.photoIds })
        assertFalse(plan.parts.any { photoId(9) in it.photoIds })
        assertEquals((1..plan.count).toList(), plan.parts.map { it.number })
    }

    @Test
    fun aRecordLargerThanTheLimitGetsAPartOfItsOwn() {
        val backup = file(
            plants = listOf(record(monstera), record(alocasia)),
            photos = listOf(
                photo(photoId(1), "Plant", monstera),
                photo(photoId(2), "Plant", alocasia),
            ),
        )

        val plan = BackupParts.plan(backup, maxBytes = 10, sizeOf = { 1000 })

        assertEquals(2, plan.count)
    }

    @Test
    fun anEmptyCollectionHasOneEmptyPart() {
        val plan = BackupParts.plan(file())

        assertEquals(1, plan.count)
        assertTrue(plan.parts.single().photoIds.isEmpty())
        assertNull(plan.partOf(monstera))
    }

    @Test
    fun aFileGoesWithWhatItBelongsToAndThemAloneOtherwise() {
        val backup = file(
            plants = listOf(record(monstera)),
            files = listOf(
                attachment(fileId(1), "Plant", monstera, 500),
                attachment(fileId(2), "Order", order, 200),
                attachment(fileId(3), "Order", order, 200),
                attachment(fileId(4), "Order", order, 900, deleted = true),
            ),
        )

        val plan = BackupParts.plan(backup, maxBytes = 800)

        // The plant's file travels with the plant, and an order's files are kept together
        assertEquals(2, plan.count)
        assertEquals(setOf(fileId(1)), plan.parts[0].fileIds)
        assertEquals(setOf(fileId(2), fileId(3)), plan.parts[1].fileIds)
        assertFalse(plan.parts.any { fileId(4) in it.fileIds })
    }

    @Test
    fun whatOnlyOneSpellingCallsDeletedIsSavedWithItsBytes() {
        // Deleted to sync alone, to the web alone, and to both, with the two names in either order
        fun spelled(record: JsonObject, sync: Boolean, web: Boolean, webLast: Boolean): JsonObject {
            val exact = "deletedAt" to if (sync) JsonPrimitive(at) else JsonNull
            val other = "DeletedAt" to if (web) JsonPrimitive(at) else JsonNull
            // The web reads the last spelling, which is the exact name when it comes after the other
            val pair = if (webLast) listOf(exact, other) else listOf(other, "deletedAt" to other.second)
            return JsonObject(record + pair)
        }
        val cases = listOf(true to false, false to true, true to true)
        val photos = cases.mapIndexed { i, (sync, web) -> spelled(photo(photoId(i + 1), "Plant", monstera), sync, web, true) }
        val files = cases.mapIndexed { i, (sync, web) -> spelled(attachment(fileId(i + 1), "Plant", monstera, 10), sync, web, true) }
        val both = spelled(photo(photoId(4), "Plant", monstera), sync = true, web = true, webLast = false)

        val part = BackupParts.plan(file(plants = listOf(record(monstera)), photos = photos + both, files = files)).parts.single()

        assertEquals(setOf(photoId(1), photoId(2)), part.photoIds)
        assertEquals(setOf(fileId(1), fileId(2)), part.fileIds)
    }

    @Test
    fun partFilesAreNamedWithTheirNumberAndSmallBeforeTheDate() {
        val day = LocalDate.parse("2026-11-22")

        assertEquals("stikling-backup-2026-11-22-part-1-of-3.zip", BackupParts.fileName("stikling-backup", day, 1, 3))
        assertEquals("stikling-backup-2026-11-22.zip", BackupParts.fileName("stikling-backup", day, 1, 1))
        assertEquals(
            "stikling-backup-small-2026-11-22.zip",
            BackupParts.fileName("stikling-backup", day, 1, 1, small = true),
        )
    }

    @Test
    fun aPhotoIsGuessedAtFromItsPixelsAndNeverBelowTheThumbnail() {
        assertEquals(300L * 300 / 3 + 40_000, BackupParts.estimatedBytes(photo(photoId(1), "Plant", monstera, width = 300, height = 300)))
        assertEquals(40_000, BackupParts.estimatedBytes(photo(photoId(2), "Plant", monstera, width = 0, height = 0)))
        assertEquals(40_000, BackupParts.estimatedBytes(photo(photoId(3), "Plant", monstera, width = -5, height = -5)))
        assertEquals(300_000_000L, BackupParts.MaxPartBytes)
    }
}
