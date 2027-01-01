package app.stikling.core.shelves

import app.stikling.core.care.SubjectType
import app.stikling.core.plantform.LineageNotes
import app.stikling.core.plants.PlantReader
import app.stikling.core.plants.PlantWater
import app.stikling.core.plants.page
import app.stikling.core.propagations.PropagationLoader
import app.stikling.core.propagations.history
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

class ShelfHistoryTest {
    private val a = RecordSpace(RecordOwner.Collection, "a")
    private val b = RecordSpace(RecordOwner.Collection, "b")
    private val date = LocalDate(2026, 12, 12)
    private val zone = TimeZone.of("+01:00")
    private val late = "2026-12-11T23:15:00Z"
    private val early = "2026-12-11T20:00:00Z"
    private fun id(n: Int) = "00000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    // No implicit data or writes. The list and the set of batched keys are independently observable.
    private val rows = mutableMapOf<RecordKey, RawRecord>()
    private val lists = mutableListOf<String>()
    private val reads = mutableListOf<Set<String>>()
    private val store = object : RecordStore by TodayStore(JsonObject(emptyMap())) {
        override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
            lists += kind
            return rows.values.filter { it.key.space == space && it.key.kind == kind }.sortedBy { it.key.id }
        }
        override suspend fun find(key: RecordKey) = rows[key]
        override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>): List<RawRecord> {
            if (kind == "photos") reads += ids.toSet()
            return ids.mapNotNull { rows[RecordKey(space, kind, it)] }
        }
    }
    private fun put(kind: String, n: Int, space: RecordSpace = a, body: JsonObjectBuilder.() -> Unit = {}) {
        val raw = RawRecord.read(space, kind, buildJsonObject { put("id", id(n)); body() }.toString())
        rows[raw.key] = raw
    }
    private fun photo(n: Int, at: String = late, type: String = "Place", space: RecordSpace = a, gone: Boolean = false) =
        put("photos", n, space) {
            put("subjectType", type); put("subjectId", id(3)); put("takenAt", at)
            if (gone) put("deletedAt", late)
        }
    private fun mark(n: Int, p: Int, type: String = "Plant", at: String = early, x: Double = .6,
                     space: RecordSpace = a, gone: Boolean = false) = put("photoMarks", n, space) {
        put("SubjectType", type); put("SUBJECTID", id(1)); put("photoId", id(p)); put("x", x); put("y", .3)
        put("createdAt", at); if (gone) put("DeletedAt", late)
    }
    private fun subjects(space: RecordSpace = a) {
        put("plants", 1, space) { put("nickname", "Fern") }
        put("propagations", 1, space) { put("nickname", "Cutting") }
        put("places", 3, space) { put("name", "Window"); put("roomId", id(4)) }
        put("places", 4, space) { put("name", "Hall") }
    }
    private suspend fun shots(space: RecordSpace = a, kind: SubjectType = SubjectType.Plant) =
        shelfHistory(store, space, zone, kind, id(1))

    @Test fun oneIndexedMarkSelectionAndOnePhotoKeyBatchNoAlbumScan() = runTest {
        subjects(); photo(6); photo(7); photo(99)
        mark(11, 6, at = late, x = .8); mark(13, 6, x = .7); mark(12, 6, x = .1); mark(14, 7)
        val shots = shots()
        assertEquals(listOf(id(7), id(6)), shots.map { it.id })
        assertEquals(ShelfPoint(.1, .3), shots.last().point)
        assertEquals(date, shots.last().day)
        assertEquals("Hall / Window", shots.last().place)
        assertEquals(listOf(setOf(id(6), id(7))), reads)
        assertEquals(listOf("photoMarks", "places"), lists)
    }

    @Test fun shelfPhotosKeepTheWaterTypeAndFamilyLinksOnTheSameProfiles() = runTest {
        put("plants", 1) { put("nickname", "Fern"); put("parentPlantId", id(2)); put("waterType", "Tap") }
        put("propagations", 1) { put("nickname", "Cutting"); put("parentPlantId", id(2)) }
        put("plants", 2) { put("nickname", "Parent"); put("parentPlantId", id(3)) }
        put("plants", 3) {
            put("nickname", "Grandparent")
            put("raisedAs", "WildCollected")
            put("nameNote", "K 17")
        }
        photo(6)
        mark(12, 6)
        mark(13, 6, "Propagation")

        val plant = assertNotNull(PlantReader(store, a, zone).page(id(1), "en", null, CollectionRole.Viewer, date))
        assertEquals(PlantWater.Tap, plant.waterType)
        assertEquals(LineageNotes.Fact(true, "K 17"), plant.collectorOrigin?.fact)
        assertEquals(id(3), plant.generation?.oldestId)
        assertEquals(id(6), plant.diary.flatMap { it.shelfPhotos }.single().id)

        val loader = PropagationLoader(store, a, zone)
        val history = loader.history(loader.load(date, "en").all.single(), false, null, CollectionRole.Viewer)
        assertEquals(plant.collectorOrigin?.fact, history.origin)
        assertEquals(plant.generation, history.generation)
        assertEquals(id(6), history.shelfPhotos.single().id)
    }

    @Test fun unreadableMarksAndPhotosLeaveBothProfilesAndTheirOtherPhotosIntact() = runTest {
        subjects()
        photo(6)
        photo(7)
        photo(8, at = "invalid")
        for ((index, type) in listOf("Plant", "Propagation").withIndex()) {
            val first = 20 + index * 3
            mark(first, 6, type)
            put("photoMarks", first + 1) {
                put("subjectType", type)
                put("subjectId", id(1))
                put("photoId", id(7))
                put("x", JsonNull)
                put("y", .3)
            }
            mark(first + 2, 8, type)
        }

        val plant = assertNotNull(PlantReader(store, a, zone).page(id(1), "en", null, CollectionRole.Viewer, date))
        assertEquals(listOf(id(6)), plant.diary.flatMap { it.shelfPhotos }.map { it.id })
        val loader = PropagationLoader(store, a, zone)
        val history = loader.history(loader.load(date, "en").all.single(), false, null, CollectionRole.Viewer)
        assertEquals(listOf(id(6)), history.shelfPhotos.map { it.id })
    }

    @Test fun bothRealProfilesKeepEqualIdsSeparateForEveryRoleAndNeverAddAnOwnedPhotoOrNote() = runTest {
        subjects(); photo(6); photo(7); mark(12, 6); mark(13, 7, "Propagation")
        for (role in CollectionRole.entries) {
            val plant = requireNotNull(PlantReader(store, a, zone).page(id(1), "da", null, role, date))
            assertEquals(listOf(id(6)), plant.diary.flatMap { it.shelfPhotos }.map { it.id })
            assertTrue(plant.diary.flatMap { it.entries }.isEmpty())
            assertTrue(plant.row.pictures.isEmpty())
            val loader = PropagationLoader(store, a, zone)
            val batch = loader.load(date, "en").all.single()
            val history = loader.history(batch, false, null, role)
            assertEquals(listOf(id(7)), history.shelfPhotos.map { it.id })
            assertTrue(history.entries.isEmpty())
            assertTrue(batch.photos.isEmpty())
        }
    }

    @Test fun removedMarksDisappearAndMissingRemovedAndNonPlacePicturesNeverShow() = runTest {
        subjects(); photo(6); photo(7, gone = true); photo(8, type = "Plant")
        mark(12, 6); mark(13, 7); mark(14, 8); mark(15, 9)
        assertEquals(listOf(id(6)), shots().map { it.id })
        mark(12, 6, gone = true)
        assertTrue(shots().isEmpty())
        assertFalse(id(6) in reads.last())
    }

    @Test fun anotherCollectionCannotSupplyAPhotoMarkOrPlaceOfThisCollection() = runTest {
        subjects(); subjects(b); photo(6); photo(7, space = b)
        mark(10, 6); mark(11, 6, space = b); mark(12, 7, space = b)
        assertEquals(listOf(id(6)), shots(a).map { it.id })
        assertEquals(listOf(id(7)), shots(b).map { it.id })
        assertTrue(shots(b, SubjectType.Propagation).isEmpty())
    }

    @Test fun anUnmarkedProfileDoesNotReadPhotosOrPlaces() = runTest {
        assertTrue(shots().isEmpty())
        assertTrue(reads.isEmpty()); assertEquals(listOf("photoMarks"), lists)
    }

    @Test fun aRemovedPlaceDoesNotHideThePhotoAndLocalDatesAndRowTiesAreStable() = runTest {
        photo(6); photo(7, at = early); mark(10, 6); mark(11, 7)
        val shots = shots()
        assertTrue(shots.all { it.place == null })
        assertEquals(listOf(date, LocalDate(2026,12,11)), shots.map { it.day })
        val rows = mergeShelfHistory(listOf(shots.first().at, shots.last().at), shots) { it }
        assertEquals(listOf(ShelfHistoryRow.Written(shots[0].at), ShelfHistoryRow.Shelf(shots[0]),
            ShelfHistoryRow.Written(shots[1].at), ShelfHistoryRow.Shelf(shots[1])), rows)
    }

    @Test fun detailHighlightsTheMatchingTypeAndReturnsToThatProfile() = runTest {
        subjects(); photo(6); mark(10, 6, x = .1); mark(11, 6, "Propagation", x = .9)
        val model = ShelfPhotoPageLoader(store, a, zone).load(CollectionRole.Viewer, "en")
        val photo = requireNotNull(model.detail(id(6), id(1), markType = SubjectType.Propagation))
        assertEquals(id(11), photo.openMarkId)
        assertEquals(SubjectType.Propagation, (photo.back as ShelfBack.Subject).item.kind)
        // The shelf detail's existing side list still groups by id, as on web. Only the focused dot is typed.
        assertEquals(SubjectType.Plant, photo.listed.single().subject.kind)
        assertFalse(photo.mayMark)
    }
}
