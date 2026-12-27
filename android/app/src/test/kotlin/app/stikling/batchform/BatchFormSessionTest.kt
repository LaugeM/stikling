package app.stikling.batchform

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditQuestion
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.propagations.BatchFormDraft
import app.stikling.core.propagations.BatchFormProblem
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.plantform.PlantFormPhase
import app.stikling.plantform.PlantFormSubject
import app.stikling.plantform.PlantFormTrouble
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import app.stikling.today.TodayRecords.record
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** The form for a propagation against the in-memory store, with no Android. Today is Thursday 17 December 2026. */
class BatchFormSessionTest {
    private val store = MemoryRecordStore()
    private val clock = object : Clock {
        override fun now(): Instant = TodayRecords.now
    }
    private var made = 0
    private var told = 0
    private val helper = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Helper)
    private val old = PlantFormSubject(id(1), isNew = false)
    private val new = PlantFormSubject(id(2), isNew = true)

    private suspend fun form(subject: PlantFormSubject = old, active: ActiveRecords = ActiveRecords()) = BatchFormSession(
        store, clock, TimeZone.UTC, "en", subject, active, isCurrent = { true }, saved = { told++ }, potName = { "a pot" },
        newId = { id(9000 + ++made) },
    ).also { it.load() }

    private suspend fun rows(kind: String, space: RecordSpace = MainSpaces.collection) = store.list(space, kind).map { it.data }
    private suspend fun batch(number: Int = 1) = rows("propagations").single { it.text("id") == id(number) }
    private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull
    private val stored = """{"id":"${id(1)}","nickname":"Cuttings","type":"Cutting","medium":"Water","startedOn":"${day(-10)}","initialCount":3,"stage":"Started","future":{"kept":true}}"""

    @Test
    fun aNewOneFromAPlantTakesItsNamePlaceAndNumber() = runBlocking {
        store.put("places", """{"id":"${id(5)}","name":"Kitchen"}""")
        store.put("plants", """{"id":"${id(3)}","genus":"Hoya","species":"carnosa","placeId":"${id(5)}","collectionNumber":"117"}""")
        val form = form(new.copy(parentId = id(3)))

        form.save(form.state.start!!.edit { it.number("initialCount", "4", PlantFormUnits()) }.copy(container = "Jam jar"))

        assertTrue(form.state.saved)
        val batch = batch(2)
        assertEquals("carnosa", batch.text("species"))
        assertEquals(id(3), batch.text("parentPlantId"))
        assertEquals(id(5), batch.text("placeId"))
        assertEquals("117a", batch.text("collectionNumber"))
        assertEquals("4", batch.text("initialCount"))
        assertEquals(day(0).toString(), batch.text("startedOn"))
        assertEquals(rows("pots").single().text("id"), batch.text("containerPotId"))
        assertEquals(1, told)
    }

    @Test
    fun anEditKeepsWhatASyncBroughtMeanwhile() = runBlocking {
        store.put("propagations", stored)
        val form = form()
        val typed = form.state.start!!.edit { it.write("nickname", "Fred") }
        store.put("propagations", stored.replace("\"initialCount\":3", "\"initialCount\":5,\"notes\":\"From elsewhere\""))

        form.load()
        form.save(typed)

        val after = batch()
        assertEquals("Fred", after.text("nickname"))
        assertEquals("From elsewhere", after.text("notes"))
        assertEquals("5", after.text("initialCount"))
        assertNotNull(after["future"])
    }

    @Test
    fun whatIsWrongIsSaidAndNothingIsSaved() = runBlocking {
        val form = form(new)
        val draft = form.state.start!!.edit { it.typeRoom("Kitchen") }

        form.save(draft)

        assertEquals(listOf("genus" to BatchFormProblem.NameNeeded), form.state.errors.map { it.field to it.problem })
        assertTrue(rows("propagations").isEmpty() && rows("places").isEmpty())
        form.save(draft.edit { it.write("nickname", "Cuttings") })
        assertTrue(form.state.saved)
        assertEquals("Kitchen", rows("places").single().text("name"))
    }

    @Test
    fun theSameFormAfterTheAppWasStoppedGoesOnAsAnEdit() = runBlocking {
        val sent = form(new).state.start!!.edit { it.write("nickname", "Cuttings") }
        form(new).save(sent)
        val again = form(new)
        assertFalse(again.state.start!!.isNew)

        val kept = Json.decodeFromString<BatchFormDraft>(Json.encodeToString(sent)).edit { it.write("notes", "Typed later") }
        again.save(kept.continued(again.state.start!!, sent))

        assertTrue(again.state.saved)
        assertEquals("Cuttings", batch(2).text("nickname"))
        assertEquals("Typed later", batch(2).text("notes"))
    }

    @Test
    fun aHelperSavesNothing() = runBlocking {
        store.saveLocal(listOf(record("propagations", stored, helper.space)))
        val form = form(active = helper)

        form.save(form.state.start!!.edit { it.write("nickname", "Fred") })

        assertEquals(PlantFormTrouble.NotAllowed, form.state.trouble)
        assertEquals("Cuttings", rows("propagations", helper.space).single().text("nickname"))
    }

    @Test
    fun oneThatIsGoneSaysSo() = runBlocking {
        store.put("propagations", stored.replace("\"future\"", "\"deletedAt\":\"2026-12-17T10:00:00Z\",\"future\""))
        assertEquals(PlantFormPhase.Gone, form().state.phase)
    }

    @Test
    fun oneDeletedWhileItsFormWasOpenStaysDeleted() = runBlocking {
        store.put("propagations", stored)
        val form = form()
        val typed = form.state.start!!.edit { it.write("nickname", "Fred") }
        store.put("propagations", """{"id":"${id(1)}","updatedAt":"2026-12-17T07:00:00Z","deletedAt":"2026-12-17T07:00:00Z"}""")

        form.save(typed)

        assertFalse(form.state.saved)
        assertEquals(EditQuestion.Deleted, form.state.question)
        assertNotNull(batch().text("deletedAt"))

        form.save(typed, EditAnswers(bringBack = true))

        assertTrue(form.state.saved)
        assertNull(form.state.question)
        assertNull(batch().text("deletedAt"))
        assertEquals("Fred", batch().text("nickname"))
        assertNotNull(batch()["future"])
    }
}
