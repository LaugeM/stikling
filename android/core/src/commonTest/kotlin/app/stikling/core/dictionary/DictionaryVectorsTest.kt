package app.stikling.core.dictionary

import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.goldenVectors
import app.stikling.core.model.Place
import app.stikling.core.model.RecordReader
import app.stikling.core.names.EverydayNameBook
import app.stikling.core.names.EverydayNames
import app.stikling.core.names.NoteLevel
import app.stikling.core.names.PlantDictionary
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.core.wishes.WishFallbacks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class DictionaryVectorsTest {
    private class Case(val name: String, val input: JsonObject, val expected: JsonElement)

    private fun cases(file: String) = wireJson.parseToJsonElement(goldenVectors(file)).jsonObject.getValue("cases").jsonArray.map {
        val case = it.jsonObject
        Case(case.text("name")!!, case.getValue("input").jsonObject, case["expected"] ?: JsonNull)
    }

    private fun JsonObject.text(key: String) = this[key]?.jsonPrimitive?.contentOrNull
    private fun JsonObject.int(key: String) = getValue(key).jsonPrimitive.int
    private fun JsonObject.objects(key: String) = this[key]?.jsonArray.orEmpty().map { it.jsonObject }
    private fun JsonObject.texts(key: String) = this[key]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }
    private fun JsonElement?.objectOrNull() = this as? JsonObject

    private fun group(o: JsonObject) = GroupSummary(DictionaryGroup.valueOf(o.text("group")!!), o.int("genera"), o.int("species"))
    private fun family(o: JsonObject) = FamilySummary(o.text("name")!!, DictionaryGroup.valueOf(o.text("group")!!), o.int("genera"), o.int("species"))
    private fun genus(o: JsonObject) = GenusSummary(o.text("name")!!, o.text("family"), o.int("species"), o.int("cultivars"), o.text("everyday"))
    private fun cultivars(o: JsonObject) = o.objects("cultivars").map { CultivarSummary(it.text("name")!!, it.text("species"), it.text("everyday")) }
    private fun genusEntry(o: JsonObject) = GenusEntry(o.text("name")!!, o.text("family"), DictionaryGroup.valueOf(o.text("group")!!), o.text("now"),
        o.text("everyday"), o.objects("species").map { SpeciesSummary(it.text("name")!!, it.text("everyday")) }, cultivars(o),
        o.objects("oldNames").map { OldName(it.text("old")!!, it.text("nowGenus")!!, it.text("nowSpecies")!!) })
    private fun speciesEntry(o: JsonObject) = SpeciesEntry(o.text("genus")!!, o.text("name")!!, o.text("family"),
        DictionaryGroup.valueOf(o.text("group")!!), o.text("everyday"), cultivars(o), o.texts("oldNames"))
    private fun cultivarEntry(o: JsonObject) = CultivarEntry(o.text("genus")!!, o.text("name")!!, o.text("species"), o.text("family"),
        DictionaryGroup.valueOf(o.text("group")!!), o.text("everyday"))

    @Test
    fun namesAreLaidOutTheSame() {
        for (case in cases("dictionary-pages")) {
            val input = case.input
            val expected = case.expected.jsonObject
            val everyday = EverydayNameBook(input.objects("everyday").map { EverydayNames.read(it.toString()) }, input.text("language")!!)
            val browser = DictionaryBrowser(PlantDictionary.read(input.getValue("names").toString()), everyday)
            assertEquals(expected.objects("groups").map(::group), browser.groups)
            assertEquals(expected.objects("families").map(::family), browser.families)
            assertEquals(expected.getValue("inGroup").jsonArray.map { of -> of.jsonArray.map { genus(it.jsonObject) } },
                browser.groups.map { browser.generaIn(it.group) })
            assertEquals(expected.getValue("inFamily").jsonArray.map { of -> of.jsonArray.map { genus(it.jsonObject) } },
                input.texts("families").map(browser::generaInFamily))
            for ((name, wanted) in input.texts("genera").zip(expected.getValue("genera").jsonArray))
                assertEquals(wanted.objectOrNull()?.let(::genusEntry), browser.genus(name), "${case.name} $name")
            for ((of, wanted) in input.objects("species").zip(expected.getValue("species").jsonArray)) {
                val entry = wanted.objectOrNull()?.let(::speciesEntry)
                assertEquals(entry, browser.species(of.text("genus")!!, of.text("species")!!), "$of")
                assertEquals(entry?.let { DictionaryPage.Species(it.genus, it.name) }, browser.speciesPage(of.text("genus")!!, of.text("species")!!), "$of")
            }
            for ((of, wanted) in input.objects("cultivars").zip(expected.getValue("cultivars").jsonArray))
                assertEquals(wanted.objectOrNull()?.let(::cultivarEntry), browser.cultivar(of.text("genus")!!, of.text("name")!!, of.text("species")), "$of")
            assertEquals(expected.texts("groupOf"), input.objects("groups").map { DictionaryGroups.of(it.text("genus")!!, it.text("family")).name })
        }
    }

    @Test
    fun areasAreTheSame() {
        for (case in cases("dictionary-regions")) assertEquals(
            case.expected.jsonArray.map { it.jsonPrimitive.content },
            RegionBook.read(case.input.getValue("data").toString()).genus(case.input.text("genus")!!).of(case.input.text("species")!!), case.name,
        )
    }

    @Test
    fun whatIsYoursIsTheSame() {
        for (case in cases("dictionary-yours")) {
            val input = case.input
            val expected = case.expected.jsonObject
            val own = OwnNames.read(input.objects("plants"), input.objects("propagations"), input.objects("wishes"),
                PlantDictionary.read(input.getValue("names").toString()), "en", WishFallbacks("", ""))
            val asked = input.objects("asked")
            for ((of, wanted) in asked.zip(expected.objects("yours"))) {
                val yours = own.yours(of.text("genus")!!, of.text("species"), of.text("cultivar"))
                fun ids(items: List<OwnItem>) = items.map { it.id }
                assertEquals(wanted.texts("plants"), ids(yours.plants), "plants $of")
                assertEquals(wanted.texts("propagations"), ids(yours.propagations), "propagations $of")
                assertEquals(wanted.texts("wishes"), ids(yours.wishes), "wishes $of")
                assertEquals(wanted.texts("had"), ids(yours.had), "had $of")
                assertEquals(wanted.texts("past"), ids(yours.past), "past $of")
                assertEquals(wanted.getValue("getAgain").jsonArray.map { it.jsonPrimitive.int }, yours.getAgain.run { listOf(yes, maybe, no) }, "$of")
                assertEquals(wanted.getValue("hasAnything").jsonPrimitive.boolean, yours.hasAnything)
                assertEquals(wanted.objects("results").map { row ->
                    listOf(row.text("medium"), row.int("batches"), row.int("succeeded"), row.int("failed"), row.int("growing"),
                        row.getValue("days").jsonArray.map { it.jsonPrimitive.int })
                }, yours.results.map { listOf(it.medium?.name, it.row.batches, it.row.succeeded, it.row.failed, it.row.growing, it.row.days) }, "$of")
            }
            assertEquals(expected.getValue("genera").jsonArray.map { it.jsonPrimitive.int }, asked.map { own.count(it.text("genus")!!) })
            assertEquals(expected.getValue("species").jsonArray.map { it.jsonPrimitive.int },
                asked.map { own.count(it.text("genus")!!, it.text("species").orEmpty()) })
        }
    }

    @Test
    fun theCollectionIsSummedUpTheSame() {
        for (case in cases("collection-summary")) {
            val input = case.input
            val expected = case.expected.jsonObject
            val today = LocalDate.parse(input.text("today")!!)
            val places = input.objects("places").mapNotNull { RecordReader(TimeZone.UTC).decode<Place>(it, keepMerges = true) }
            val summary = CollectionSummary.read(input.objects("plants"), input.objects("propagations"), places, today, TimeZone.UTC, input.text("language")!!)
            fun rows(key: String) = expected.objects(key).map { CountRow(it.text("name"), it.text("id"), it.int("count")) }
            assertEquals(expected.int("plants"), summary.plants, case.name)
            assertEquals(expected.int("species"), summary.species, case.name)
            assertEquals(expected.int("genera"), summary.genera, case.name)
            assertEquals(rows("byGenus"), summary.byGenus, case.name)
            assertEquals(rows("byRoom"), summary.byRoom, case.name)
            assertEquals(expected.int("rootingNow"), summary.rootingNow, case.name)
            assertEquals(expected.int("rootedThisYear"), summary.rootedThisYear, case.name)
            assertEquals(expected.getValue("anyPropagations").jsonPrimitive.boolean, summary.anyPropagations, case.name)
            val longest = expected["longest"].objectOrNull()
            assertEquals(longest?.let { listOf(it.text("id"), it.text("since"), it.text("yearOnly"), it.text("monthOnly")) },
                summary.longest?.let { listOf(it.plantId, it.since.toString(), it.yearOnly.toString(), it.monthOnly.toString()) }, case.name)
            if (longest != null) {
                val months = summary.longest!!.months(today)
                val told = Regex("""\d+""").find(longest.text("text")!!.substringAfterLast(", "))?.value
                assertEquals(if (months >= 12) "${months / 12}" else if (months >= 1) "$months" else null, told, case.name)
            }
        }
    }

    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val context = WriteContext(space, Instant.parse("2026-11-01T12:00:00Z"), TimeZone.UTC, null) { error("A note has a fixed id.") }

    private fun after(stored: RawRecord?, writes: List<RecordWrite>) = when (val write = writes.singleOrNull()) {
        null -> stored
        is RecordWrite.New -> write.record
        is RecordWrite.Edit -> stored!!.editToSave(write.edits)
    }

    @Test
    fun aNoteIsSavedOrAskedAboutTheSame() {
        val dictionary = PlantDictionary.read("""{"genera":[{"name":"Scindapsus","synonyms":{"aureus":"Epipremnum aureum"}}]}""")
        for (case in cases("name-note-edits")) {
            val input = case.input
            val expected = case.expected.jsonObject
            fun row(key: String) = input[key].objectOrNull()?.let { note ->
                RawRecord.read(space, "nameNotes", JsonObject(note + ("future" to JsonPrimitive("kept"))).toString())
            }
            val name = NoteName.of(dictionary, NoteLevel.Species, input.text("genus"), input.text("species"), null)!!
            val stored = row("stored")
            val opened = OpenedNote.of(name, row("before"))
            var question: EditQuestion? = null
            fun save(answers: EditAnswers): List<RecordWrite>? = try {
                NameNotes.save(stored, opened, input.text("typed")!!, answers, context, CollectionRole.Editor)
            } catch (ask: AskFirst) {
                question = ask.question
                null
            }
            var writes = save(EditAnswers())
            val asked = question
            assertEquals(expected.text("asked"), when (asked) {
                is EditQuestion.Newer -> "Newer"
                EditQuestion.Deleted -> "Deleted"
                is EditQuestion.Merged -> error("Notes are not merged.")
                null -> null
            }, case.name)
            var answers = EditAnswers()
            for (answer in listOfNotNull(input.text("answer"), input.text("second"))) {
                answers = if (answer == "BringBack") answers.copy(bringBack = true)
                    else answers.pick((question as EditQuestion.Newer).conflicts.single(), EditChoice.valueOf(answer))
                writes = save(answers)
            }
            assertEquals(expected.getValue("saved").jsonPrimitive.boolean, writes != null, case.name)
            val note = after(stored, writes.orEmpty())?.data
            val wanted = expected["note"].objectOrNull()
            assertEquals(wanted?.let { listOf(it.text("id"), it.text("level"), it.text("key"), it.text("text"), it.text("removed")) },
                note?.let { listOf(it.text("id"), it.text("level"), it.text("key"), it.text("text"), (it.text("deletedAt") != null).toString()) }, case.name)
            if (note != null && input["before"] is JsonObject) assertEquals("kept", note.text("future"), case.name)
        }
    }

    @Test
    fun aNoteSyncLeftEmptyComesBackWhole() {
        val row = """{"id":"%s","level":"Genus","key":"hoya","text":"Old","future":{"a":1},"createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z","deletedAt":null}"""
        val name = NoteName(NoteLevel.Genus, "hoya")
        val opened = OpenedNote.of(name, RawRecord.read(space, "nameNotes", row.replace("%s", name.id)))
        val stripped = RawRecord.read(space, "nameNotes",
            """{"id":"${name.id}","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-02-01T00:00:00Z","deletedAt":"2026-02-01T00:00:00Z"}""")
        assertFailsWith<AskFirst> { NameNotes.save(stripped, opened, "New", EditAnswers(), context, CollectionRole.Editor) }
        val back = after(stripped, NameNotes.save(stripped, opened, "New", EditAnswers(bringBack = true), context, CollectionRole.Editor))!!.data
        assertEquals("New", back.text("text"))
        assertEquals("hoya", back.text("key"))
        assertNull(back.text("deletedAt"))
        assertEquals(1, back.getValue("future").jsonObject.int("a"))
    }

    @Test
    fun savingANoteDeletedToSyncAsksBeforeBringingItBack() {
        val name = NoteName(NoteLevel.Genus, "hoya")
        val kept = """"id":"${name.id}","level":"Genus","key":"hoya","text":"old","future":"keep","createdAt":"2026-01-01T00:00:00Z""""
        val live = RawRecord.read(space, "nameNotes", """{$kept,"updatedAt":"2026-03-01T00:00:00Z","deletedAt":null}""")
        val gone = RawRecord.read(space, "nameNotes",
            """{$kept,"updatedAt":"2026-11-01T12:00:10Z","deletedAt":"2026-11-01T12:00:10Z","DeletedAt":null}""")
        val opened = OpenedNote.of(name, live)
        fun save(answers: EditAnswers) = NameNotes.save(gone, opened, "my note", answers, context, CollectionRole.Editor)
        assertEquals(EditQuestion.Deleted, assertFailsWith<AskFirst> { save(EditAnswers()) }.question)
        val back = after(gone, save(EditAnswers(bringBack = true)))!!.data
        assertNull(back.text("deletedAt"))
        assertNull(back.text("DeletedAt"))
        assertEquals("my note", back.text("text"))
        assertEquals("keep", back.text("future"))
        assertTrue(Instant.parse(back.text("updatedAt")!!) > Instant.parse("2026-11-01T12:00:10Z"))
    }

    @Test
    fun onlyAnEditorWritesNotes() {
        val opened = OpenedNote(NoteName(NoteLevel.Genus, "hoya"))
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer))
            assertFailsWith<IllegalArgumentException> { NameNotes.save(null, opened, "New", EditAnswers(), context, role) }
        assertFailsWith<IllegalArgumentException> { NameNotes.save(null, opened, "x".repeat(NameNotes.LONGEST + 1), EditAnswers(), context, CollectionRole.Editor) }
    }

    @Test
    fun aRecordThatCannotBeReadIsLeftOut() {
        val names = PlantDictionary.read("""{"genera":[{"name":"Hoya"}]}""")
        fun json(text: String) = wireJson.parseToJsonElement(text).jsonObject
        val id = "abcdef00-1234-4567-89ab-000000000001"
        val own = OwnNames.read(listOf(json("""{"id":"$id","genus":"Hoya","status":"Lent"}"""), json("""{"id":"nonsense","genus":"Hoya"}"""),
            json("""{"id":"$id","genus":"Hoya"}""")), listOf(json("""{"id":"$id","genus":"Hoya","stage":"Sprouting"}""")),
            listOf(json("""{"id":"$id","genus":"Hoya","gotOn":null}""")), names, "en", WishFallbacks("Unnamed", "Unknown"))
        val yours = own.yours("hoya")
        assertEquals(listOf(1, 1, 1, 0, 0), listOf(yours.plants, yours.propagations, yours.wishes, yours.had, yours.past).map { it.size })
        assertEquals(2, own.count("Hoya"))
        assertTrue(own.yours("Ficus").results.isEmpty())
    }

    @Test
    fun aPageHasAnIdItCanBeOpenedByAgain() {
        val pages = listOf(DictionaryPage.Index, DictionaryPage.Group(DictionaryGroup.PrayerPlants), DictionaryPage.Family("Araceae"),
            DictionaryPage.Genus("× Fatshedera"), DictionaryPage.Species("Hoya", "sp. 50%/A|B"), DictionaryPage.Cultivar("Hoya", "Rosita/%2F", null),
            DictionaryPage.Cultivar("Hoya", "Rosita", "carnosa"))
        for (page in pages) {
            assertTrue('|' !in page.id)
            assertEquals(page, DictionaryPage.of(page.id))
        }
        assertEquals(DictionaryPage.Index, DictionaryPage.of("nothing/like/this"))
        assertEquals(DictionaryPage.Index, DictionaryPage.of("group/Trees"))
    }

    @Test
    fun aNameOpensItsMostSpecificPage() {
        val names = PlantDictionary.read("""{"genera":[
            {"name":"Epipremnum","species":["aureum"],"cultivars":[{"name":"Neon","species":"aureum"}]},
            {"name":"Scindapsus","synonyms":{"aureus":"Epipremnum aureum"}}]}""")
        val browser = DictionaryBrowser(names, EverydayNameBook(emptyList(), "en"))
        assertEquals(DictionaryPage.Species("Epipremnum", "aureum"), browser.pageOf("scindapsus", "Aureus", null, "Lost"))
        assertEquals(DictionaryPage.Cultivar("Epipremnum", "Neon", "aureum"), browser.pageOf("scindapsus", "Aureus", null, "'neon'"))
        assertEquals(DictionaryPage.Genus("Scindapsus"), browser.pageOf("Scindapsus", "aureus", "Sp", null))
        assertNull(browser.pageOf("Lost", "aureum", null, null))
        assertNull(browser.pageOf(" ", "aureum", null, null))
    }
}
