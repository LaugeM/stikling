package app.stikling.core.search

import app.stikling.core.respelledRows
import app.stikling.core.goldenVectors
import app.stikling.core.model.SearchText
import app.stikling.core.plants.PlantReader
import app.stikling.core.names.EverydayNameBook
import app.stikling.core.names.EverydayNames
import app.stikling.core.pots.LibraryPot
import app.stikling.core.today.TodayStore
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

open class SearchGoldenVectorsTest {
    protected open fun spell(rows: JsonObject) = rows

    @Test
    fun matchesWebSearchVectors() = runTest {
        val cases = Json.parseToJsonElement(goldenVectors("search")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.isNotEmpty())
        for (caseElement in cases) {
            val case = caseElement.jsonObject
            val name = case.getValue("name").jsonPrimitive.content
            val input = case.getValue("input").jsonObject
            val now = Instant.parse(input.getValue("now").jsonPrimitive.content)
            val language = input.getValue("language").jsonPrimitive.content
            val store = TodayStore(spell(input.getValue("collection").jsonObject))
            val files = (input["everyday"] as? JsonArray).orEmpty().map { EverydayNames.read(it.toString()) }
            val everyday = EverydayNameBook(files, language)
            val catalog = SearchLoader(store, store.space, TimeZone.UTC, now = { now },
                potTitle = { potTitle(it, language) }, everyday = everyday::of).load(language)
            val expectedQueries = case.getValue("expected").jsonArray

            for (entryElement in expectedQueries) {
                val entry = entryElement.jsonObject
                val query = entry["query"]?.jsonPrimitive?.contentOrNull
                val actual = catalog.index.find(query)
                val label = "$name [$query]"
                assertGroup(label, "places", entry.getValue("places").jsonArray, actual.places)
                assertGroup(label, "plants", entry.getValue("plants").jsonArray, actual.plants)
                assertGroup(label, "propagations", entry.getValue("propagations").jsonArray, actual.propagations)
                assertGroup(label, "notes", entry.getValue("notes").jsonArray, actual.notes)
                assertGroup(label, "wishes", entry.getValue("wishes").jsonArray, actual.wishes)
                assertGroup(label, "pots", entry.getValue("pots").jsonArray, actual.pots)
                assertGroup(label, "tags", entry.getValue("tags").jsonArray, actual.tags)
            }
        }
    }

    /** As the app writes it from its resources, for the pots in the vectors. */
    private fun potTitle(pot: LibraryPot, language: String): String {
        val danish = language == "da"
        val family = pot.name?.trim()?.ifEmpty { null }
            ?: if (danish) "Grøn yderpotte i keramik" else "Green ceramic outer pot"
        val top = pot.topCm ?: return family
        return "$family, ${if (danish) top.replace('.', ',') else top} cm"
    }

    @Test
    fun theSearchReadsTheLastSpellingOfAField() = runTest {
        val json = Json.parseToJsonElement("""
            {"plants":[{"id":"abcdef00-1234-4567-89ab-000000000001","nickname":"Old","Nickname":"Fern",
              "tags":["gone"],"Tags":["shady"],"deletedAt":"2026-01-01T00:00:00Z","DeletedAt":null}]}
        """).jsonObject
        val store = TodayStore(json)

        val catalog = SearchLoader(store, store.space, TimeZone.UTC).load("en")

        assertEquals(1, catalog.index.find("fern").plants.size)
        assertEquals(1, catalog.index.find("shady").tags.size)
        assertEquals(0, catalog.index.find("gone").tags.size)
    }

    @Test
    fun aPotThatCantBeReadDoesNotStopTheSearch() = runTest {
        fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
        val json = Json.parseToJsonElement("""
            {
              "pots": [
                {"id":"${id(1)}","name":"Broken pot","owned":"many"},
                {"id":"${id(2)}","name":"Whole pot"}
              ]
            }
        """).jsonObject
        val store = TodayStore(json)

        val catalog = SearchLoader(store, store.space, TimeZone.UTC).load("en")

        assertEquals(listOf(id(2)), catalog.index.find("pot").pots.map { it.id })
    }

