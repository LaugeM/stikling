package app.stikling.problems

import app.stikling.ActiveRecords
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordKey
import app.stikling.problems.ProblemRecords.collection
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class CaseNeighbourSessionTest {
    private val store = MemoryRecordStore()
    private val clock = object : Clock { override fun now(): Instant = TodayRecords.now }
    private val space = MainSpaces.collection
    private val session = ProblemsSession(store, ActiveRecords(), clock, TimeZone.UTC, "en")
    private val fig = ProblemRecords.fig
    private val case = ProblemRecords.thrips

    @Test fun ownCheckIsIdempotentAndDoesNotPassForASightingOrACaseTreatment() = runBlocking {
        store.collection()
        session.neighbour(case,fig,id(1200))
        session.neighbour(case,fig,id(1200))
        val row = store.list(space,"pestTreatments").single().data
        assertEquals(fig, row.getValue("plantId").jsonPrimitive.content)
        assertEquals("Checked",row.getValue("kind").jsonPrimitive.content)
        assertEquals(listOf(ProblemRecords.fern),store.find(RecordKey(space,"pestCases",case))!!.data.getValue("plantIds").jsonArray.map{it.jsonPrimitive.content})
    }

    @Test fun sameOpenPanelSurvivesLocalMidnightWithoutLosingATodaysCheck() = runBlocking {
        store.collection()
        var now = Instant.parse("2026-12-17T22:59:50Z")
        val zone = TimeZone.of("Europe/Copenhagen")
        val overnight = ProblemsSession(store, ActiveRecords(), object : Clock {
            override fun now() = now
        }, zone, "en")
        val click = id(1234)
        val oldBook = overnight.load()
        assertTrue(oldBook.neighbours(oldBook.cases.first { it.id == case }.view.case).any { it.plant.id == fig })
        assertTrue(store.list(space, "pestTreatments").isEmpty())
        overnight.neighbour(case, fig, click)
        overnight.neighbour(case, fig, click)
        val yesterday = store.list(space, "pestTreatments").single()
        assertEquals("2026-12-17", yesterday.data.getValue("occurredOn").jsonPrimitive.content)
        now = Instant.parse("2026-12-17T23:00:10Z")
        // The on-screen token and the old displayed book both outlive the local date.
        overnight.neighbour(case, fig, click)
        overnight.neighbour(case, fig, click)
        val both = store.list(space, "pestTreatments")
        assertEquals(setOf("2026-12-17", "2026-12-18"), both.map { it.data.getValue("occurredOn").jsonPrimitive.content }.toSet())
        assertEquals(2, both.size)
        assertEquals(yesterday.data, store.find(yesterday.key)!!.data)
        assertTrue(both.all { it.data.getValue("plantId").jsonPrimitive.content == fig })
        overnight.load()
        assertEquals(2, store.list(space, "pestTreatments").size)
    }

    @Test fun aChangedOrDeletedCheckIsKeptAndTheNextClickSavesOneNewCheck() = runBlocking {
        store.collection()
        val click = id(1235)
        session.neighbour(case, fig, click)
        val own = store.list(space, "pestTreatments").single()
        for ((key, value) in listOf(
            "occurredOn" to "2026-12-16", "plantId" to ProblemRecords.fern,
            "deletedAt" to "2026-12-17T12:00:00Z",
        )) {
            val changed = JsonObject(own.data + (key to JsonPrimitive(value)))
            store.put("pestTreatments", changed.toString())
            session.neighbour(case, fig, click)
            session.neighbour(case, fig, click)
            assertEquals(changed, store.find(own.key)!!.data)
            val new = store.list(space, "pestTreatments").single { it.key != own.key }.data
            assertEquals(fig, new.getValue("plantId").jsonPrimitive.content)
            assertEquals(own.data.getValue("occurredOn"), new.getValue("occurredOn"))
        }
    }

    @Test fun losingCurrentAccessDoesNotCreateAnotherDaysReceipt() = runBlocking {
        store.collection()
        var current = true
        var now = TodayRecords.now
        val access = ProblemsSession(store, ActiveRecords(), object : Clock {
            override fun now() = now
        }, TimeZone.UTC, "en", isCurrent = { current })
        access.neighbour(case, fig, id(1236))
        val receipt = store.list(space, "pestTreatments").single()
        now = Instant.parse("2026-12-18T12:00:00Z")
        current = false
        assertThrows(NotAllowedException::class.java) {
            runBlocking { access.neighbour(case, fig, id(1236)) }
        }
        assertEquals(listOf(receipt.data), store.list(space, "pestTreatments").map { it.data })
    }

    @Test fun plantMovedAfterDisplayGetsNeitherAnInspectionNorAnAddition() = runBlocking {
        store.collection()
        assertTrue(session.load().let { b -> b.neighbours(b.cases.first { it.id==case }.view.case).any { it.plant.id==fig } })
        store.put("plants","""{"id":"$fig","nickname":"Fig"}""")
        assertThrows(ProblemGoneException::class.java){ runBlocking { session.neighbour(case,fig,id(1201)) } }
        assertThrows(ProblemGoneException::class.java){ runBlocking { session.neighbour(case,fig,null) } }
        assertTrue(store.list(space,"pestTreatments").isEmpty())
        assertEquals(listOf(ProblemRecords.fern),store.find(RecordKey(space,"pestCases",case))!!.data.getValue("plantIds").jsonArray.map{it.jsonPrimitive.content})
    }
}
