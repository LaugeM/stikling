package app.stikling.plantform

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.core.plantform.PlantFormProblem
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import app.stikling.today.TodayRecords.record
import java.io.IOException
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** The form for a plant against the in-memory store, with no Android. Today is Thursday 17 December 2026. */
class PlantFormSessionTest {
    private val store = MemoryRecordStore()
    private val clock = object : Clock {
        override fun now(): Instant = TodayRecords.now
    }
    private val units = PlantFormUnits()
    private var made = 0
    private var told = 0
    private var current = true
    private val helper = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Helper)
    private val editor = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Editor)

    private val old = PlantFormSubject(id(1), isNew = false)
    private val new = PlantFormSubject(id(2), isNew = true)

    private suspend fun form(subject: PlantFormSubject = old, over: RecordStore = store, active: ActiveRecords = ActiveRecords()) = PlantFormSession(
        over, clock, TimeZone.UTC, "en", subject, active, isCurrent = { current }, saved = { told++ }, potName = { "a pot" },
        newId = { id(9000 + ++made) },
    ).also { it.load() }

    private suspend fun rows(kind: String, space: RecordSpace = MainSpaces.collection) = store.list(space, kind).map { it.data }
    private suspend fun plant(number: Int = 1) = rows("plants").single { it.text("id") == id(number) }
    private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull
    private suspend fun pending() = store.pending(MainSpaces.collection, setOf("plants", "places", "sellers", "timeline"), 100, null)
        .mapNotNull { it.record?.key?.kind }

    @Test
    fun aNewPlantIsSavedWithWhatWasTypedAndWaitsForTheSync() = runBlocking {
        val form = form(new)
        val draft = form.state.start!!.write("genus", "monstera ").write("species", "deliciosa").write("notes", " By the window ")
            .pickOrigin("Gift", TodayRecords.today, false, 14).typeRoom("Kitchen").copy(seller = "A market")
            .number("count", "2", units)

        form.save(draft)

        assertTrue(form.state.saved)
        val plant = plant(2)
        assertEquals("deliciosa", plant.text("species"))
        assertEquals("By the window", plant.text("notes"))
        assertEquals("Gift", plant.text("origin"))
        assertEquals("2", plant.text("count"))
        assertEquals(day(0).toString(), plant.text("acquiredOn"))
        assertEquals(rows("places").single().text("id"), plant.text("placeId"))
        assertEquals("Kitchen", rows("places").single().text("name"))
        assertTrue(pending().containsAll(listOf("plants", "places")))
        assertEquals(1, told)
    }

    @Test
    fun anEditWritesOnlyWhatWasChangedAndKeepsTheRest() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","genus":"Nephrolepis","waterAt":3,"tags":["North"],
            "ownFields":{"${id(70)}":"kept"},"future":{"kept":true},"createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z"}""")
        val before = plant()
        val form = form()

        form.save(form.state.start!!.write("nickname", "Fred"))

        val after = plant()
        assertEquals("Fred", after.text("nickname"))
        assertEquals(TodayRecords.now, Instant.parse(after.text("updatedAt")!!))
        val touched = setOf("nickname", "updatedAt")
        assertEquals(JsonObject(before - touched), JsonObject(after - touched))
        assertEquals(1, told)
    }

    @Test
    fun aSyncWhileTheFormIsOpenIsNotWrittenBackOver() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","notes":"Old","light":"Low","tags":["North","Old"]}""")
        val form = form()
        val typed = form.state.start!!.write("nickname", "Fred").toggle("tags", "Mine").toggle("tags", "Old")
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","notes":"From elsewhere","light":"DirectSun","tags":["North","Old","Theirs"],"lastSeen":"new"}""")

        form.load()
        // What is typed is the screen's, and the form it is held against is still the one that was opened
        assertEquals("Old", form.state.start!!.text("notes"))
        form.save(typed)

        val after = plant()
        assertEquals("Fred", after.text("nickname"))
        assertEquals("From elsewhere", after.text("notes"))
        assertEquals("DirectSun", after.text("light"))
        assertEquals("new", after.text("lastSeen"))
        assertEquals(listOf("North", "Theirs", "Mine"), after.getValue("tags").jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun whatIsWrongIsSaidAndNothingIsSavedUntilItIsPutRight() = runBlocking {
        val form = form(new)
        val draft = form.state.start!!.number("count", "many", units).typeRoom("Kitchen")

        form.save(draft)

        assertEquals(setOf("count" to PlantFormProblem.NotANumber, "genus" to PlantFormProblem.NameNeeded),
            form.state.errors.map { it.field to it.problem }.toSet())
        assertEquals(draft, form.state.refused)
        assertFalse(form.state.saved || form.state.busy)
        assertTrue(rows("plants").isEmpty() && rows("places").isEmpty())
        assertEquals(0, told)

        form.save(draft.write("nickname", "Fern").number("count", "3", units))
        assertTrue(form.state.saved)
        assertTrue(form.state.errors.isEmpty())
        assertEquals("3", plant(2).text("count"))
    }

    @Test
    fun aHelperSavesNothing() = runBlocking {
        store.saveLocal(listOf(record("plants", """{"id":"${id(1)}","nickname":"Fern"}""", helper.space)))
        val form = form(active = helper)

        form.save(form.state.start!!.write("nickname", "Fred"))

        assertEquals(PlantFormTrouble.NotAllowed, form.state.trouble)
        assertFalse(form.state.saved)
        assertEquals("Fern", rows("plants", helper.space).single().text("nickname"))
        assertEquals(0, told)
    }

    @Test
    fun anEditorsPlantIsSavedInTheSharedCollectionWithWhoMadeIt() = runBlocking {
        val form = form(new, active = editor)
        form.save(form.state.start!!.write("nickname", "Fern"))

        assertTrue(rows("plants").isEmpty())
        assertEquals("Fern", rows("plants", editor.space).single().text("nickname"))
        assertEquals(id(98), rows("timeline", editor.space).first().text("createdBy"))
    }

    @Test
    fun aDoubleTapSavesOnePlant() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val slow = object : RecordStore by store {
            override suspend fun <T> withPullLock(block: suspend () -> T): T {
                gate.await()
                return store.withPullLock(block)
            }
        }
        val form = form(new, slow)
        val draft = form.state.start!!.write("nickname", "Fern").typeRoom("Kitchen")

        val first = async { form.save(draft) }
        while (!form.state.busy) yield()
        form.save(draft)
        assertTrue(form.state.busy)
        gate.complete(Unit)
        first.await()
        form.save(draft)

        assertEquals(1, rows("plants").size)
        assertEquals(1, rows("places").size)
        assertEquals(1, told)
    }

    @Test
    fun theSameFormAfterTheAppWasStoppedDoesNotMakeAnotherPlant() = runBlocking {
        val draft = form(new).let { form -> form.state.start!!.write("nickname", "Fern").also { form.save(it) } }
        val timeline = rows("timeline").size
        val again = form(new)

        again.save(Json.decodeFromString<PlantFormDraft>(Json.encodeToString(draft)))

        assertTrue(again.state.saved)
        assertEquals(1, rows("plants").size)
        assertEquals(timeline, rows("timeline").size)
        assertEquals(1, told)
    }

    @Test
    fun aNewFormThatIsReadWhenItsPlantIsStoredIsAnEditOfIt() = runBlocking {
        val open = form(new)
        val sent = open.state.start!!.write("nickname", "Fern")
        form(new).save(sent)

        // Both the form that comes back and one that was read just before the plant was stored
        open.load()
        for (form in listOf(form(new), open)) {
            val start = form.state.start!!
            assertFalse(start.isNew)
            assertEquals("Fern", start.text("nickname"))
        }
        val again = form(new)
        again.save(sent.write("notes", "Typed later").continued(again.state.start!!, sent))

        assertTrue(again.state.saved)
        assertEquals("Typed later", plant(2).text("notes"))
        assertEquals("Fern", plant(2).text("nickname"))
    }

    @Test
    fun aNewFormWhosePlantWasDeletedByASyncSaysSoAndDoesNotBringItBack() = runBlocking {
        val sent = form(new).state.start!!.write("nickname", "Fern")
        store.put("plants", """{"id":"${id(2)}","nickname":"Fern","deletedAt":"2026-12-17T10:00:00Z"}""")
        val form = form(new)

        assertEquals(PlantFormPhase.Gone, form.state.phase)
        assertEquals(PlantFormTrouble.Gone, form.state.trouble)
        form.save(sent)

        assertFalse(form.state.saved)
        assertEquals(PlantFormTrouble.Gone, form.state.trouble)
        assertNotNull(plant(2).text("deletedAt"))
    }

    @Test
    fun aSaveNeverLandsAfterAChangeOfCollection() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val form = form()
        current = false

        form.save(form.state.start!!.write("nickname", "Fred"))

        assertEquals(PlantFormTrouble.NotSaved, form.state.trouble)
        assertEquals("Fern", plant().text("nickname"))
        assertEquals(0, told)
    }

    @Test
    fun aDatabaseErrorSavesNothingAndTheNextTryWorks() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        var broken = false
        val bad = object : RecordStore by store {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> =
                if (broken) throw IOException("made up") else store.list(space, kind)
            override suspend fun saveLocal(records: List<RawRecord>) = if (broken) throw IOException("made up") else store.saveLocal(records)
        }
        val form = form(over = bad)
        val draft = form.state.start!!.write("nickname", "Fred")
        broken = true

        form.save(draft)
        assertEquals(PlantFormTrouble.NotSaved, form.state.trouble)
        assertEquals(1, form.state.tries)
        form.load()
        assertEquals(PlantFormPhase.Ready, form.state.phase)
        assertEquals("Fern", plant().text("nickname"))

        broken = false
        form.save(draft)
        assertTrue(form.state.saved)
        assertNull(form.state.trouble)
        assertEquals("Fred", plant().text("nickname"))
    }

    @Test
    fun aFormThatCantBeReadSaysSoAndCanBeTriedAgain() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        var broken = true
        val bad = object : RecordStore by store {
            override suspend fun list(space: RecordSpace, kind: String) = if (broken) throw IOException("made up") else store.list(space, kind)
        }
        val form = form(over = bad)
        assertEquals(PlantFormPhase.Failed, form.state.phase)
        broken = false
        form.load()
        assertEquals(PlantFormPhase.Ready, form.state.phase)
        assertEquals("Fern", form.state.start!!.text("nickname"))
    }

    @Test
    fun aPlantThatCantBeReadIsAnErrorAndStaysAsItIs() = runBlocking {
        val stored = """{"id":"${id(1)}","nickname":"Fern","light":["Not a light"]}"""
        store.put("plants", stored)

        val form = form()

        assertEquals(PlantFormPhase.Failed, form.state.phase)
        assertNull(form.state.start)
        assertEquals(record("plants", stored).data, plant())
    }

    @Test
    fun aDeletedPlantIsNotSavedWithoutAsking() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val form = form()
        val draft = form.state.start!!.write("nickname", "Fred")
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","deletedAt":"2026-12-17T10:00:00Z"}""")

        form.save(draft)

        assertEquals(EditQuestion.Deleted, form.state.question)
        assertEquals("Fern", plant().text("nickname"))
        assertEquals(PlantFormPhase.Gone, form().state.phase)
    }

    @Test
    fun aYoungPlantStartsWithItsParentsNameAndPlace() = runBlocking {
        store.put("places", """{"id":"${id(5)}","name":"Kitchen"}""")
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","genus":"Nephrolepis","species":"exaltata","placeId":"${id(5)}"}""")
        val form = form(new.copy(parentId = id(1)))

        form.save(form.state.start!!)

        val young = plant(2)
        assertEquals("exaltata", young.text("species"))
        assertEquals(id(1), young.text("parentPlantId"))
        assertEquals(id(5), young.text("placeId"))
        assertEquals("Propagated", young.text("origin"))
        assertNull(young.text("nickname"))
    }

    /** The plant as the form opened it, and as somewhere else made it after that. */
    private suspend fun openedAndChanged(fields: String, newer: String): PlantFormSession {
        store.put("plants", """{"id":"${id(1)}",$fields}""")
        return form().also { store.put("plants", """{"id":"${id(1)}",$newer}""") }
    }

    private fun PlantFormSession.asked() = (state.question as EditQuestion.Newer).conflicts.map { it.unit.name }

    @Test
    fun aFieldChangedHereAndElsewhereIsAskedAbout() = runBlocking {
        val form = openedAndChanged(""""nickname":"Fern","notes":"Old"""", """"nickname":"Theirs","notes":"New"""")
        val typed = form.state.start!!.write("nickname", "Mine")

        form.save(typed)

        assertFalse(form.state.saved)
        assertEquals(listOf("nickname"), form.asked())
        assertEquals("Theirs", plant().text("nickname"))
        assertEquals(0, told)

        val conflict = (form.state.question as EditQuestion.Newer).conflicts.single()
        form.save(typed, EditAnswers().pick(conflict, EditChoice.Mine))

        assertTrue(form.state.saved)
        assertEquals("Mine" to "New", plant().text("nickname") to plant().text("notes"))
    }

    @Test
    fun theNewerOneCanBeKept() = runBlocking {
        val form = openedAndChanged(""""nickname":"Fern"""", """"nickname":"Theirs"""")
        val typed = form.state.start!!.write("nickname", "Mine").write("notes", "Typed")

        form.save(typed)
        val conflict = (form.state.question as EditQuestion.Newer).conflicts.single()
        form.save(typed, EditAnswers().pick(conflict, EditChoice.Newer))

        assertTrue(form.state.saved)
        assertEquals("Theirs" to "Typed", plant().text("nickname") to plant().text("notes"))
    }

    @Test
    fun theNameIsChosenAsOne() = runBlocking {
        val form = openedAndChanged(""""genus":"Hoya","species":"carnosa"""", """"genus":"Hoya","species":"kerrii"""")

        form.save(form.state.start!!.write("genus", "Monstera"))

        assertEquals(listOf("genus+species+cultivar+nameQualifier+nameNote"), form.asked())
        assertEquals("Hoya" to "kerrii", plant().text("genus") to plant().text("species"))
    }

    @Test
    fun aRoomPickedHereAndElsewhereIsAskedAbout() = runBlocking {
        for (n in 5..7) store.put("places", """{"id":"${id(n)}","name":"Room $n"}""")
        val form = openedAndChanged(""""nickname":"Fern","placeId":"${id(5)}"""", """"nickname":"Fern","placeId":"${id(6)}"""")

        form.save(form.state.start!!.pickPlace(id(7)))

        assertEquals(listOf("placeId+newRoom+newSpot"), form.asked())
        assertEquals(id(6), plant().text("placeId"))
    }

    @Test
    fun aRoomThatWasMergedElsewhereIsNotAChange() = runBlocking {
        for (n in 5..7) store.put("places", """{"id":"${id(n)}","name":"Room $n"}""")
        val form = openedAndChanged(""""nickname":"Fern","placeId":"${id(5)}"""", """"nickname":"Fern","placeId":"${id(6)}"""")
        store.put("places", """{"id":"${id(5)}","name":"Room 5","mergedIntoId":"${id(6)}","deletedAt":"2026-12-17T07:00:00Z"}""")

        form.save(form.state.start!!.pickPlace(id(7)))

        assertTrue(form.state.saved)
        assertEquals(id(7), plant().text("placeId"))
    }

    @Test
    fun eachOwnFieldIsAskedAboutByItself() = runBlocking {
        for (n in 70..71) store.put("ownFields", """{"id":"${id(n)}","name":"Field $n","kind":"Text"}""")
        val form = openedAndChanged(""""nickname":"Fern","ownFields":{"${id(70)}":"A","${id(71)}":"B"}""",
            """"nickname":"Fern","ownFields":{"${id(70)}":"Theirs","${id(71)}":"Also theirs"}""")

        form.save(form.state.start!!.ownField(id(70), "Mine"))

        assertEquals(listOf("ownFields/${id(70)}"), form.asked())
        assertEquals("Theirs", plant().getValue("ownFields").jsonObject.text(id(70)))
    }

    @Test
    fun aNewerPotThatDoesNotFitWithTheOnePickedHereIsAskedAbout() = runBlocking {
        for (n in 40..41) store.put("pots", """{"id":"${id(n)}","name":"Pot $n","group":"Inner"}""")
        val form = openedAndChanged(""""nickname":"Fern"""", """"nickname":"Fern","outerPotId":"${id(40)}"""")

        form.save(form.state.start!!.pick("innerPotId", id(40)))

        assertFalse(form.state.saved)
        assertEquals(listOf("outerPotId+waterInOuterPot+outerPotWatering+reservoirFillCm"), form.asked())
        assertFalse((form.state.question as EditQuestion.Newer).conflicts.single().wasTyped)
        assertNull(plant().text("innerPotId"))
    }

    @Test
    fun aPlantDeletedWhileItsFormWasOpenComesBackOnlyWhenAsked() = runBlocking {
        val form = openedAndChanged(""""nickname":"Fern","genus":"Nephrolepis","future":{"kept":true}""",
            """"updatedAt":"2026-12-17T07:00:00Z","deletedAt":"2026-12-17T07:00:00Z"""")
        val typed = form.state.start!!.write("nickname", "Fred")

        form.save(typed)

        assertFalse(form.state.saved)
        assertEquals(EditQuestion.Deleted, form.state.question)
        assertNotNull(plant().text("deletedAt"))

        form.save(typed, EditAnswers(bringBack = true))

        assertTrue(form.state.saved)
        assertNull(plant().text("deletedAt"))
        assertEquals("Fred" to "Nephrolepis", plant().text("nickname") to plant().text("genus"))
        assertNotNull(plant()["future"])
    }

    @Test
    fun aNewPlantThatWasSavedAndChangedElsewhereIsNotWrittenOver() = runBlocking {
        val sent = form(new).state.start!!.write("nickname", "Fern")
        form(new).save(sent)
        val changed = plant(2) + mapOf("nickname" to JsonPrimitive("Theirs"), "updatedAt" to JsonPrimitive("2026-12-18T10:00:00Z"))
        store.put("plants", JsonObject(changed).toString())

        // The form never heard that the first save went through
        val again = form(new)
        again.save(sent)

        assertFalse(again.state.saved)
        assertEquals(listOf("nickname"), again.asked())
        assertEquals("Theirs", plant(2).text("nickname"))
    }
}
