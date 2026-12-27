package app.stikling.core.propagations

import app.stikling.core.care.SubjectType
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.PlantLogWrites
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.TodayStore
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class BatchEntryTest {
    private val batch = "abcdef00-1234-4567-89ab-000000000001"
    private val me = "abcdef00-1234-4567-89ab-000000000009"
    private val other = "abcdef00-1234-4567-89ab-000000000008"
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')

    private fun entry(n: Int, by: String, fields: String) =
        """{"id":"${id(n)}","subjectId":"$batch","subjectType":"Propagation","createdBy":"$by",$fields,
            "occurredAt":"2026-04-${10 + n % 10}T09:00:00Z","createdAt":"2026-04-02T09:00:00Z","deletedAt":null}"""

    private val input = """{"propagations":[{"id":"$batch","startedOn":"2026-04-01"}],"timeline":[
        ${entry(11, me, """"kind":"Note","text":"Mine"""")},
        ${entry(12, other, """"kind":"Note","text":"Theirs"""")},
        ${entry(13, me, """"kind":"Change","event":"Measured","text":"Measured: 4 cm tall"""")},
        ${entry(14, me, """"kind":"Change","text":"Moved to water"""")},
        ${entry(15, me, """"kind":"Created","text":"Started"""")},
        ${entry(16, me, """"kind":"Change","text":"Gnats","pestCaseId":"${id(40)}"""")}
    ]}"""

    /** The entries this person may delete, and the ones they may correct too. */
    private suspend fun offered(role: CollectionRole): Pair<Set<String>, Set<String>> {
        val store = TodayStore(Json.parseToJsonElement(input).jsonObject)
        val loader = PropagationLoader(store, store.space, TimeZone.UTC)
        val row = loader.load(LocalDate(2026, 4, 30), "en").filter(Progress.All).single()
        val entries = loader.history(row, person = me, role = role).entries
        assertEquals(6, entries.size)
        return entries.filter { it.canChange }.map { it.id }.toSet() to entries.filter { it.canCorrect }.map { it.id }.toSet()
    }

    @Test
    fun whatCanBeOpenedIsTheWebs() = runTest {
        val (editorDeletes, editorCorrects) = offered(CollectionRole.Editor)
        assertEquals(setOf(id(11), id(12), id(13), id(16)), editorDeletes)
        assertEquals(setOf(id(11), id(12), id(13)), editorCorrects)
        assertEquals(setOf(id(11)) to setOf(id(11)), offered(CollectionRole.Helper))
        assertEquals(emptySet<String>() to emptySet(), offered(CollectionRole.Viewer))
    }

    @Test
    fun aNoteThatHasComeBackAndBeenDoneIsMarked() = runTest {
        val input = """{"propagations":[{"id":"$batch","startedOn":"2026-04-01"}],"timeline":[
            ${entry(11, me, """"kind":"Note","text":"Done","comesBackOn":"2026-12-17","cameBackDoneOn":"2026-12-17"""")},
            ${entry(12, me, """"kind":"Note","text":"Waiting","comesBackOn":"2026-12-17"""")}
        ]}"""
        val store = TodayStore(Json.parseToJsonElement(input).jsonObject)
        val loader = PropagationLoader(store, store.space, TimeZone.UTC)
        val row = loader.load(LocalDate(2026, 4, 30), "en").filter(Progress.All).single()

        val entries = loader.history(row, person = me, role = CollectionRole.Editor).entries.associateBy { it.id }

        assertTrue(entries.getValue(id(11)).cameBack)
        assertFalse(entries.getValue(id(12)).cameBack)
    }

    @Test
    fun aCorrectedDayMovesThePhotosInEverySpelling() {
        val space = RecordSpace(RecordOwner.Collection, "synthetic")
        val context = WriteContext(space, Instant.parse("2026-04-20T10:00:00Z"), TimeZone.UTC, null) { id(99) }
        val note = RawRecord.read(space, "timeline", entry(11, me, """"kind":"Note","text":"Mine","photoIds":["${id(50)}"]"""))
        val photo = RawRecord.read(space, "photos", """{"id":"${id(50)}","takenAt":"2026-04-11T09:00:00Z",
            "TakenAt":"2026-04-11T09:00:00Z","updatedAt":"2026-04-11T09:00:00Z","deletedAt":null}""")
        val writer = PlantLogWrites(context, CollectionRole.Editor)

        val writes = writer.correctEntry(batch, note, "Mine", LocalDate(2026, 4, 3), listOf(photo),
            subjectType = SubjectType.Propagation)

        val moved = photo.edit(writes.filterIsInstance<RecordWrite.Edit>().single { it.key == photo.key }.edits).data
        assertEquals("2026-04-03T12:00:00+00:00", moved.getValue("takenAt").jsonPrimitive.content)
        assertEquals(moved["takenAt"], moved["TakenAt"])
        // A plant's page can't correct a propagation's entry by mistake
        assertFailsWith<IllegalArgumentException> { writer.correctEntry(batch, note, "New", LocalDate(2026, 4, 3), emptyList()) }
    }

    @Test
    fun aKindInOtherLettersIsCorrectedAsItIsOffered() {
        val space = RecordSpace(RecordOwner.Collection, "synthetic")
        val context = WriteContext(space, Instant.parse("2026-04-20T10:00:00Z"), TimeZone.UTC, null) { id(99) }
        val note = RawRecord.read(space, "timeline", entry(11, me, """"kind":"note","text":"Mine","updatedAt":"2026-04-02T09:00:00Z""""))
        val writes = PlantLogWrites(context, CollectionRole.Editor)
            .correctEntry(batch, note, "New", LocalDate(2026, 4, 11), emptyList(), subjectType = SubjectType.Propagation)
        val saved = note.edit(assertIs<RecordWrite.Edit>(writes.single()).edits).data
        assertEquals("New", saved.getValue("text").jsonPrimitive.content)
    }

    @Test
    fun aHistoryLineWithImportedNamesIsRead() = runTest {
        val input = """{"propagations":[{"id":"$batch","startedOn":"2026-04-01"}],"timeline":[
            ${entry(11, me, """"kind":"Change","Lines":[{"Key":"PlacedIn","Args":[{"Text":"Window"}]}]""")}
        ]}"""
        val store = TodayStore(Json.parseToJsonElement(input).jsonObject)
        val loader = PropagationLoader(store, store.space, TimeZone.UTC)
        val row = loader.load(LocalDate(2026, 4, 30), "en").filter(Progress.All).single()

        val line = loader.history(row, person = me, role = CollectionRole.Editor).entries.single().lines.single()

        assertEquals(JsonPrimitive("PlacedIn"), line["key"])
        assertEquals(JsonPrimitive("Window"), line.getValue("args").jsonArray.single().jsonObject["text"])
    }
}