    @Test
    fun foldHandlesAccentsDanishAndEmoji() {
        assertEquals("cafe", SearchText.fold("Café"))
        assertEquals("alocasia", SearchText.fold("ALOCASIA"))
        assertEquals("creme brulee", SearchText.fold("Crème brûlée"))
        assertEquals("e", SearchText.fold("e\u0301"))
        assertEquals("", SearchText.fold(null))
        assertEquals("", SearchText.fold(""))
        assertEquals("blabaer", SearchText.fold("Blåbær"))
        assertEquals("rod", SearchText.fold("RØD"))
        assertEquals("aeble", SearchText.fold("Æble"))
        assertEquals("gron", SearchText.fold("Grön"))
        assertEquals("alborg", SearchText.fold("Ålborg"))
        assertEquals("🌱 hoya", SearchText.fold("🌱 Hoya"))
    }

    @Test
    fun unreadableRecordsAndLivesElsewhereWorkCleanly() = runTest {
        fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
        val json = Json.parseToJsonElement("""
            {
              "plants": [
                {"id":"${id(1)}","nickname":"Grandma fern","livesElsewhere":true,"livesWith":"Grandma","coverPhotoId":"${id(5)}"},
                {"id":"${id(2)}","nickname":"Bad tags","tags":[null,42]}
              ],
              "photos": [
                {"id":"${id(5)}","subjectId":"${id(1)}","takenAt":"2026-03-01T10:00:00Z"},
                {"id":"${id(6)}","subjectId":"${id(1)}","isReference":true,"takenAt":"2026-03-02T10:00:00Z"}
              ],
              "places": [
                {"id":"${id(7)}","name":"Living room","createdAt":"not-a-date"}
              ]
            }
        """).jsonObject
        val store = TodayStore(json)

        val catalog = SearchLoader(store, store.space, TimeZone.UTC).load("en")
        assertEquals(listOf(id(1)), catalog.index.find("grandma").plants.map { it.id })
        assertEquals(id(5), catalog.covers[id(1)]?.id)

        val plantStore = TodayStore(json)
        val row = PlantReader(plantStore, plantStore.space, TimeZone.UTC).loadOne(id(1))
        assertNotNull(row)
        assertEquals("Grandma fern", row.plant.nickname)
        assertTrue(row.plant.livesElsewhere)
        assertEquals(id(5), row.cover?.id)
    }

    @Test
    fun logsAndHistoryLinesWithImportedNamesAreSearchedAsTheWebReadsThem() = runTest {
        fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
        val json = Json.parseToJsonElement("""
            {
              "plants": [{"id":"${id(1)}","nickname":"Fern"}],
              "careLogs": [
                {"id":"${id(2)}","PlantId":"${id(1)}","OccurredOn":"2026-03-01","Notes":"aphids"},
                {"id":"${id(3)}","plantId":"${id(1)}","occurredOn":"2026-03-02","notes":"thrips",
                 "deletedAt":"2026-03-03T10:00:00Z","DeletedAt":null},
                {"id":"${id(4)}","plantId":"${id(1)}","occurredOn":"2026-03-03","notes":"gnats",
                 "DeletedAt":"2026-03-03T10:00:00Z"}
              ],
              "timeline": [
                {"id":"${id(5)}","SubjectId":"${id(1)}","Kind":"Note","Text":"mildew",
                 "OccurredAt":"2026-03-04T10:00:00Z"},
                {"id":"${id(6)}","subjectId":"${id(1)}","kind":"Note","text":"scale",
                 "occurredAt":"2026-03-05T10:00:00Z","DeletedAt":"2026-03-06T10:00:00Z"}
              ]
            }
        """).jsonObject
        val store = TodayStore(json)

        val index = SearchLoader(store, store.space, TimeZone.UTC).load("en").index
        fun found(word: String) = index.find(word).notes.map { it.id }

        assertEquals(listOf(id(2)), found("aphids"))
        assertEquals(listOf(id(3)), found("thrips"))
        assertEquals(emptyList(), found("gnats"))
        assertEquals(listOf(id(5)), found("mildew"))
        assertEquals(emptyList(), found("scale"))
    }

