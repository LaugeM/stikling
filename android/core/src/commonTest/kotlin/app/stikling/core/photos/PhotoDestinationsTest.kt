package app.stikling.core.photos

import app.stikling.core.care.SubjectType
import app.stikling.core.sync.wireJson
import app.stikling.core.today.TodayStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

class PhotoDestinationsTest {
    private suspend fun load(collection: JsonObject): PhotoDestinations {
        val store = TodayStore(collection)
        return PhotoDestinations.load(store, store.space, vectorZone, "en")
    }

    @Test
    fun matchingPlantAndCuttingIdsAreDifferentRowsAfterRestoringAndFiltering() = runTest {
        val id = "abcdef00-1234-4567-89ab-000000000001"
        val collection = wireJson.parseToJsonElement(
            """{"plants":[{"id":"$id","nickname":"Fern"}],"propagations":[{"id":"$id","nickname":"Jar"}]}""",
        ) as JsonObject
        val rows = load(collection)
        val keys = rows.all.associate { it.type to it.choiceKey }
        assertEquals(2, keys.values.toSet().size)
        val saved = keys.getValue(SubjectType.Propagation)
        val restored = load(collection)
        assertEquals("Jar", restored.selected(saved, restored.all)?.subject?.nickname)
        assertNull(restored.selected(saved, restored.search("Fern")))
        assertNull(restored.selected(id, restored.search("Fern"))) // Old ambiguous choice, even with one row visible.
        assertEquals("Fern", restored.find(SubjectType.Plant, id)?.subject?.nickname)
        assertEquals("Jar", restored.find(SubjectType.Propagation, id)?.subject?.nickname)
        val one = load(JsonObject(collection - "propagations"))
        assertEquals("Fern", one.selected(id, one.all)?.subject?.nickname)
        assertNull(one.selected(saved, one.all))
    }

    @Test
    fun theChoicesMatchTheAddPhotosPage() = runTest {
        val cases = photoCases("photo-destinations")
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val input = case.obj("input")
            val expected = case.getValue("expected").jsonArray.map { it.jsonPrimitive.content }
            assertEquals(expected, load(input).search(input.str("search").orEmpty()).map { it.id }, case.str("name"))
        }
    }

    @Test
    fun aPlantsPhotosAreNotLostFromThePickerWhenAnOldTagListContainsNull() = runTest {
        val collection = wireJson.parseToJsonElement(
            """{"plants":[{"id":"abcdef00-1234-4567-89ab-000000000001","nickname":"Fern","tags":[null,"indoors"]},
                {"id":"abcdef00-1234-4567-89ab-000000000002","nickname":"Mint","tags":null}]}""",
        ) as JsonObject
        assertEquals(listOf("Fern", "Mint"), load(collection).all.map { it.subject.nickname })
    }

    @Test
    fun theLastSpellingDecidesWhatIsOffered() = runTest {
        val collection = wireJson.parseToJsonElement(
            """{"plants":[{"id":"abcdef00-1234-4567-89ab-000000000001","nickname":"Old","Nickname":"New",
                "collectionNumber":"A1","CollectionNumber":"B2","deletedAt":"2026-01-01T00:00:00Z","DeletedAt":null}]}""",
        ) as JsonObject
        val offered = load(collection)
        assertEquals(listOf("New"), offered.all.map { it.subject.nickname })
        assertEquals(1, offered.search("b2").size)
    }

    @Test
    fun aRecordThatCannotBeReadIsLeftOutAndChosenCoversAreKept() = runTest {
        val collection = wireJson.parseToJsonElement(
            """{"plants":[
                {"id":"abcdef00-1234-4567-89ab-000000000001","nickname":"A","coverPhotoId":"abcdef00-1234-4567-89ab-0000000000a1"},
                {"id":"abcdef00-1234-4567-89ab-000000000002","nickname":"B","coverPhotoId":"abcdef00-1234-4567-89ab-0000000000ff"},
                {"id":"abcdef00-1234-4567-89ab-000000000003","nickname":{"not":"text"}}],
              "photos":[
                {"id":"abcdef00-1234-4567-89ab-0000000000a1","subjectId":"abcdef00-1234-4567-89ab-000000000001","takenAt":"2026-01-01T10:00:00+00:00"},
                {"id":"abcdef00-1234-4567-89ab-0000000000a2","subjectId":"abcdef00-1234-4567-89ab-000000000001","takenAt":"2026-02-01T10:00:00+00:00"},
                {"id":"abcdef00-1234-4567-89ab-0000000000b1","subjectId":"abcdef00-1234-4567-89ab-000000000002","takenAt":"2026-01-01T10:00:00+00:00"},
                {"id":"abcdef00-1234-4567-89ab-0000000000b2","subjectId":"abcdef00-1234-4567-89ab-000000000002","takenAt":"2026-02-01T10:00:00+00:00"},
                {"id":"abcdef00-1234-4567-89ab-0000000000b3","subjectId":"abcdef00-1234-4567-89ab-000000000002","takenAt":"2026-03-01T10:00:00+00:00","isReference":true}]}""",
        ) as JsonObject
        assertEquals(listOf("A" to "abcdef00-1234-4567-89ab-0000000000a1", "B" to "abcdef00-1234-4567-89ab-0000000000ff"),
            load(collection).all.map { it.subject.nickname to it.coverId })
    }
}
