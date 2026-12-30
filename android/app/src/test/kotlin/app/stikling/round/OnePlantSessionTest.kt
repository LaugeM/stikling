package app.stikling.round

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.care.WateringForm
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.ServerCopy
import app.stikling.core.sync.CollectionRole
import app.stikling.core.timeline.BringBack
import app.stikling.core.timeline.BringBackChoice
import app.stikling.plants.SaveProblem
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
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
    private var time = TodayRecords.now
    private val clock = object : Clock {
        override fun now(): Instant = time
    }
    private var made = 0
    private val failures = mutableListOf<Exception>()
    private val stamp = "2026-12-17T10:00:00Z"

    private var current = true
    private var queued = 0

    private fun session(over: RecordStore = store, active: ActiveRecords = ActiveRecords(), earlier: OnePlantVisit? = null) =
        OnePlantSession(
            over, clock, { TimeZone.UTC }, "en", newId = { id(9000 + ++made) }, failed = { failures += it }, active = active,
            isCurrent = { current }, saved = { queued++ }, earlier = earlier,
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
    fun aPotChangedOnAnotherDeviceDoesNotTurnAnOldWateredTapIntoARefill() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","innerPotId":"${id(70)}"}""")
        store.put("pots", """{"id":"${id(70)}"}""")
        val one = opened()
        store.put("pots", """{"id":"${id(70)}","selfWatering":"Wick"}""")

        one.water()
        assertTrue(rawKind("careLogs").isEmpty())
        assertFalse(one.snapshot.watered)
        assertEquals(WateringForm.Reservoir, one.snapshot.form)
        one.water()
        assertEquals(JsonPrimitive("ToppedUp"), rawKind("careLogs").single()["kind"])
    }

    @Test
    fun waterDoesNotLogAnObsoleteDoseWhenTheRecipeChangesWhileOpen() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","wateringFeedId":"${id(61)}"}""")
        store.put("feeds", """{"id":"${id(61)}","name":"Earlier recipe","products":[{"name":"Fertiliser","amount":2}]}""")
        val one = opened()
        store.put("feeds", """{"id":"${id(61)}","name":"Revised recipe","products":[{"name":"Fertiliser","amount":4}]}""")

        one.water()

        assertNull(one.snapshot.failure)
        assertTrue(one.snapshot.watered)
        val feed = rawKind("careLogs").single { it["kind"] == JsonPrimitive("Fertilised") }
        assertEquals(JsonPrimitive("Revised recipe"), feed["feedName"])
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

    private fun note(text: String = "  New leaf  ", plant: Int = 1, day: LocalDate? = null) =
        OnePlantNote(id(plant), day, text, id = id(500))

    @Test
    fun aNoteIsSavedOnceOnThePlantAsTheWebWritesIt() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","future":{"kept":true}}""")
        val plants = rawKind("plants")
        val one = opened()

        assertTrue(one.addNote(note()))
        // Sent again, as after Android stopped the app between the save and the screen
        assertTrue(one.addNote(note()))

        val entry = rawKind("timeline").single()
        assertEquals(JsonPrimitive("Note"), entry["kind"])
        assertEquals(JsonPrimitive("New leaf"), entry["text"])
        assertEquals(JsonPrimitive(id(1)), entry["subjectId"])
        assertEquals(JsonPrimitive(id(500)), entry["id"])
        assertEquals(plants, rawKind("plants"))
        assertEquals(1, queued)
        assertTrue(one.snapshot.noted)
        // As on the web, only Looked over is Looked over, and the plant stays
        assertFalse(one.snapshot.lookedOver)
        assertEquals("Fern", one.name())
        assertTrue(failures.isEmpty())
    }

    @Test
    fun aNoteChangedAfterItWasSavedIsANoteOfItsOwn() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val one = opened()
        one.addNote(note())
        assertTrue(one.addNote(note("New leaf, and another")))

        assertEquals(setOf("New leaf", "New leaf, and another"), rawKind("timeline").map { it["text"]!!.jsonPrimitive.content }.toSet())
    }

    @Test
    fun aNoteTodayCountsAsHavingSeenThePlantAndOneFromEarlierDoesNot() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        opened().addNote(note(day = day(-2)))
        assertEquals("2026-12-15T12:00:00+00:00", rawKind("timeline").single()["occurredAt"]!!.jsonPrimitive.content)
        assertEquals("Fern", opened().name())

        opened().addNote(note("Today").copy(id = id(501)))
        assertEquals(OnePlantPhase.None, opened().snapshot.phase)
    }

    @Test
    fun aNoteFromADayToComeIsRefused() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val one = opened()
        assertFalse(one.addNote(note(day = day(1))))
        assertEquals(SaveProblem.Refused, one.snapshot.noteProblem)
        assertTrue(rawKind("timeline").isEmpty())
    }

    @Test
    fun aHelperCanWriteANoteAndAViewerCanNot() = runBlocking {
        val helper = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Helper)
        val viewer = ActiveRecords(Login(null), id(98), id(97), CollectionRole.Viewer)
        for (who in listOf(helper, viewer)) {
            store.saveLocal(listOf(TodayRecords.record("plants", """{"id":"${id(1)}","nickname":"Fern"}""", who.space)))
        }
        assertTrue(session(active = helper).also { it.load() }.addNote(note()))
        assertEquals(JsonPrimitive(id(98)), store.list(helper.space, "timeline").single().data["createdBy"])

        val denied = session(active = viewer).also { it.load() }
        assertFalse(denied.addNote(note()))
        assertEquals(SaveProblem.Refused, denied.snapshot.noteProblem)
        assertTrue(store.list(viewer.space, "timeline").isEmpty())
    }

    @Test
    fun aNoteNeverLandsAfterTheCollectionWasChanged() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val one = opened()
        current = false
        assertFalse(one.addNote(note()))
        assertEquals(SaveProblem.Failed, one.snapshot.noteProblem)
        assertTrue(rawKind("timeline").isEmpty())
        assertEquals(0, queued)
    }

    @Test
    fun aNoteOnAPlantASyncDeletedIsNotSavedAndOneOnAChangedPlantIs() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","updatedAt":"$stamp"}""")
        val (gone, delete) = pulling("""{"id":"${id(1)}","deletedAt":"${clock.now()}","updatedAt":"${clock.now()}"}""")
        val one = opened(gone)
        delete()
        assertFalse(one.addNote(note()))
        assertEquals(SaveProblem.PlantGone, one.snapshot.noteProblem)
        assertTrue(rawKind("timeline").isEmpty())

        store.put("plants", """{"id":"${id(2)}","nickname":"Ivy","updatedAt":"$stamp"}""")
        val (changed, pull) = pulling("""{"id":"${id(2)}","nickname":"Ivy","waterInOuterPot":true,"updatedAt":"${clock.now()}"}""")
        val other = opened(changed)
        pull()
        assertTrue(other.addNote(note(plant = 2)))
        assertEquals(1, rawKind("timeline").size)
    }

    @Test
    fun whatWasLoggedIsNotOfferedAgainWhenAPullChangesThePlant() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","updatedAt":"$stamp"}""")
        val (over, pull) = pulling("""{"id":"${id(1)}","nickname":"Boston fern","updatedAt":"${clock.now()}"}""")
        val one = opened(over)
        one.water()

        pull()
        one.lookedOver()
        assertEquals("Boston fern", one.name())
        assertTrue(one.snapshot.watered)
        one.water()

        assertEquals(1, rawKind("careLogs").size)
    }

    private fun photo(number: Int, plant: Int = 1, taken: Int = -1, more: String = "") =
        """{"id":"${id(number)}","subjectType":"Plant","subjectId":"${id(plant)}","takenAt":"${day(taken)}T10:00:00Z"$more}"""

    @Test
    fun theFirstPhotoShowsAndTheNextTapStillCounts() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","updatedAt":"$stamp"}""")
        val one = opened()
        assertNull(one.snapshot.photoId)

        // As adding a photo saves it: the photo, and the plant with its new cover
        store.put("photos", photo(80))
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","coverPhotoId":"${id(80)}","updatedAt":"${clock.now()}"}""")
        one.refreshPhoto()
        assertEquals(id(80), one.snapshot.photoId)

        one.water()
        assertTrue(one.snapshot.watered)
    }

    @Test
    fun theChosenCoverShowsAndElseTheNewestPhotoThatIsNotAReference() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","coverPhotoId":"${id(80)}"}""")
        store.put(
            "photos", photo(80, taken = -9), photo(81, taken = -5), photo(82, taken = -2, more = ""","isReference":true"""),
            photo(83, plant = 2), photo(84, taken = -1, more = ""","deletedAt":"$stamp""""),
        )
        assertEquals(id(80), opened().snapshot.photoId)
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","coverPhotoId":"${id(84)}"}""")
        assertEquals(id(81), opened().snapshot.photoId)
    }

    @Test
    fun photosThatCanNotBeReadNeverStopThePlant() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        var broken = false
        val one = session(object : RecordStore by store {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
                if (broken && kind == "photos") throw java.io.IOException()
                return store.list(space, kind)
            }
        })
        one.load()
        broken = true
        one.refreshPhoto()
        one.water()
        assertEquals(OnePlantPhase.Plant, one.snapshot.phase)
        assertNull(one.snapshot.photoId)
        assertTrue(one.snapshot.watered)
        assertNull(one.snapshot.failure)
    }

    @Test
    fun lastNightsWateringAndReceiptStayWithYesterdayWhenTheScreenIsStoppedAfterMidnight() = runBlocking {
        var moment = TodayRecords.now
        val moving = object : Clock { override fun now() = moment }
        fun sessionAt(visit: OnePlantVisit? = null) =
            OnePlantSession(store, moving, { TimeZone.UTC }, "en", earlier = visit)
        store.put("plants", """{"id":"${id(1)}","nickname":"Night fern"}""")
        val first = sessionAt().also { it.load() }
        first.water()
        val yesterday = checkNotNull(first.visit())
        assertTrue(yesterday.watered)
        moment += 24.hours
        first.refreshPhoto() // A collection change can update the picture before the activity saves.
        val restored = sessionAt(first.visit()).also { it.load() }
        assertFalse(restored.snapshot.watered)
        assertTrue(checkNotNull(restored.visit()).answers.watered != yesterday.answers.watered)
        assertEquals(1, rawKind("careLogs").size)
        restored.water()
        assertEquals(setOf(day(0).toString(), day(1).toString()),
            rawKind("careLogs").map { it.getValue("occurredOn").jsonPrimitive.content }.toSet())
    }

    @Test
    fun aVisitGoesOnWithTheSamePlantAfterAndroidStoppedTheApp() = runBlocking {
        store.put(
            "plants",
            """{"id":"${id(1)}","nickname":"Fern"}""", """{"id":"${id(2)}","nickname":"Ivy"}""", """{"id":"${id(3)}","nickname":"Jade"}""",
        )
        val first = opened()
        first.oneMore()
        assertEquals("Ivy", first.name())
        first.water()
        first.addNote(note(plant = 2))
        val visit = first.visit()

        // The note means Ivy would no longer be picked, but it is the plant on screen
        val second = session(earlier = visit)
        assertEquals(visit, second.visit())
        second.load()
        assertEquals("Ivy", second.name())
        assertTrue(second.snapshot.watered)
        second.water()
        assertEquals(1, rawKind("careLogs").size)
        second.oneMore()
        assertEquals("Jade", second.name())
        second.oneMore()
        assertEquals(OnePlantPhase.All, second.snapshot.phase)

        // On another day it can be watered again
        val later = session(earlier = visit!!.copy(day = day(-1)))
        later.load()
        assertEquals("Ivy", later.name())
        assertFalse(later.snapshot.watered)
    }

    @Test
    fun aNoteIsSavedWithTheDayItComesBackAndOnlyOnce() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val one = opened()
        val back = note().copy(bringBack = BringBackChoice(BringBack.SameDayNextYear))

        assertTrue(one.addNote(back))
        assertTrue(one.addNote(back))
        assertEquals("2027-12-17", rawKind("timeline").single()["comesBackOn"]!!.jsonPrimitive.content)

        // Another day was picked before it was sent again
        assertTrue(one.addNote(note().copy(bringBack = BringBackChoice(BringBack.OnADay, day(30)))))
        assertEquals(2, rawKind("timeline").size)
        assertFalse(one.addNote(note().copy(bringBack = BringBackChoice(BringBack.OnADay, day(0)))))
    }

    @Test
    fun aChangedNoteThatComesBackIsSavedOnceAlsoWhenItIsSentAgainAfterMidnight() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val one = opened()
        fun sent(text: String) = note(text).copy(bringBack = BringBackChoice(BringBack.SameDayNextYear))
        one.addNote(sent("New leaf"))
        one.addNote(sent("New leaf, and another"))
        assertEquals(2, rawKind("timeline").size)

        time += 24.hours

        assertTrue(one.addNote(sent("New leaf, and another")))
        assertTrue(one.addNote(sent("New leaf")))
        assertEquals(2, rawKind("timeline").size)
    }

    @Test
    fun aNoteWithOnlyItsDayChangedAfterItWasSavedIsSavedToo() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val one = opened()
        one.addNote(note(day = day(-1)))
        assertTrue(one.addNote(note(day = day(-1))))
        assertEquals(1, rawKind("timeline").size)
        assertTrue(one.addNote(note(day = day(-3))))
        assertEquals(listOf("2026-12-14", "2026-12-16"), rawKind("timeline").map { it["occurredAt"]!!.jsonPrimitive.content.take(10) }.sorted())
    }

    @Test
    fun aNoteWhoseDayWasChangedToTodayAfterItWasSavedIsSavedToo() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val one = opened()
        one.addNote(note(day = day(-1)))
        assertTrue(one.addNote(note()))
        assertEquals(listOf(day(-1), day(0)).map { it.toString() }, rawKind("timeline").map { it["occurredAt"]!!.jsonPrimitive.content.take(10) }.sorted())
    }

    @Test
    fun anAnswerSavedJustBeforeTheAppWasStoppedIsNotLoggedAgain() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val one = opened()
        // Kept before the taps, so it says that nothing was answered
        val visit = one.visit()
        one.water()
        one.lookedOver()

        val again = session(earlier = visit)
        again.load()
        assertFalse(again.snapshot.watered || again.snapshot.lookedOver)
        again.water()
        again.lookedOver()

        assertTrue(again.snapshot.watered && again.snapshot.lookedOver)
        assertEquals(1, rawKind("careLogs").size)
        assertEquals(1, rawKind("timeline").size)

        // Another day it is a new watering
        val later = session(earlier = visit!!.copy(day = day(-1)))
        later.load()
        later.water()
        assertEquals(2, rawKind("careLogs").size)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun anAnswerDeletedElsewhereIsSavedAsANewOne() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val one = opened()
        val visit = one.visit()!!
        store.put("careLogs", """{"id":"${visit.answers.watered}","plantId":"${id(1)}","kind":"Watered","occurredOn":"${day(0)}","deletedAt":"$stamp"}""")

        val again = session(earlier = visit)
        again.load()
        again.water()
        assertEquals(2, rawKind("careLogs").map { it["id"] }.toSet().size)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun aPlantWateredElsewhereTodayCanBeWateredAgain() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        store.put("careLogs", """{"id":"${id(60)}","plantId":"${id(1)}","kind":"Watered","occurredOn":"${day(0)}"}""")
        val one = opened()
        one.water()
        assertTrue(one.snapshot.watered)
        assertEquals(2, rawKind("careLogs").size)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun aChangedNoteSentAgainIsOnlySavedOnce() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val one = opened()
        one.addNote(note())
        assertTrue(one.addNote(note("Another leaf")))
        assertTrue(one.addNote(note("Another leaf")))
        assertEquals(2, rawKind("timeline").size)
        assertTrue(failures.isEmpty())
    }

    /** The stored record with these fields' names capitalised, as another writer may have spelled them. */
    private suspend fun respell(kind: String, vararg fields: String) {
        val data = rawKind(kind).single()
        val spelled = data.mapKeys { (name, _) -> if (name in fields) name.replaceFirstChar(Char::uppercaseChar) else name }
        store.saveLocal(listOf(RawRecord.read(space, kind, JsonObject(spelled).toString())))
    }

    @Test
    fun aNoteWhoseFieldsAreSpelledAnotherWayIsStillTheSameNote() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val one = opened()
        val sent = note(day = day(-1)).copy(bringBack = BringBackChoice(BringBack.SameDayNextYear))
        one.addNote(sent)
        respell("timeline", "text", "occurredAt", "comesBackOn", "createdAt")

        assertTrue(one.addNote(sent))

        assertEquals(1, rawKind("timeline").size)
    }

    @Test
    fun aNoteWithALocalTimestampIsNotSavedTwice() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val one = opened()
        val sent = note(day = day(-1))
        assertTrue(one.addNote(sent))
        val data = rawKind("timeline").single()
        val local = JsonObject(data + ("occurredAt" to JsonPrimitive("${day(-1)}T12:30:00")))
        store.saveLocal(listOf(RawRecord.read(space, "timeline", local.toString())))

        assertTrue(one.addNote(sent))
        assertEquals(1, rawKind("timeline").size)
        assertEquals(1, queued)
    }

    @Test
    fun aPlantDeletedUnderAnotherSpellingTakesNoNote() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern"}""")
        val one = opened()
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","deletedAt":null,"DeletedAt":"$stamp"}""")

        assertFalse(one.addNote(note()))

        assertEquals(SaveProblem.PlantGone, one.snapshot.noteProblem)
        assertTrue(rawKind("timeline").isEmpty())
    }
}
