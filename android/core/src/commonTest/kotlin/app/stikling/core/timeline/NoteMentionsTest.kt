package app.stikling.core.timeline

import app.stikling.core.care.SubjectType
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.goldenVectors
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.measurements.isNoteSaved
import app.stikling.core.propagations.PotUpWrites
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.string
import app.stikling.core.today.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class NoteMentionsTest {
    private val space = RecordSpace(RecordOwner.Collection, "demo")
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
    private fun target(n: Int, name: String, kind: SubjectType = SubjectType.Plant) = MentionChoice(MentionTarget(kind, id(n)), name)
    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject
    private fun row(kind: String, n: Int, fields: String) = RawRecord.read(space, kind, """{"id":"${id(n)}",$fields}""")
    private val now = Instant.parse("2026-12-10T12:00:00Z")
    private val day = LocalDate(2026, 12, 10)
    private val c = WriteContext(space, now, TimeZone.UTC, id(91)) { id(99) }
    private val fern = target(1, "Fern")
    private val mint = target(2, "Mint", SubjectType.Propagation)
    private val missing = obj("""{"ID":"${id(3)}","Kind":"Plant","Name":"Away","Future":{"leaves":4}}""")

    @Test fun pickerWordsAndKeptLinksMatchCSharp() {
        for (one in obj(goldenVectors("note-mentions")).getValue("cases").jsonArray.map { it.jsonObject }) {
            val input = one.getValue("input").jsonObject
            val wanted = one.getValue("expected").jsonObject
            fun JsonObject.words(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }
            val all = input.words("names").mapIndexed { i, name -> target(i + 1, name) }
            val text = input.getValue("text").jsonPrimitive.content
            val caret = input.getValue("caret").jsonPrimitive.int
            val hint = Mentions.typing(text, caret)
            val name = one.getValue("name").jsonPrimitive.content
            assertEquals(wanted["start"]?.jsonPrimitive?.intOrNull, hint?.start, name)
            assertEquals(wanted["query"].string, hint?.query, name)
            assertEquals(wanted.words("choices"), hint?.let { MentionCatalog(all, input["language"].string ?: "en").choose(it.query).map { c -> c.name } }.orEmpty(), name)
            assertEquals(wanted.words("kept"), Mentions.keep(text, all.map { it.raw() }).map { it.webField("name").string }, name)
            assertEquals(wanted["snippet"].string, Mentions.snippet(text), name)
        }
    }

    @Test fun replacingTheQueryAtTheCaretPreservesTheSuffixAndMakesOnlyPickedNamesLinks() {
        val first = checkNotNull(Mentions.pick("With @fe again", 8, emptyList(), fern))
        assertEquals("With @Fern again", first.text)
        assertEquals(first.text.indexOf("again"), first.caret)
        val second = checkNotNull(Mentions.pick(first.text + " @m", first.text.length + 3, first.picked, mint))
        assertEquals("With @Fern again @Mint ", second.text)
        val otherFern = target(8, "Fern")
        val third = checkNotNull(Mentions.pick(second.text + "@fe", second.text.length + 3, second.picked, otherFern))
        assertEquals(listOf(mint.raw(), otherFern.raw()), third.picked)
        assertEquals(listOf(otherFern.raw(), mint.raw()), Mentions.keep(third.text + " and @NotPicked", third.picked))
        assertNull(Mentions.pick("email x@fe", 10, emptyList(), fern))
        assertEquals(mint.target, MentionTarget.read(JsonObject(mint.raw() + ("kind" to JsonPrimitive(1)))))
        assertNull(MentionTarget.read(JsonObject(mint.raw() + ("kind" to JsonNull))))
    }

    @Test fun plantAndPropagationProduceOneEntryWithItsTargetsRetainRolesAndDisambiguateRetries() {
        val batch = row("propagations", 8, """"nickname":"Seedling"""")
        val picked = listOf(mint.raw(), fern.raw(), missing)
        val words = "With @Fern and @Mint"
        for (role in listOf(CollectionRole.Helper, CollectionRole.Editor)) {
            val plant = PlantLogWrites(c, role).addNote(listOf(id(8)), words, picked = picked)
            val cutting = listOf(PotUpWrites(c, role).addNote(batch, words, picked = picked))
            for (writes in listOf(plant, cutting)) {
                val row = (writes.single() as RecordWrite.New).record
                assertEquals(listOf(fern.raw(), mint.raw()), Mentions.stored(row.data))
                assertTrue(isNoteSaved(row, writes, emptyList(), day, c))
                val changed = RawRecord.read(space, "timeline", JsonObject(row.data +
                    ("mentions" to JsonArray(listOf(target(5,"Fern").raw(), mint.raw())))).toString())
                assertFalse(isNoteSaved(changed, writes, emptyList(), day, c))
            }
        }
        assertFailsWith<IllegalArgumentException> { PlantLogWrites(c, CollectionRole.Viewer).addNote(listOf(id(8)), words, picked = picked) }
        assertFailsWith<IllegalArgumentException> { PotUpWrites(c, CollectionRole.Viewer).addNote(batch, words, picked = picked) }
    }

    @Test fun editingPreservesAbsentTargetsAndNewNestedFieldsButAConcurrentRetargetAsks() {
        val words = "Both @Away and @Fern"
        val was = listOf(missing, fern.raw())
        val newestMissing = JsonObject(missing + ("Next" to JsonPrimitive(true)))
        fun stored(links: List<JsonObject>) = row("timeline", 9, """"subjectType":"Plant","subjectId":"${id(8)}",
            "kind":"Note","occurredAt":"$now","text":"$words","future":42,"mentions":${JsonArray(links)}""")
        fun correct(row: RawRecord) = NoteCorrections(c, CollectionRole.Editor, false).correct(SubjectType.Plant, id(8), row, null,
            "$words plus @Mint", day, null, MeasureDraft(), NoteShown(text = words, mentions = was), emptyList(), emptyList(),
            EditAnswers(), was + mint.raw())!!
        val newer = stored(listOf(newestMissing, fern.raw()))
        val write = correct(newer).single() as RecordWrite.Edit
        val after = newer.edit(write.edits)
        assertEquals(listOf(newestMissing, fern.raw(), mint.raw()), Mentions.stored(after.data))
        assertEquals(42, after.data.getValue("future").jsonPrimitive.int)
        assertFailsWith<AskFirst> { correct(stored(listOf(newestMissing, target(4, "Fern").raw()))) }
    }

    @Test fun profileLinksOnlyLiveTargetsAndReturnsActualSourcesNewestFirstEvenWhenTargetsWereRenamed() = runTest {
        val both = listOf(fern.raw(), mint.raw(), missing)
        val plants = mutableListOf(row("plants", 1, """"nickname":"Renamed Fern""""), row("plants", 8, """"nickname":"Source""""),
            row("plants", 7, """"deletedAt":"$now""""), row("propagations", 2, """"nickname":"Mint""""),
            row("propagations", 7, """"nickname":"Live twin""""),
            row("pots", 5, """"name":"Bowl""""), row("pestCases", 6, """"pest":"Thrips""""))
        fun note(n: Int, source: Int, kind: String, text: String, date: Int, extra: String = "") = row("timeline", n,
            """"SubjectType":"$kind","SubjectId":"${id(source)}","OccurredAt":"2026-12-${date.toString().padStart(2,'0')}T12:00:00Z",
            "Text":"$text","Mentions":${JsonArray(both)}$extra""")
        val records = plants + listOf(note(20, 8, "Plant", "@Fern and @Mint", 3), note(21, 2, "Propagation", "@Fern next door", 5),
            note(22, 1, "Plant", "@Fern self", 6), note(23, 8, "Plant", "@Fernando", 4), note(24, 7, "Plant","@Fern", 9),
            note(25, 99, "Plant", "@Fern", 8), note(26, 8, "Plant", "@Fern", 9, ""","DELETEDAT":"$now""""),
            row("pestTreatments", 27, """"caseId":"${id(6)}","occurredOn":"2026-12-04","notes":"On @Fern",
                "mentions":${JsonArray(listOf(fern.raw()))}"""))
        val store = object : RecordStore by TodayStore(JsonObject(emptyMap())) {
            override suspend fun find(key: RecordKey) = records.singleOrNull { it.key == key }
            override suspend fun list(space: RecordSpace, kind: String) = records.filter { it.key.space == space && it.key.kind == kind }
            override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
                list(space, kind).filter { it.key.id in ids }
        }
        val reader = MentionReader(store, space, TimeZone.UTC, "en") { "Pot" }
        assertEquals(setOf("Source","Mint","Bowl","Live twin"), reader.choices(id(1)).map { it.name }.toSet())
        val twin = target(7, "Live twin", SubjectType.Propagation)
        // The dead plant is neither a live link nor a backlink source just because a cutting has its id.
        val page = reader.profile(id(1), both + target(7, "Deleted").raw() + twin.raw())
        assertEquals(setOf(fern.target, mint.target, twin.target), page.live)
        assertEquals(listOf(id(2), id(6), id(8)), page.notes.map { it.sourceId })
        assertEquals(listOf("@Fern next door", "On @Fern", "@Fern and @Mint"), page.notes.map { it.snippet })
        assertEquals(listOf(id(8)), reader.profile(id(2), emptyList()).notes.map { it.sourceId })
    }
}
