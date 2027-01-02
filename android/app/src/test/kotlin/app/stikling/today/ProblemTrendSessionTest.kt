package app.stikling.today

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.model.ProblemUpdate
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayLoader
import app.stikling.core.today.TodaySections
import app.stikling.core.today.UpdateTrend
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import app.stikling.today.TodayRecords.today
import kotlin.time.Clock
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How a problem looks, added from Today's Look again row by the same write the problem's page uses. */
class ProblemTrendSessionTest {
    private val store = MemoryRecordStore()
    private val zone = TimeZone.UTC
    private val clock = object : Clock { override fun now() = TodayRecords.now }
    private val editor = ActiveRecords(Login(id(9)), id(9), id(8), CollectionRole.Editor)
    private val plant = id(1)
    private val problem = id(800)

    /** Seeded in the signed-in collection the session writes to, not the main one. */
    private suspend fun seed(kind: String, json: String) =
        store.saveLocal(listOf(record(kind, json, editor.space)))

    private suspend fun seed() {
        seed("plants", """{"id":"$plant","nickname":"Fern"}""")
        // It asked to look again 7 days after it began, which is why it is on Today's row now
        seed("problems",
            """{"id":"$problem","subjectId":"$plant","startedOn":"${day(-12)}","lookAgainOn":"${day(-5)}","signs":["YellowLeaves"]}""")
    }

    private fun session(current: () -> Boolean = { true }, saves: () -> Unit = {}) =
        ProblemTrendSession(store, editor, clock, zone, "en", current, saves)

    private suspend fun updates() = store.list(editor.space, "problemUpdates").map {
        RecordReader(zone).decode<ProblemUpdate>(it.data)!!
    }

    @Test fun aTrendSavesOneUpdateWithTodaysDateAndTheLookAgainTheProblemAskedFor() = runBlocking {
        seed()
        assertTrue(session().rate(problem, UpdateTrend.Better))
        val update = updates().single()
        assertEquals(today, update.occurredOn)
        assertEquals(day(7), update.lookAgainOn)
        val raw = store.list(editor.space, "problemUpdates").single().data
        assertEquals(JsonPrimitive("Better"), raw.webField("trend"))
        assertEquals(JsonArray(emptyList()), raw.webField("did"))
        assertEquals(JsonNull, raw.webField("note"))
        // The history says how it looks, one line
        val line = store.list(editor.space, "timeline").single()
        assertEquals(JsonPrimitive("Better"), line.data.webField("text"))
        val pointer = (raw.webField("timelineEntryId") as? JsonPrimitive)?.content
        assertNotNull(pointer)
        assertEquals(line.key.id, pointer)
    }

    @Test fun aProblemNoLongerAskingForALookSavesNoLookAgainDayAndAWorseTrendIsSaved() = runBlocking {
        seed()
        // No look again is due on this problem any more
        seed("problems",
            """{"id":"$problem","subjectId":"$plant","startedOn":"${day(-12)}","signs":["YellowLeaves"]}""")
        assertTrue(session().rate(problem, UpdateTrend.Worse))
        val update = updates().single()
        assertEquals(today, update.occurredOn)
        assertNull(update.lookAgainOn)
        assertEquals(JsonPrimitive("Worse"), store.list(editor.space, "problemUpdates").single().data.webField("trend"))
    }

    @Test fun aClosedOrMissingProblemSavesNothing() = runBlocking {
        seed()
        seed("problems",
            """{"id":"$problem","subjectId":"$plant","startedOn":"${day(-12)}","closedOn":"${day(-1)}","signs":["YellowLeaves"]}""")
        assertFalse(session().rate(problem, UpdateTrend.Same))
        assertFalse(session().rate(id(999), UpdateTrend.Same))
        assertTrue(updates().isEmpty())
        assertTrue(store.list(editor.space, "timeline").isEmpty())
    }

    @Test fun theRowDropsOffTodayOnceRated() = runBlocking {
        seed()
        suspend fun shown() = TodaySections.forDay(
            TodayLoader(store, editor.person).load(editor.space, today, zone), today, zone, TodayRecords.now,
        ).shown()
        assertEquals(listOf(problem), shown().lookAgainNow.map { it.problem.id })
        assertTrue(session().rate(problem, UpdateTrend.Better))
        assertTrue(shown().lookAgainNow.isEmpty())
    }

    @Test fun onlyAnEditorWritesAndAChangeOfCollectionSavesNothing() = runBlocking {
        seed()
        var saves = 0
        val stale = ProblemTrendSession(store, editor, clock, zone, "en", { false }, { saves++ })
        assertTrue(runCatching { stale.rate(problem, UpdateTrend.Better) }.isFailure)
        assertEquals(0, saves)
        assertTrue(updates().isEmpty())
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            val other = editor.copy(role = role)
            assertTrue(runCatching {
                ProblemTrendSession(store, other, clock, zone, "en", { true }, {}).rate(problem, UpdateTrend.Better)
            }.isFailure)
        }
        assertTrue(updates().isEmpty())
    }
}
