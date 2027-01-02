package app.stikling.core.backup

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.datetime.plus
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class PhotoFoldersTest {
    private val zone = UtcOffset.parse("+02:00").asTimeZone()
    private val created = "2026-01-01T00:00:00.0000000+00:00"
    private val updated = "2026-11-22T12:00:00.0000000+00:00"

    private val p1 = "a0000000-0000-0000-0000-000000000001"
    private val p2 = "a0000000-0000-0000-0000-000000000002"
    private val p3 = "a0000000-0000-0000-0000-000000000003"
    private val c1 = "b0000000-0000-0000-0000-000000000001"
    private val c2 = "b0000000-0000-0000-0000-000000000002"
    private val c3 = "b0000000-0000-0000-0000-000000000003"
    private val k1 = "c0000000-0000-0000-0000-000000000001"
    private val k2 = "c0000000-0000-0000-0000-000000000002"
    private val r1 = "d0000000-0000-0000-0000-000000000001"
    private val r2 = "d0000000-0000-0000-0000-000000000002"
    private val r3 = "d0000000-0000-0000-0000-000000000003"
    private val ph1 = "e0000000-0000-0000-0000-000000000001"
    private val ph2 = "e0000000-0000-0000-0000-000000000002"
    private val ph3 = "e0000000-0000-0000-0000-000000000003"
    private val ph4 = "e0000000-0000-0000-0000-000000000004"
    private val ph5 = "e0000000-0000-0000-0000-000000000005"
    private val ph6 = "e0000000-0000-0000-0000-000000000006"

    private fun two(value: Int) = value.toString().padStart(2, '0')

    private fun at(hour: Int, minute: Int, second: Int = 0) =
        "2026-10-15T${two(hour)}:${two(minute)}:${two(second)}.0000000+00:00"

    private fun createdPlus(days: Int) =
        "${LocalDate.parse("2026-01-01").plus(days, DateTimeUnit.DAY)}T00:00:00.0000000+00:00"

    private fun plant(
        id: String,
        nickname: String?,
        number: String? = null,
        status: String? = null,
        createdAt: String = createdPlus(1),
        deleted: Boolean = false,
    ) = buildJsonObject {
        put("id", id)
        put("updatedAt", updated)
        put("createdAt", createdAt)
        if (nickname != null) put("nickname", nickname)
        if (number != null) put("collectionNumber", number)
        if (status != null) put("status", status)
        if (deleted) put("deletedAt", created)
    }

    private fun propagation(
        id: String,
        nickname: String?,
        stage: String? = null,
        startedOn: String? = null,
        createdAt: String = created,
        deleted: Boolean = false,
    ) = buildJsonObject {
        put("id", id)
        put("updatedAt", updated)
        put("createdAt", createdAt)
        if (nickname != null) put("nickname", nickname)
        if (stage != null) put("stage", stage)
        if (startedOn != null) put("startedOn", startedOn)
        if (deleted) put("deletedAt", created)
    }

    private fun pot(
        id: String,
        name: String? = null,
        group: String? = null,
        material: String? = null,
        colour: String? = null,
        createdAt: String = created,
    ) = buildJsonObject {
        put("id", id)
        put("updatedAt", updated)
        put("createdAt", createdAt)
        if (name != null) put("name", name)
        if (group != null) put("group", group)
        if (material != null) put("material", material)
        if (colour != null) put("colour", colour)
    }

    private fun photo(
        id: String,
        type: String,
        subjectId: String,
        takenAt: String,
        createdAt: String = created,
        reference: Boolean = false,
        deleted: Boolean = false,
    ) = buildJsonObject {
        put("id", id)
        put("updatedAt", updated)
        put("createdAt", createdAt)
        put("subjectType", type)
        put("subjectId", subjectId)
        put("takenAt", takenAt)
        if (reference) put("isReference", true)
        if (deleted) put("deletedAt", created)
    }

    private fun place(
        id: String,
        name: String,
        roomId: String? = null,
        mergedIntoId: String? = null,
        createdAt: String = created,
        deletedAt: String? = null,
    ) = buildJsonObject {
        put("id", id)
        put("updatedAt", updated)
        put("createdAt", createdAt)
        put("name", name)
        if (roomId != null) put("roomId", roomId)
        if (mergedIntoId != null) put("mergedIntoId", mergedIntoId)
        if (deletedAt != null) put("deletedAt", deletedAt)
    }

    private fun file(
        plants: List<JsonObject> = emptyList(),
        propagations: List<JsonObject> = emptyList(),
        pots: List<JsonObject> = emptyList(),
        photos: List<JsonObject> = emptyList(),
        places: List<JsonObject> = emptyList(),
    ) = BackupFile(
        exportedAt = Instant.parse("2026-11-22T12:00:00Z"),
        lists = buildMap {
            put("plants", plants)
            put("propagations", propagations)
            put("pots", pots)
            put("photos", photos)
            put("places", places)
        },
    )

    private fun paths(
        plants: List<JsonObject> = emptyList(),
        propagations: List<JsonObject> = emptyList(),
        pots: List<JsonObject> = emptyList(),
        photos: List<JsonObject> = emptyList(),
        places: List<JsonObject> = emptyList(),
        includeGone: Boolean = true,
        includeReferences: Boolean = true,
        zone: TimeZone = this.zone,
    ): List<String> = PhotoFolders.plan(
        file(plants, propagations, pots, photos, places), zone, includeGone, includeReferences,
    ).map { it.second }

    @Test
    fun aPlantFolderHasTheCollectionNumberAndNameWhenThereIsANumber() {
        val paths = paths(
            plants = listOf(plant(p1, "Big Monstera", number = "117"), plant(p2, "Ficus")),
            photos = listOf(
                photo(ph1, "Plant", p1, at(10, 0)),
                photo(ph2, "Plant", p2, at(11, 0)),
            ),
        )

        assertEquals(
            listOf("Plants/117 Big Monstera/2026-10-15 12-00", "Plants/Ficus/2026-10-15 13-00"),
            paths,
        )
    }

    @Test
    fun filesAreNamedByTheLocalTimeTaken() {
        val paths = paths(
            plants = listOf(plant(p1, "Ficus")),
            photos = listOf(photo(ph1, "Plant", p1, at(23, 32))),
        )

        assertEquals(listOf("Plants/Ficus/2026-10-16 01-32"), paths)
    }

    @Test
    fun aPropagationFolderHasItsNameAndTheMonthItStarted() {
        val paths = paths(
            propagations = listOf(propagation(c1, "Coleus", startedOn = "2026-09-03")),
            photos = listOf(photo(ph1, "Propagation", c1, at(8, 0))),
        )

        assertEquals(listOf("Propagations/Coleus 2026-09/2026-10-15 10-00"), paths)
    }

    @Test
    fun aPotFolderHasItsNameOrTheOneMadeForIt() {
        val paths = paths(
            pots = listOf(
                pot(k1, name = "Clear nursery pot"),
                pot(k2, group = "Outer", material = "Ceramic", colour = "White", createdAt = createdPlus(1)),
            ),
            photos = listOf(
                photo(ph1, "Pot", k1, at(8, 0)),
                photo(ph2, "Pot", k2, at(9, 0)),
            ),
        )

        assertEquals(
            listOf(
                "Pots/Clear nursery pot/2026-10-15 10-00",
                "Pots/White ceramic outer pot/2026-10-15 11-00",
            ),
            paths,
        )
    }

    @Test
    fun namesAreMadeSafeForFileSystems() {
        val cases = listOf(
            "a/b\\c:d*e?f\"g<h>i|j" to "a b c d e f g h i j",
            "  too   many   spaces  " to "too many spaces",
            "Ends with dots..." to "Ends with dots",
            "Tab\there\u0001" to "Tabhere",
            "" to "Unnamed",
            "???" to "Unnamed",
            "CON" to "_CON",
            "com1.old" to "_com1.old",
            "Console" to "Console",
        )
        for ((name, expected) in cases) assertEquals(expected, PhotoFolders.safeName(name), name)
        assertEquals("Unnamed", PhotoFolders.safeName(null))
    }

    @Test
    fun longNamesAreCutAt80CharactersWithoutATrailingSpace() {
        assertEquals("a".repeat(79), PhotoFolders.safeName("a".repeat(79) + " bbb"))
        assertTrue(PhotoFolders.safeName("x".repeat(200)).length <= 80)
    }

    @Test
    fun subjectsWithTheSameFolderNameAreNumberedOldestFirst() {
        val paths = paths(
            plants = listOf(
                plant(p1, "Pothos", createdAt = createdPlus(5)),
                plant(p2, "pothos", createdAt = createdPlus(2)),
                plant(p3, "Pothos", createdAt = createdPlus(1)),
            ),
            photos = listOf(
                photo(ph1, "Plant", p1, at(1, 0)),
                photo(ph2, "Plant", p2, at(2, 0)),
                photo(ph3, "Plant", p3, at(3, 0)),
            ),
        )

        assertEquals(
            listOf(
                "Plants/Pothos (3)/2026-10-15 03-00",
                "Plants/pothos (2)/2026-10-15 04-00",
                "Plants/Pothos/2026-10-15 05-00",
            ),
            paths,
        )
    }

    @Test
    fun aSecondPhotoInTheSameMinuteInTheSameFolderIsNumbered() {
        val paths = paths(
            plants = listOf(plant(p1, "Ficus"), plant(p2, "Hoya")),
            photos = listOf(
                photo(ph1, "Plant", p1, at(10, 5, 10)),
                photo(ph2, "Plant", p1, at(10, 5, 40)),
                photo(ph3, "Plant", p1, at(10, 5, 50)),
                photo(ph4, "Plant", p2, at(10, 5, 20)),
            ),
        )

        assertEquals(
            listOf(
                "Plants/Ficus/2026-10-15 12-05",
                "Plants/Ficus/2026-10-15 12-05 (2)",
                "Plants/Ficus/2026-10-15 12-05 (3)",
                "Plants/Hoya/2026-10-15 12-05",
            ),
            paths.sorted(),
        )
    }

    @Test
    fun gonePlantsAndFinishedPropagationsAreLeftOutUnlessIncluded() {
        val plants = listOf(
            plant(p1, "Active"),
            plant(p2, "Died", status = "Died"),
            plant(p3, "Sold", status = "Sold"),
        )
        val propagations = listOf(
            propagation(c1, "Going", stage = "Rooting", startedOn = "2026-01-01"),
            propagation(c2, "Done", stage = "Done", startedOn = "2026-01-01"),
            propagation(c3, "Failed", stage = "Failed", startedOn = "2026-01-01"),
        )
        val photos = listOf(
            photo(ph1, "Plant", p1, at(1, 0)),
            photo(ph2, "Plant", p2, at(1, 0)),
            photo(ph3, "Plant", p3, at(1, 0)),
            photo(ph4, "Propagation", c1, at(2, 0)),
            photo(ph5, "Propagation", c2, at(2, 0)),
            photo(ph6, "Propagation", c3, at(2, 0)),
        )

        val kept = paths(plants, propagations, photos = photos, includeGone = false)
        val everything = paths(plants, propagations, photos = photos, includeGone = true)

        assertEquals(2, kept.size)
        assertTrue(kept.any { it.startsWith("Plants/Active/") })
        assertTrue(kept.any { it.startsWith("Propagations/Going ") })
        assertEquals(6, everything.size)
    }

    @Test
    fun deletedPhotosAndPhotosOfDeletedOrMissingSubjectsAreLeftOut() {
        val kept = photo(ph2, "Plant", p1, at(2, 0))
        val plan = PhotoFolders.plan(file(
            plants = listOf(plant(p1, "Ficus"), plant(p2, "Gone", deleted = true)),
            photos = listOf(
                photo(ph1, "Plant", p1, at(1, 0), deleted = true),
                kept,
                photo(ph3, "Plant", p2, at(3, 0)),
                photo(ph4, "Plant", "d0000000-0000-0000-0000-000000000009", at(4, 0)),
            ),
        ), zone, includeGone = true, includeReferences = true)

        assertEquals(listOf(ph2), plan.map { it.first })
    }

    @Test
    fun photoZipPlanUsesTheExactSyncTombstoneButDoesNotRewriteABackup() {
        val removed = JsonObject(photo(ph1, "Plant", p1, at(1, 0), deleted = true) +
            ("DeletedAt" to JsonNull))
        val live = photo(ph2, "Plant", p1, at(2, 0))
        val incomplete = JsonObject(removed - "updatedAt" + ("id" to kotlinx.serialization.json.JsonPrimitive(ph3)))
        val file = file(plants = listOf(plant(p1, "Fern")), photos = listOf(removed, live, incomplete))
        val plan = PhotoFolders.plan(file, zone, true, true)
        assertEquals(setOf(ph2, ph3), plan.map { it.first }.toSet())
        assertEquals(listOf(removed, live, incomplete), file.records(BackupLists.photos))
    }

    @Test
    fun photoZipPlanRefusesQuotedDimensionsInsteadOfReturningAPartialList() {
        val first = photo(ph1, "Plant", p1, at(1, 0))
        val bad = JsonObject(photo(ph2, "Plant", p1, at(2, 0)) +
            ("width" to kotlinx.serialization.json.JsonPrimitive("12")))
        val file = file(plants = listOf(plant(p1, "Fern")), photos = listOf(first, bad))
        assertFailsWith<ArchivePhotosUnreadable> { PhotoFolders.plan(file, zone, true, true) }
        assertEquals(listOf(first, bad), file.records(BackupLists.photos))
    }

    @Test
    fun referencePhotosGoInTheirOwnFolderOrAreLeftOut() {
        val backup = file(
            plants = listOf(plant(p1, "Fern")),
            photos = listOf(
                photo(ph1, "Plant", p1, "2026-10-01T12:00:00.0000000+00:00"),
                photo(ph2, "Plant", p1, "2026-10-02T12:00:00.0000000+00:00", reference = true),
            ),
        )

        val all = PhotoFolders.plan(backup, TimeZone.UTC, includeGone = true, includeReferences = true)
            .map { it.second }
        val without = PhotoFolders.plan(backup, TimeZone.UTC, includeGone = true, includeReferences = false)
            .map { it.second }

        assertEquals(
            listOf("Plants/Fern/2026-10-01 12-00", "Plants/Fern/Reference/2026-10-02 12-00"),
            all,
        )
        assertEquals(listOf("Plants/Fern/2026-10-01 12-00"), without)
    }

    @Test
    fun shelfPhotosGetAFolderForEachPlaceByItsWholeName() {
        val plan = PhotoFolders.plan(file(
            places = listOf(
                place(r1, "Living room"),
                place(r2, "On top of the PC", roomId = r1, createdAt = createdPlus(1)),
                place(r3, "Lounge", mergedIntoId = r1, createdAt = createdPlus(2), deletedAt = createdPlus(3)),
            ),
            photos = listOf(
                photo(ph1, "Place", r2, at(10, 0)),
                photo(ph2, "Place", r3, at(11, 0)),
                photo(ph3, "Place", "d0000000-0000-0000-0000-000000000009", at(12, 0)),
            ),
        ), zone, includeGone = true, includeReferences = true).map { it.second }

        assertEquals(
            listOf(
                "Shelf photos/Living room On top of the PC/2026-10-15 12-00",
                "Shelf photos/Living room/2026-10-15 13-00",
                "Shelf photos/Place removed/2026-10-15 14-00",
            ),
            plan,
        )
    }
}
