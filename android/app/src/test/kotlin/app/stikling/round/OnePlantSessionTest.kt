package app.stikling.round

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.care.WateringForm
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.ServerCopy
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Just one plant against the in-memory store, with no Android. Today is Thursday 17 December 2026. */
class OnePlantSessionTest {
    private val space = MainSpaces.collection
    private val store = MemoryRecordStore()
    private val clock = object : Clock {
        override fun now(): Instant = TodayRecords.now
    }
    private var made = 0
    private val failures = mutableListOf<Exception>()
    private val stamp = "2026-12-17T10:00:00Z"

    private fun session(over: RecordStore = store, active: ActiveRecords = ActiveRecords()) = OnePlantSession(
        over, clock, { TimeZone.UTC }, "en", newId = { id(9000 + ++made) }, failed = { failures += it }, active = active,
    )

    private suspend fun opened(over: RecordStore = store) = session(over).also { it.load() }

    private suspend fun rawKind(kind: String) = store.list(space, kind).map { it.data }

    private fun OnePlantSession.name() = snapshot.plant?.nickname

    @Test
    fun aFlaggedPlantComesFirstThenTheOneLongestSinceALook() = runBlocking {
        store.put(
            "plants",
            """{"id":"${id(1)}","nickname":"Calm"}""",
            """{"id":"${id(2)}","nickname":"Flagged","attention":{"reason":"Drooping","since":"${day(-3)}"}}""",
            """{"id":"${id(3)}","nickname":"Looked at"}""",
        )
        store.put(
            "timeline",
            """{"id":"${id(50)}","subjectType":"Plant","subjectId":"${id(3)}","kind":"Note","occurredAt":"${day(-2)}T10:00:00Z"}""",
        )
        val one = opened()

        assertEquals(OnePlantPhase.Plant, one.snapshot.phase)
        assertEquals("Flagged", one.name())
        one.oneMore()
        assertEquals("Calm", one.name())
        one.oneMore()
        assertEquals("Looked at", one.name())
        one.oneMore()
        assertEquals(OnePlantPhase.All, one.snapshot.phase)
        assertNull(one.snapshot.plant)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun noPlantsToPickIsNotTheSameAsHavingSeenThemAll() = runBlocking {
        assertEquals(OnePlantPhase.None, opened().snapshot.phase)

        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        store.put(
            "timeline",
            """{"id":"${id(50)}","subjectType":"Plant","subjectId":"${id(1)}","kind":"Change","event":"LookedOver","occurredAt":"${TodayRecords.now}"}""",
        )
        // Looked over today, so nothing is left to offer, and none was shown in this visit
        assertEquals(OnePlantPhase.None, opened().snapshot.phase)
    }

    @Test
    fun nothingIsOfferedInAwayTime() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","attention":{"reason":"Drooping","since":"${day(-3)}"}}""")
        store.put("awayStretches", """{"id":"${id(70)}","from":"${day(-1)}","until":"${day(3)}","kind":"Away"}""")

