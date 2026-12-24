package app.stikling.core.plants

import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class PlantFieldNamesTest {
    private val case = wireJson.parseToJsonElement(goldenVectors("plant-field-names"))
        .jsonObject.getValue("cases").jsonArray.single().jsonObject
    private val expected = case.getValue("expected").jsonObject
    private val collection = case.getValue("input").jsonObject
    private val empty = TodayStore(JsonObject(emptyMap()))
    private val store = object : RecordStore by empty {
        override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> =
            collection[kind]?.jsonArray.orEmpty().map { RawRecord.read(space, kind, it.toString()) }
        override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
            list(space, kind).filter { it.key.id in ids }
    }
    private val reader = PlantReader(store, empty.space, TimeZone.UTC)

    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.contentOrNull
    private fun JsonObject.ids(name: String) = getValue(name).jsonArray.map { it.jsonPrimitive.content }

    @Test
    fun theListShowsThePlantsThatTheWebShowsInTheSameOrder() = runTest {
        assertEquals(expected.ids("listed"), reader.load("en").filter(PlantQuery(PlantGroup.All)).map { it.plant.id })
    }

    @Test
    fun thePageShowsTheLastStoredSpellingOfItsFieldsAndVisiblePhotos() = runTest {
        val list = reader.load("en").rows.associateBy { it.plant.id }
        for (pageCase in expected.getValue("pages").jsonArray.map { it.jsonObject }) {
            val id = pageCase.text("id")!!
            val page = assertNotNull(reader.page(id, "en", null, CollectionRole.Editor, LocalDate(2026, 11, 1)), id)
            // What is visible on both the list and the detail page agrees, including the fallback used for remote plants.
            for (row in listOfNotNull(list[id], page.row, assertNotNull(reader.loadOne(id), id))) {
                assertEquals(pageCase.text("nickname"), row.plant.nickname, id)
                assertEquals(pageCase.ids("tags"), row.plant.tags, id)
                assertEquals(pageCase.text("collectionNumber"), row.number, id)
                assertEquals(pageCase.text("notes"), row.notes, id)
                assertEquals(pageCase.getValue("favourite").jsonPrimitive.boolean, row.favourite, id)
                assertEquals(pageCase.text("livesWith"), row.livesWith, id)
                assertEquals(pageCase.text("status"), row.status?.name, id)
                assertEquals(pageCase.text("cover"), row.cover?.id, id)
                val pictures = pageCase.getValue("photos").jsonArray.map { photo ->
                    val p = photo.jsonObject
                    PlantPicture(p.text("id")!!, Instant.parse(p.text("takenAt")!!), p.text("description"))
                }
                assertEquals(pictures, row.pictures, id)
            }
            assertEquals(pageCase.text("reason"), page.attention?.reason, id)
            assertEquals(pageCase.text("since"), page.attention?.since?.toString(), id)
            assertEquals(pageCase.text("form"), page.form.name, id)
            assertEquals(pageCase.text("parent"), page.parent?.plant?.id, id)
            assertEquals(pageCase.ids("children"), page.youngPlants.map { it.plant.id }, id)
        }
    }

    @Test
    fun aTagPageReadsTheSameSpellingsAsTheList() = runTest {
        val first = expected.getValue("pages").jsonArray.first().jsonObject
        assertEquals(listOf(first.text("id")), reader.loadTagged(first.ids("tags").single(), "en").map { it.plant.id })
    }

    @Test
    fun aLinkCanOpenTheSamePlantRegardlessOfGuidLetterCase() = runTest {
        val id = expected.ids("listed").first()
        val today = LocalDate(2026, 11, 1)
        val upper = assertNotNull(reader.page(id.uppercase(), "en", null, CollectionRole.Editor, today))
        val lower = assertNotNull(reader.page(id, "en", null, CollectionRole.Editor, today))
        assertEquals(id, upper.row.plant.id)
        assertEquals(lower.youngPlants.map { it.plant.id }, upper.youngPlants.map { it.plant.id })
    }

    @Test
    fun aPlantDeletedUnderTheLastSpellingCannotBeOpened() = runTest {
        for (id in expected.ids("deleted")) {
            assertNull(reader.loadOne(id), id)
            assertNull(reader.page(id, "en", null, CollectionRole.Editor, LocalDate(2026, 11, 1)), id)
        }
    }
}