    private fun assertGroup(caseLabel: String, group: String, expected: JsonArray, actual: List<SearchItem>) {
        assertEquals(expected.size, actual.size, "$caseLabel ($group) size mismatch: actual=$actual")
        for (i in expected.indices) {
            val exp = expected[i].jsonObject
            val act = actual[i]
            val prefix = "$caseLabel ($group[$i])"
            assertEquals(exp.getValue("kind").jsonPrimitive.content, act.kind.name, "$prefix kind")
            assertEquals(exp.getValue("id").jsonPrimitive.content, act.id, "$prefix id")
            assertEquals(exp.getValue("title").jsonPrimitive.content, act.title, "$prefix title")
            assertEquals(exp["subtitle"]?.jsonPrimitive?.contentOrNull, act.subtitle, "$prefix subtitle")
            assertEquals(exp["meta"]?.jsonPrimitive?.contentOrNull, act.meta, "$prefix meta")
            assertEquals(exp.getValue("gone").jsonPrimitive.boolean, act.gone, "$prefix gone")
            val expNote = exp["note"] as? JsonObject
            if (expNote == null) {
                assertNull(act.note, "$prefix note should be null")
            } else {
                val actNote = assertNotNull(act.note, "$prefix note should not be null")
                assertEquals(expNote.getValue("source").jsonPrimitive.content, actNote.source.name, "$prefix note.source")
                assertEquals(Instant.parse(expNote.getValue("date").jsonPrimitive.content), actNote.date, "$prefix note.date")
                assertEquals(expNote["ownerType"]?.jsonPrimitive?.contentOrNull, actNote.ownerType?.name, "$prefix note.ownerType")
                assertEquals(expNote.getValue("ownerId").jsonPrimitive.content, actNote.ownerId, "$prefix note.ownerId")
                assertEquals(expNote.getValue("ownerName").jsonPrimitive.content, actNote.ownerName, "$prefix note.ownerName")
                assertEquals(expNote.getValue("label").jsonPrimitive.content, actNote.label, "$prefix note.label")
                assertEquals(expNote.getValue("snippet").jsonPrimitive.content, actNote.snippet, "$prefix note.snippet")
                val expRanges = expNote.getValue("ranges").jsonArray.map { r ->
                    val obj = r.jsonObject
                    TextRange(obj.getValue("start").jsonPrimitive.int, obj.getValue("length").jsonPrimitive.int)
                }
                assertEquals(expRanges, actNote.ranges, "$prefix note.ranges")
            }
        }
    }
    @Test
    fun aStatusOrAMediumStoredAsItsNumberIsRead() = runTest {
        val json = Json.parseToJsonElement("""{"plants":[{"id":"abcdef00-1234-4567-89ab-000000000001","nickname":"Fern","status":1}],
            "propagations":[{"id":"abcdef00-1234-4567-89ab-000000000002","nickname":"Mint","medium":2,"startedOn":"2026-04-01"}]}
        """).jsonObject
        val store = TodayStore(json)

        val index = SearchLoader(store, store.space, TimeZone.UTC).load("en").index

        assertTrue(index.find("fern").plants.single().gone)
        assertEquals(1, index.find("leca").propagations.size)
    }

    @Test
    fun aHistoryLineWithImportedNamesIsFound() = runTest {
        val json = Json.parseToJsonElement("""{"plants":[{"id":"abcdef00-1234-4567-89ab-000000000001","nickname":"Fern"}],
            "timeline":[{"id":"abcdef00-1234-4567-89ab-000000000002","subjectId":"abcdef00-1234-4567-89ab-000000000001",
              "subjectType":"Plant","kind":"Change","occurredAt":"2026-04-01T09:00:00Z",
              "Lines":[{"Key":"MovedTo","Args":[{"Text":"Greenhouse"}]}]}]}
        """).jsonObject
        val store = TodayStore(json)

        // What the app wrote is put into words from its lines, as the screen does
        val catalog = SearchLoader(store, store.space, TimeZone.UTC, written = { _, _, lines, _ ->
            lines.flatMap { (it["args"] as JsonArray) }.joinToString { it.jsonObject["text"]?.jsonPrimitive?.content.orEmpty() }
        }).load("en")

        assertEquals(1, catalog.index.find("greenhouse").notes.size)
    }

}

/** The same vectors with every field name spelled another way, so a read by an exact name shows. */
class RespelledSearchGoldenVectorsTest : SearchGoldenVectorsTest() {
    override fun spell(rows: JsonObject) = rows.respelledRows()
}