        assertEquals(OnePlantPhase.Away, opened().snapshot.phase)
    }

    @Test
    fun lookedOverWritesTheEntryTheWebWritesAndTheNextPickLeavesThePlantOut() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","future":{"kept":true}}""", """{"id":"${id(2)}","nickname":"Ivy"}""")
        val plants = rawKind("plants")
        val one = opened()
        val shown = one.name()!!

        one.lookedOver()

        assertTrue(one.snapshot.lookedOver)
        assertEquals(shown, one.name())
        val entry = rawKind("timeline").single()
        assertEquals(JsonPrimitive("LookedOver"), entry["event"])
        assertEquals(JsonPrimitive(one.snapshot.plant!!.id), entry["subjectId"])
        assertEquals(plants, rawKind("plants"))

        one.oneMore()
        assertNotNull(one.snapshot.plant)
        assertFalse(one.snapshot.lookedOver)
        assertTrue(one.name() != shown)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun waterLogsTheWateringWithoutAReminderAndOnlyOnce() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val one = opened()
        assertEquals(WateringForm.TopWatered, one.snapshot.form)

        one.water()
        one.water()

        assertTrue(one.snapshot.watered)
        val log = rawKind("careLogs").single()
        assertEquals(JsonPrimitive("Watered"), log["kind"])
        assertEquals(JsonPrimitive(id(1)), log["plantId"])
        assertEquals(JsonPrimitive(day(0).toString()), log["occurredOn"])
    }

    @Test
    fun aReservoirPlantIsToppedUp() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","waterInOuterPot":true}""")
        val one = opened()

        one.water()

        assertEquals(WateringForm.Reservoir, one.snapshot.form)
        assertEquals(JsonPrimitive("ToppedUp"), rawKind("careLogs").single()["kind"])
    }

    private fun pulling(copy: String): Pair<RecordStore, () -> Unit> {
        var arrived = false
        val wrapped = object : RecordStore by store {
            override suspend fun <T> withPullLock(block: suspend () -> T): T {
                if (arrived) {
                    store.saveFromServer(listOf(ServerCopy(TodayRecords.record("plants", copy), stamp)))
                    arrived = false
                }
                return store.withPullLock(block)
            }
        }
        return wrapped to { arrived = true }
    }

    @Test
    fun aPlantChangedByAPullIsShownAsItIsNowAndTheTapIsNotApplied() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","updatedAt":"$stamp"}""")
        val (over, pull) = pulling("""{"id":"${id(1)}","nickname":"Fern","waterInOuterPot":true,"updatedAt":"${clock.now()}"}""")
        val one = opened(over)
        assertEquals(WateringForm.TopWatered, one.snapshot.form)

        pull()
        one.water()

        assertEquals(WateringForm.Reservoir, one.snapshot.form)
        assertFalse(one.snapshot.watered)
        assertTrue(rawKind("careLogs").isEmpty())
        one.water()
        assertEquals(JsonPrimitive("ToppedUp"), rawKind("careLogs").single()["kind"])
    }

    @Test
    fun aPlantThatLeavesIsReplacedByAnotherAndNothingIsLogged() = runBlocking {
        store.put(
            "plants",
            """{"id":"${id(1)}","nickname":"Fern","attention":{"reason":"Drooping","since":"${day(-3)}"},"updatedAt":"$stamp"}""",
            """{"id":"${id(2)}","nickname":"Ivy"}""",
        )
        val (over, pull) = pulling("""{"id":"${id(1)}","nickname":"Fern","status":"GivenAway","updatedAt":"${clock.now()}"}""")
        val one = opened(over)
        assertEquals("Fern", one.name())

        pull()
        one.lookedOver()

        assertEquals("Ivy", one.name())
        assertFalse(one.snapshot.lookedOver)
        assertTrue(rawKind("timeline").isEmpty())
    }

    @Test
    fun aHelperCanWaterButNotLookOverAndAViewerCanDoNeither() = runBlocking {
        val helper = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Helper)
        // Each in a collection of their own, so what one writes is not seen by the others
        val viewer = ActiveRecords(Login(null), id(98), id(97), CollectionRole.Viewer)
        val editor = ActiveRecords(Login(null), id(98), id(96), CollectionRole.Editor)
        assertTrue(helper.canLog)
        assertFalse(helper.canRound)
        assertFalse(viewer.canLog)
        for (who in listOf(helper, viewer, editor)) {
            store.saveLocal(listOf(TodayRecords.record("plants", """{"id":"${id(1)}","nickname":"Fern"}""", who.space)))
        }

        // The server takes only notes from a helper, so a look over would never leave the phone
        val denied = session(active = helper).also { it.load() }
        assertFalse(denied.snapshot.canLookOver)
        denied.lookedOver()
        assertNotNull(denied.snapshot.failure)
        assertFalse(denied.snapshot.lookedOver)
        assertTrue(store.list(helper.space, "timeline").isEmpty())
        denied.water()
        assertTrue(denied.snapshot.watered)
        assertEquals(1, store.list(helper.space, "careLogs").size)

        val none = session(active = viewer).also { it.load() }
        none.water()
        assertNotNull(none.snapshot.failure)
        assertTrue(store.list(viewer.space, "careLogs").isEmpty())

        val allowed = session(active = editor).also { it.load() }
        assertTrue(allowed.snapshot.canLookOver)
        allowed.lookedOver()
        assertNull(allowed.snapshot.failure)
        assertEquals(1, store.list(editor.space, "timeline").size)
    }

    @Test
    fun oneMoreNeverPicksAPlantThatWasDeletedSinceThePageOpened() = runBlocking {
        store.put(
            "plants",
            """{"id":"${id(1)}","nickname":"Fern","attention":{"reason":"Drooping","since":"${day(-3)}"}}""",
            """{"id":"${id(2)}","nickname":"Ivy"}""",
        )
        val one = opened()

        store.put("plants", """{"id":"${id(2)}","nickname":"Ivy","deletedAt":"${TodayRecords.now}"}""")
        one.oneMore()

        assertEquals(OnePlantPhase.All, one.snapshot.phase)
        assertNull(one.snapshot.plant)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun oneMoreOffersNothingWhenAwayTimeHasArrivedSinceThePageOpened() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""", """{"id":"${id(2)}","nickname":"Ivy"}""")
        val one = opened()

        store.put("awayStretches", """{"id":"${id(70)}","from":"${day(-1)}","until":"${day(3)}","kind":"Away"}""")
        one.oneMore()

        assertEquals(OnePlantPhase.Away, one.snapshot.phase)
        assertNull(one.snapshot.plant)
        assertTrue(failures.isEmpty())
    }
}
