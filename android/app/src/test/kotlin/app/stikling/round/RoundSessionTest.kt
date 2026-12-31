package app.stikling.round

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.care.WateringMode
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.ServerCopy
import app.stikling.core.today.GoingRound
import app.stikling.core.today.PutOffs
import app.stikling.core.today.TodayLoader
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import app.stikling.today.TodayRecords.wateringReminderOn
import app.stikling.today.TodayRecords.weeklyWatering
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The round's logic against the in-memory store, with no Android. Today is Thursday 17 December 2026. */
class RoundSessionTest {
    private val space = MainSpaces.collection
    private val zone = TimeZone.UTC
    private val today = TodayRecords.today
    private val store = MemoryRecordStore()
    private val clock = object : Clock {
        override fun now(): Instant = TodayRecords.now
    }
    private var made = 0
    private val failures = mutableListOf<Exception>()

    // Kitchen, with the Windowsill in it, and Living
    private val kitchen = 50
    private val windowsill = 51
    private val living = 52

    private fun session(request: RoundRequest) = RoundSession(
        store, request, clock, { zone }, "en",
        newId = { id(9000 + ++made) },
        failed = { failures += it },
    )

    private suspend fun loaded(request: RoundRequest) = session(request).also { it.load() }

    private suspend fun place(number: Int, name: String, extra: String = "") =
        store.put("places", """{"id":"${id(number)}","name":"$name"$extra}""")

    private suspend fun plant(number: Int, name: String, at: Int) {
        store.put("plants", """{"id":"${id(number)}","nickname":"$name","placeId":"${id(at)}"}""")
        store.weeklyWatering(plant = number)
    }

    private suspend fun rooms() {
        store.wateringReminderOn()
        place(kitchen, "Kitchen")
        place(windowsill, "Windowsill", ""","roomId":"${id(kitchen)}"""")
        place(living, "Living")
    }

    private suspend fun record(kind: String, number: Int) = store.find(RecordKey(space, kind, id(number)))!!.data

    private suspend fun rawKind(kind: String) = store.list(space, kind).map { it.data }

    private fun ids(session: RoundSession) = session.snapshot.cards.map { it.subject.id }

    private val stamp = "2026-12-17T10:00:00Z"

    /** Four plants in the Kitchen, A to D, saved before [stamp] so a pull later than it wins. */
    private suspend fun fourInTheKitchen() {
        rooms()
        for ((number, name) in listOf(1 to "A", 2 to "B", 3 to "C", 4 to "D")) {
            store.put("plants", """{"id":"${id(number)}","nickname":"$name","placeId":"${id(kitchen)}","updatedAt":"$stamp"}""")
            store.weeklyWatering(plant = number)
        }
    }

    /** The store as the round sees it, where [copy] arrives from the server just before the next answer takes the lock. */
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

    private suspend fun roundOf(over: RecordStore) = RoundSession(
        over, RoundRequest.Room(id(kitchen)), clock, { zone }, "en", newId = { id(9000 + ++made) },
        failed = { failures += it },
    ).also { it.load() }

    private suspend fun roomWithTwins(): RoundRequest.Room {
        rooms()
        plant(7, "Small fern", windowsill)
        store.put("propagations", """{"id":"${id(7)}","nickname":"Sill cutting","placeId":"${id(windowsill)}"}""")
        return RoundRequest.Room(id(windowsill))
    }

    @Test
    fun lookingOverACuttingAndUndoingItLeavesTheSameIdPlantsEntryAndWaitAlone() = runBlocking {
        val request = roomWithTwins()
        val round = loaded(request)
        round.lookedOver()
        val plantEntry = record("timeline", 9001)
        val wait = rawKind("putOffs").single()
        assertEquals(JsonPrimitive(PutOffs.water(id(7), day(-20))), wait["key"])
        assertEquals(1, round.snapshot.index)
        assertFalse(round.snapshot.days[1].any)
        assertEquals(1, loaded(request).snapshot.index)

        round.lookedOver()
        assertEquals(JsonPrimitive("Propagation"), record("timeline", 9002)["subjectType"])
        assertEquals(listOf(id(9001), id(9002)), round.snapshot.days.map { it.lookedOverId })
        assertEquals(plantEntry, record("timeline", 9001))
        assertEquals(wait, rawKind("putOffs").single())

        round.load(keep = "propagation:${id(7)}")
        round.lookedOver()
        assertTrue((record("timeline", 9002)["deletedAt"] as JsonPrimitive).isString)
        assertEquals(plantEntry, record("timeline", 9001))
        assertEquals(wait, rawKind("putOffs").single())
        assertFalse(round.snapshot.days[1].any)

        round.back()
        round.lookedOver()
        assertNull(round.snapshot.days[0].lookedOverId)
        assertEquals(JsonPrimitive(today.toString()), rawKind("putOffs").single()["until"])
        assertTrue(failures.isEmpty())
    }

    @Test
    fun plantCareAndCuttingPhotosCountOnlyOnTheirOwnCardWhenIdsMatch() = runBlocking {
        val request = roomWithTwins()
        val round = loaded(request)
        round.reading(4)
        round.water()
        assertEquals(4, round.snapshot.days[0].reading?.value)
        assertNotNull(round.snapshot.days[0].wateredId)
        assertFalse(round.snapshot.days[1].any)
        assertEquals(listOf(1), round.snapshot.skipped().queue)

        store.put("timeline",
            """{"id":"${id(70)}","subjectType":"Propagation","subjectId":"${id(7)}","kind":"Photo","occurredAt":"$stamp"}""",
        )
        val days = loaded(request).snapshot.days
        assertFalse(days[0].photo)
        assertTrue(days[1].photo)
        val summary = GoingRound.summarise(days)
        assertEquals(1, summary.photos)
        assertEquals(1, summary.readings)
        assertEquals(1, summary.watered)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun aNewDayKeepsTheSameIdCuttingInTheRoundStartedForItsSpot() = runBlocking {
        rooms()
        val twin = id(7)
        store.put("plants", """{"id":"$twin","nickname":"Small fern","placeId":"${id(windowsill)}"}""")
        store.put("propagations", """{"id":"$twin","nickname":"Sill cutting","placeId":"${id(windowsill)}"}""")
        var instant = TodayRecords.now
        val movingClock = object : Clock { override fun now() = instant }
        val request = RoundRequest.Room(id(windowsill), origin = RoomRoundOrigin.RoomPage)
        val round = RoundSession(store, request, movingClock, { zone }, "en")
        fun card() = round.snapshot.run { cards[checkNotNull(index)].subject.nickname }
        round.load()
        assertEquals("Small fern", card())
        round.skip()
        assertEquals("Sill cutting", card())
        instant += 24.hours
        round.refreshIfNewDay()
        assertEquals(day(1), round.snapshot.today)
        assertEquals("Sill cutting", card())
        assertEquals("Kitchen / Windowsill", round.snapshot.backPlaceName)
        assertTrue(rawKind("timeline").isEmpty())
    }

    @Test
    fun roomRoundRestoresTheKindAndReadsAnOldIdOnlyWhenUnambiguous() = runBlocking {
        rooms()
        val twin = id(7)
        val solo = id(8)
        store.put("plants",
            """{"id":"${id(9)}","nickname":"A first","placeId":"${id(windowsill)}"}""",
            """{"id":"$twin","nickname":"Small fern","placeId":"${id(windowsill)}"}""",
        )
        store.put("propagations",
            """{"id":"$twin","nickname":"B cutting","placeId":"${id(windowsill)}"}""",
            """{"id":"$solo","nickname":"C cutting","placeId":"${id(windowsill)}"}""",
        )
        val request = RoundRequest.Room(id(windowsill), origin = RoomRoundOrigin.RoomPage)
        suspend fun restoredCard(key: String): String? {
            val next = session(request)
            next.load(keep = key, visit = RoundProgress(today.toString(), false, null))
            return next.snapshot.run { cards[checkNotNull(index)].subject.nickname }
        }
        assertEquals("B cutting", restoredCard("propagation:$twin"))
        assertEquals("Small fern", restoredCard("plant:$twin"))
        assertEquals("C cutting", restoredCard(solo)) // unique pre-typed activity bundle
        assertEquals("A first", restoredCard(twin)) // ambiguous old id: initial position
        assertEquals("A first", restoredCard("plant:$solo")) // gone plant, never its surviving cutting
    }

    @Test
    fun aPullThatChangesALaterCardKeepsTheRoundWhereItIsAndTheTapIsNotApplied() = runBlocking {
        fourInTheKitchen()
        val (over, pull) = pulling("""{"id":"${id(4)}","nickname":"Dill","placeId":"${id(kitchen)}","updatedAt":"${clock.now()}"}""")
        val round = roundOf(over)
        round.skip()
        round.skip()
        round.skip()
        assertEquals(id(4), round.snapshot.cards[round.snapshot.index!!].subject.id)
        val before = round.snapshot

        pull()
        round.water()

        // D is built again, A to C and the place in the round are as they were, and nothing was logged
        assertEquals(listOf("A", "B", "C", "Dill"), round.snapshot.cards.map { it.name })
        assertEquals(before.queue, round.snapshot.queue)
        assertEquals(before.pos, round.snapshot.pos)
        assertEquals(id(4), round.snapshot.cards[round.snapshot.index!!].subject.id)
        assertTrue(rawKind("careLogs").none { it["occurredOn"] == JsonPrimitive(today.toString()) })
        assertFalse(round.snapshot.busy)

        round.water()
        assertTrue(round.snapshot.done)
        assertEquals(JsonPrimitive(id(4)), rawKind("careLogs").single { it["occurredOn"] == JsonPrimitive(today.toString()) }["plantId"])
        assertTrue(failures.isEmpty())
    }

    @Test
    fun aPullDuringTheNextRoundKeepsTheCardDueAsThatRoundBuildsIt() = runBlocking {
        store.saveLocal(listOf(TodayRecords.record(
            "settings", """{"id":"$SETTINGS_ID","wateringReminder":true,"roundDays":["Saturday"]}""", MainSpaces.person,
        )))
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","updatedAt":"$stamp"}""")
        store.weeklyWatering(plant = 1, ago = 5)
        val (over, pull) = pulling("""{"id":"${id(1)}","nickname":"Fig","updatedAt":"${clock.now()}"}""")
        val round = RoundSession(over, RoundRequest.Next, clock, { zone }, "en", failed = { failures += it })
        round.load()
        assertEquals("Fern", round.snapshot.cards.single().name)
        assertTrue(round.snapshot.cards.single().dueNow)

        pull()
        round.lookedOver()

        // The plant's own check day is Saturday, but on the next round its reminder and its wait still apply
        assertEquals("Fig", round.snapshot.cards.single().name)
        assertTrue(round.snapshot.cards.single().dueNow)
        assertTrue(rawKind("timeline").isEmpty())
        round.lookedOver()
        assertEquals(1, rawKind("timeline").size)
        assertEquals(1, rawKind("putOffs").size)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun aPullDuringTheDueRoundKeepsACardBroughtForwardOntoARoundDayDue() = runBlocking {
        // Today is the only round day, so Fern, checked on Saturday by her own pace, is gathered onto it
        store.saveLocal(listOf(TodayRecords.record(
            "settings", """{"id":"$SETTINGS_ID","wateringReminder":true,"roundDays":["Thursday"]}""", MainSpaces.person,
        )))
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","updatedAt":"$stamp"}""")
        store.weeklyWatering(plant = 1, ago = 5)
        val (over, pull) = pulling("""{"id":"${id(1)}","nickname":"Fig","updatedAt":"${clock.now()}"}""")
        val round = RoundSession(over, RoundRequest.Due, clock, { zone }, "en", failed = { failures += it })
        round.load()
        assertEquals("Fern", round.snapshot.cards.single().name)
        assertTrue(round.snapshot.cards.single().dueNow)

        pull()
        round.lookedOver()

        assertEquals("Fig", round.snapshot.cards.single().name)
        assertTrue(round.snapshot.cards.single().dueNow)
        assertTrue(rawKind("timeline").isEmpty())
        round.lookedOver()
        assertEquals(1, rawKind("timeline").size)
        assertEquals(1, rawKind("putOffs").size)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun aPlantThatLeavesWhileItsCardShowsIsTakenOffAndTheNextCardComesUp() = runBlocking {
        fourInTheKitchen()
        val (over, pull) = pulling("""{"id":"${id(2)}","nickname":"B","status":"GivenAway","placeId":"${id(kitchen)}","updatedAt":"${clock.now()}"}""")
        val round = roundOf(over)
        round.skip()
        assertEquals(id(2), round.snapshot.cards[round.snapshot.index!!].subject.id)

        pull()
        round.water()

        assertEquals(listOf("A", "C", "D"), round.snapshot.cards.map { it.name })
        assertEquals(listOf(0, 1, 2), round.snapshot.queue)
        assertEquals(1, round.snapshot.pos)
        assertEquals("C", round.snapshot.cards[round.snapshot.index!!].name)
        assertEquals(3, round.snapshot.days.size)
        assertTrue(rawKind("careLogs").none { it["occurredOn"] == JsonPrimitive(today.toString()) })

        round.water()
        assertEquals(JsonPrimitive(id(3)), rawKind("careLogs").single { it["occurredOn"] == JsonPrimitive(today.toString()) }["plantId"])
        assertEquals("D", round.snapshot.cards[round.snapshot.index!!].name)
    }

    @Test
    fun theLastCardLeavingEndsTheRoundWhereItStood() = runBlocking {
        fourInTheKitchen()
        val (over, pull) = pulling("""{"id":"${id(4)}","nickname":"D","status":"Died","placeId":"${id(kitchen)}","updatedAt":"${clock.now()}"}""")
        val round = roundOf(over)
        repeat(3) { round.skip() }

        pull()
        round.water()

        assertEquals(3, round.snapshot.cards.size)
        assertTrue(round.snapshot.done)
        assertTrue(rawKind("careLogs").none { it["occurredOn"] == JsonPrimitive(today.toString()) })
    }

    @Test
    fun aPlantMarkedAsNeedingAHandIsDroppedFromTheQueueButNotTheCards() = runBlocking {
        fourInTheKitchen()
        // D needs a hand from the start, so the switch is there and D is already left out
        store.put("plants", """{"id":"${id(4)}","nickname":"D","placeId":"${id(kitchen)}","needsAHand":["High up"],"updatedAt":"$stamp"}""")
        val (over, pull) = pulling(
            """{"id":"${id(2)}","nickname":"B","placeId":"${id(kitchen)}","needsAHand":["Heavy"],"updatedAt":"${clock.now()}"}""",
        )
        val round = roundOf(over)
        round.leaveOutHand(true)
        assertEquals(listOf(0, 1, 2), round.snapshot.queue)
        round.skip()
        assertEquals(id(2), round.snapshot.cards[round.snapshot.index!!].subject.id)

        pull()
        round.water()

        assertEquals(4, round.snapshot.cards.size)
        assertEquals(listOf(0, 2), round.snapshot.queue)
        assertEquals("C", round.snapshot.cards[round.snapshot.index!!].name)
    }

    @Test
    fun aNewDayWorksOutTheRoundAgainButStaysOnTheSameCard() = runBlocking {
        fourInTheKitchen()
        var moment = clock.now()
        val moving = object : Clock {
            override fun now() = moment
        }
        val round = RoundSession(store, RoundRequest.Room(id(kitchen)), moving, { zone }, "en", failed = { failures += it })
        round.load()
        round.skip()
        round.skip()
        assertEquals(id(3), round.snapshot.cards[round.snapshot.index!!].subject.id)

        moment = Instant.parse("2026-12-18T12:00:00Z")
        round.water()

        assertEquals(id(3), round.snapshot.cards[round.snapshot.index!!].subject.id)
        assertEquals(4, round.snapshot.cards.size)
        assertEquals(2, round.snapshot.pos)
        assertTrue(rawKind("careLogs").none { it["occurredOn"] == JsonPrimitive("2026-12-18") })
        assertTrue(failures.isEmpty())
    }

    @Test
    fun aHelpersReadingNeverChangesAnotherPersonsRecord() = runBlocking {
        val helper = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Helper)
        store.saveLocal(listOf(
            TodayRecords.record("places", """{"id":"${id(kitchen)}","name":"Hall"}""", helper.space),
            TodayRecords.record("plants", """{"id":"${id(1)}","placeId":"${id(kitchen)}"}""", helper.space),
        ))
        val round = RoundSession(store, RoundRequest.Room(id(kitchen)), clock, { zone }, "en", active = helper)
        round.load()
        round.reading(3)
        val made = store.list(helper.space, "careLogs").single()
        assertEquals(JsonPrimitive(id(98)), made.data.webField("createdBy"))
        round.reading(4)
        val changed = store.find(made.key)!!
        assertEquals(JsonPrimitive(4), changed.data.webField("moisture"))

        // Same visible day/value, but another creator is now on the stored record.
        val other = RawRecord.read(helper.space, "careLogs", changed.json.replace(id(98), id(97)))
        store.saveLocal(listOf(other))
        round.reading(9)
        assertNull(round.snapshot.failure)
        assertEquals(other.json, store.find(made.key)?.json)
        val own = store.list(helper.space, "careLogs").single { it.key != made.key }
        assertEquals(JsonPrimitive(id(98)), own.data.webField("createdBy"))
        assertEquals(JsonPrimitive(9), own.data.webField("moisture"))
    }

    @Test
    fun aHelperIsToldThatSomeoneElsesWateringStays() = runBlocking {
        val helper = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Helper)
        store.saveLocal(listOf(
            TodayRecords.record("places", """{"id":"${id(kitchen)}","name":"Hall"}""", helper.space),
            TodayRecords.record("plants", """{"id":"${id(1)}","nickname":"Aloe","placeId":"${id(kitchen)}"}""", helper.space),
            TodayRecords.record("plants", """{"id":"${id(2)}","nickname":"Fern","placeId":"${id(kitchen)}"}""", helper.space),
        ))
        RoundSession(store, RoundRequest.Room(id(kitchen)), clock, { zone }, "en", active = helper).also { it.load() }.water()
        val made = store.list(helper.space, "careLogs").single()
        val other = RawRecord.read(helper.space, "careLogs", made.json.replace(id(98), id(97)))
        store.saveLocal(listOf(other))

        val round = RoundSession(store, RoundRequest.Room(id(kitchen)), clock, { zone }, "en", active = helper)
        round.load()
        // The round starts at the plant nobody has watered yet.
        assertEquals(id(2), round.snapshot.cards[round.snapshot.index!!].subject.id)
        round.back()
        round.water()
        assertEquals(SOMEONE_ELSES, round.snapshot.failure)
        assertEquals(other.json, store.find(made.key)?.json)
    }

    @Test
    fun aHelperMayPhotographAndSkipButNeverMarkLookedOverOrPutOffTheDailyRound() = runBlocking {
        val active = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Helper)
        store.saveLocal(listOf(
            TodayRecords.record("places", """{"id":"${id(kitchen)}","name":"Kitchen"}""", active.space),
            TodayRecords.record("plants", """{"id":"${id(1)}","placeId":"${id(kitchen)}"}""", active.space),
        ))
        val round = RoundSession(store, RoundRequest.Room(id(kitchen), daily = true), clock, { zone }, "en", active = active)
        round.load()
        assertFalse(round.snapshot.canLookOver)
        round.lookedOver()
        assertNotNull(round.snapshot.failure)
        assertTrue(store.list(active.space, "timeline").isEmpty())
        round.skip()
        assertTrue(round.snapshot.done)
        assertTrue(store.list(active.space, "putOffs").isEmpty())
    }

    @Test
    fun aHelperCanWaterButCannotChangeSharedReminders() = runBlocking {
        val active = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Helper)
        store.saveLocal(listOf(
            TodayRecords.record("places", """{"id":"${id(kitchen)}","name":"Kitchen"}""", active.space),
            TodayRecords.record("plants", """{"id":"${id(1)}","placeId":"${id(kitchen)}"}""", active.space),
        ))
        val round = RoundSession(store, RoundRequest.Room(id(kitchen), daily = true), clock, { zone }, "en", active = active)
        round.load()
        assertFalse(round.snapshot.canLookOver)
        round.lookedOver()
        assertNotNull(round.snapshot.failure)
        assertTrue(store.list(active.space, "timeline").isEmpty())
        round.water()
        assertTrue(round.snapshot.done)
        assertEquals(JsonPrimitive(active.personId), store.list(active.space, "careLogs").single().data["createdBy"])
        assertTrue(store.list(active.space, "putOffs").isEmpty())
    }

    @Test
    fun leaveOutHandSavesOnlyTheDayAndKeepsHiddenPlantsOutOfSkipped() = runBlocking {
        rooms()
        store.put("plants", """{"id":"${id(1)}","placeId":"${id(kitchen)}","nickname":"A","needsAHand":["Heavy"]}""")
        plant(2, "B", kitchen)
        val plants = rawKind("plants")
        var savedDay: String? = day(-1).toString()
        suspend fun open() = RoundSession(store, RoundRequest.Room(id(kitchen)), clock, { zone }, "en",
            handDay = { savedDay }, saveHandDay = { savedDay = it }).also { it.load() }
        val round = open()
        assertEquals(listOf(0, 1), round.snapshot.queue)
        round.leaveOutHand(true)
        assertEquals(today.toString(), savedDay)
        val again = open()
        assertEquals(listOf(1), again.snapshot.queue)
        again.skip()
        again.goThroughSkipped()
        assertEquals(listOf(1), again.snapshot.queue)
        again.leaveOutHand(false)
        assertNull(savedDay)
        assertEquals(0, again.snapshot.index)
        assertEquals(plants, rawKind("plants"))
        assertTrue(rawKind("putOffs").isEmpty())
        assertTrue(failures.isEmpty())
    }

    @Test
    fun hidingEveryPlantDoesNotFinishADailyRoom() = runBlocking {
        rooms()
        store.put("plants", """{"id":"${id(1)}","placeId":"${id(kitchen)}","needsAHand":["High up"]}""")
        val round = loaded(RoundRequest.Room(id(kitchen), daily = true))
        round.leaveOutHand(true)
        assertTrue(round.snapshot.done)
        assertTrue(rawKind("putOffs").isEmpty())
        round.leaveOutHand(false)
        round.lookedOver()
        assertEquals(JsonPrimitive(day(1).toString()), rawKind("putOffs").single()["until"])
    }

    @Test
    fun bringingHiddenCardsBackReopensTheDailyRound() = runBlocking {
        rooms()
        store.put("plants", """{"id":"${id(1)}","placeId":"${id(kitchen)}","nickname":"A","needsAHand":["Heavy"]}""")
        plant(2, "B", kitchen)
        val round = loaded(RoundRequest.Room(id(kitchen), daily = true))
        round.leaveOutHand(true)
        round.water()
        assertEquals(JsonPrimitive(day(1).toString()), rawKind("putOffs").single()["until"])
        round.goThroughSkipped()
        assertTrue(round.snapshot.queue.isEmpty())
        round.leaveOutHand(false)
        assertEquals(0, round.snapshot.index)
        assertEquals(JsonPrimitive(today.toString()), rawKind("putOffs").single()["until"])
        assertTrue(failures.isEmpty())
    }

    private suspend fun backToday() {
        rooms()
        store.put("awayStretches", """{"id":"${id(70)}","from":"${day(-6)}","until":"$today","kind":"Away"}""")
        plant(1, "Fern", kitchen)
        store.put("propagations", """{"id":"${id(2)}","nickname":"Mint","medium":"Water","startedOn":"${day(-10)}"}""")
    }

    @Test
    fun welcomeBackLooksOverACuttingThenWaitsOnADuePlant() = runBlocking {
        backToday()
        assertEquals(RoundRequest.Back, RoundRequest.restore(RoundRequest.Back.save()))
        val round = loaded(RoundRequest.Back)
        assertEquals(listOf(id(2), id(1)), ids(round))
        round.water()
        round.reading(5)
        assertEquals(5, rawKind("careLogs").size)
        round.lookedOver()
        assertEquals(JsonPrimitive("Propagation"), record("timeline", 9001)["subjectType"])
        assertTrue(rawKind("putOffs").isEmpty())
        assertEquals(listOf(id(1)), ids(loaded(RoundRequest.Back)))
        round.lookedOver()
        assertEquals(JsonPrimitive("Plant"), record("timeline", 9002)["subjectType"])
        assertEquals(JsonPrimitive("water:${id(1)}:${day(-20)}"), rawKind("putOffs").single()["key"])
        assertEquals(RoundPhase.Empty, loaded(RoundRequest.Back).snapshot.phase)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun welcomeBackLeavesSkippedAndReadCardsOnTheListUntilSeenTo() = runBlocking {
        backToday()
        val round = loaded(RoundRequest.Back)
        round.skip()
        round.reading(3)
        assertEquals(ids(round), ids(loaded(RoundRequest.Back)))
        round.water()
        assertEquals(JsonPrimitive("Watered"), record("careLogs", 9002)["kind"])
        assertEquals(listOf(id(2)), ids(loaded(RoundRequest.Back)))
        assertTrue(rawKind("putOffs").isEmpty())
        assertTrue(failures.isEmpty())
    }

    @Test
    fun aWateringPulledWhileTheCardIsOpenRedrawsItWithoutWritingOrMovingOn() = runBlocking {
        rooms()
        plant(1, "Alpha", kitchen)
        val round = loaded(RoundRequest.Due)
        assertNull(round.snapshot.days.single().wateredId)
        val watering = RawRecord.read(
            space, "careLogs",
            """{"id":"${id(800)}","plantId":"${id(1)}","occurredOn":"$today","kind":"Watered"}""",
        )
        store.saveFromServer(listOf(ServerCopy(watering, null)))
        val pulled = rawKind("careLogs")
        round.water()
        assertEquals(pulled, rawKind("careLogs"))
        assertEquals(id(800), round.snapshot.days.single().wateredId)
        assertEquals(0, round.snapshot.pos)
        assertFalse(round.snapshot.busy)
        round.water()
        assertNull(round.snapshot.days.single().wateredId)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun aPullWinningTheWriteLockIsIncludedInTheRoundsRecheck() = runBlocking {
        rooms()
        plant(1, "Alpha", kitchen)
        val watering = RawRecord.read(
            space, "careLogs",
            """{"id":"${id(800)}","plantId":"${id(1)}","occurredOn":"$today","kind":"Watered"}""",
        )
        val racing = object : RecordStore by store {
            override suspend fun <T> withPullLock(block: suspend () -> T): T {
                // Land the pull at the last possible moment before the answer is committed.
                store.saveFromServer(listOf(ServerCopy(watering, null)))
                return store.withPullLock(block)
            }
        }
        val round = RoundSession(racing, RoundRequest.Due, clock, { zone }, "en")
        round.load()
        assertNull(round.snapshot.days.single().wateredId)
        round.water()
        assertEquals(listOf(watering), store.list(space, "careLogs").filter {
            it.data["occurredOn"] == JsonPrimitive(today.toString())
        })
        assertEquals(id(800), round.snapshot.days.single().wateredId)
        assertEquals(0, round.snapshot.pos)
        assertNull(round.snapshot.failure)
    }

    @Test
    fun aRoundWritesAsTheCurrentEditorAndStopsAfterSignOut() = runBlocking {
        val active = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Editor)
        rooms()
        plant(1, "Alpha", kitchen)
        for (kind in listOf("plants", "places", "careLogs")) {
            store.saveLocal(store.list(space, kind).map { RawRecord.read(active.space, kind, it.json) })
        }
        var current = true
        var saves = 0
        val round = RoundSession(store, RoundRequest.Room(id(kitchen)), clock, { zone }, "en",
            active = active, isCurrent = { current }, saved = { saves++ })
        round.load()
        round.reading(4)
        assertEquals(JsonPrimitive(id(98)), store.list(active.space, "careLogs").single {
            it.data["moisture"] == JsonPrimitive(4)
        }.data["createdBy"])
        val beforeSignOut = store.list(active.space, "careLogs").map { it.json }
        current = false
        round.reading(5)
        assertEquals(beforeSignOut, store.list(active.space, "careLogs").map { it.json })
        assertEquals(1, saves)
        assertEquals(5, store.list(space, "careLogs").size)
    }

    @Test
    fun theDueRoundGoesRoomByRoomInTheWebsOrder() = runBlocking {
        rooms()
        plant(1, "Alpha", living)
        plant(2, "Beta", windowsill)
        plant(3, "Gamma", kitchen)
        plant(4, "Delta", living)

        val round = loaded(RoundRequest.Due)

        val data = TodayLoader(store, MainSpaces.person).load(space, today, zone)
        assertEquals(GoingRound.forDue(data, today, zone).map { it.subject.id }, ids(round))
        // Kitchen before Living, and in the Kitchen what is in the room before what is on the Windowsill
        assertEquals(listOf(id(3), id(2), id(1), id(4)), ids(round))
        assertEquals(RoundPhase.Round, round.snapshot.phase)
        assertEquals(0, round.snapshot.pos)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun aRoomRoundFollowsTheRoomsRoundOrder() = runBlocking {
        store.wateringReminderOn()
        place(kitchen, "Kitchen", ""","roundOrder":["${id(2)}","${id(3)}"]""")
        place(windowsill, "Windowsill", ""","roomId":"${id(kitchen)}"""")
        plant(2, "Beta", windowsill)
        plant(3, "Gamma", kitchen)

        val round = loaded(RoundRequest.Room(id(kitchen)))

        val data = TodayLoader(store, MainSpaces.person).load(space, today, zone)
        assertEquals(GoingRound.forPlace(id(kitchen), data, today, zone).map { it.subject.id }, ids(round))
        assertEquals(listOf(id(2), id(3)), ids(round))
        assertEquals("Kitchen", round.snapshot.roomName)
    }

    @Test
    fun aRoomThatIsGoneGivesNoRound() = runBlocking {
        rooms()

        val round = loaded(RoundRequest.Room(id(99)))

        assertEquals(RoundPhase.RoomGone, round.snapshot.phase)
    }

    @Test
    fun wateredWritesOneCareLogAndTappingAgainSoftDeletesIt() = runBlocking {
        rooms()
        plant(1, "Alpha", living)
        plant(4, "Delta", living)
        val round = loaded(RoundRequest.Due)
        val watered = round.snapshot.cards[0].subject.id
        val before = rawKind("careLogs").size

        round.water()

        assertEquals(before + 1, rawKind("careLogs").size)
        val log = record("careLogs", 9001)
        // Every field of the golden vector's watered case, in its order
        assertEquals(
            listOf(
                "createdBy", "plantId", "occurredOn", "kind", "moisture", "products", "feedId", "feedName", "waterLitres",
                "ec", "ph", "ownKindId", "ownKindName", "reservoirLevel", "harvestAmount", "harvestUnit", "notes",
                "outerPotEmptiedAt", "id", "createdAt", "updatedAt", "deletedAt",
            ),
            log.keys.toList(),
        )
        assertEquals(JsonNull, log["createdBy"])
        assertEquals(JsonPrimitive("Watered"), log["kind"])
        assertEquals(JsonPrimitive(watered), log["plantId"])
        assertEquals(JsonPrimitive(today.toString()), log["occurredOn"])
        assertEquals(JsonNull, log["deletedAt"])
        assertEquals(id(9001), round.snapshot.days[0].wateredId)
        assertEquals(1, round.snapshot.pos)

        round.back()
        round.water()

        val undone = record("careLogs", 9001)
        assertEquals(before + 1, rawKind("careLogs").size)
        assertNotNull((undone["deletedAt"] as? JsonPrimitive)?.takeIf { it.isString })
        assertEquals(undone["updatedAt"], undone["deletedAt"])
        assertNull(round.snapshot.days[0].wateredId)
        assertEquals(0, round.snapshot.pos)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun aStoredCareLogKeepsAnUnknownFieldThroughAnUndo() = runBlocking {
        rooms()
        plant(2, "Beta", kitchen)
        plant(3, "Gamma", kitchen)
        store.put(
            "careLogs",
            """{"id":"${id(800)}","plantId":"${id(2)}","occurredOn":"$today","kind":"Watered","futureField":"keep",""" +
                """"createdAt":"2026-12-17T08:00:00.0000000+00:00","updatedAt":"2026-12-17T08:00:00.0000000+00:00"}""",
        )
        val round = loaded(RoundRequest.Room(id(kitchen)))
        // Beta is done already, so the round begins at Gamma
        assertEquals(id(800), round.snapshot.days[0].wateredId)
        assertEquals(1, round.snapshot.pos)

        round.back()
        round.water()

        val log = record("careLogs", 800)
        assertEquals(JsonPrimitive("keep"), log["futureField"])
        assertEquals(JsonPrimitive("2026-12-17T12:00:00+00:00"), log["deletedAt"])
        assertEquals(log["updatedAt"], log["deletedAt"])
        assertNull(round.snapshot.days[0].wateredId)
    }

    @Test
    fun aDifferentReadingEditsTheSameRecord() = runBlocking {
        rooms()
        plant(2, "Beta", kitchen)
        plant(3, "Gamma", kitchen)
        val round = loaded(RoundRequest.Room(id(kitchen)))

        round.reading(4)
        assertEquals(JsonPrimitive(4), record("careLogs", 9001)["moisture"])
        assertEquals(4, round.snapshot.days[0].reading?.value)

        round.reading(7)

        val readings = rawKind("careLogs").filter { it["kind"] == JsonPrimitive("MoistureReading") }
        assertEquals(1, readings.size)
        assertEquals(JsonPrimitive(7), readings[0]["moisture"])
        assertEquals(7, round.snapshot.days[0].reading?.value)
        // It doesn't move on, and the same reading again writes nothing
        assertEquals(0, round.snapshot.pos)
        val stored = store.find(RecordKey(space, "careLogs", id(9001)))
        round.reading(7)
        assertEquals(stored, store.find(RecordKey(space, "careLogs", id(9001))))
        assertTrue(failures.isEmpty())
    }

    @Test
    fun theLastAnswerAndTheDailyReminderAreSavedTogetherBeforeSyncStarts() = runBlocking {
        rooms()
        plant(1, "Alpha", kitchen)
        var locked = false
        var full = true
        var notifications = 0
        val checked = object : RecordStore by store {
            override suspend fun <T> withPullLock(block: suspend () -> T): T = store.withPullLock {
                locked = true
                try {
                    block()
                } finally {
                    locked = false
                }
            }

            override suspend fun saveLocal(records: List<RawRecord>) {
                assertTrue(locked)
                assertEquals(listOf("timeline", "putOffs", "putOffs"), records.map { it.key.kind })
                if (full) error("Disk full")
                store.saveLocal(records)
            }
        }
        val round = RoundSession(checked, RoundRequest.Room(id(kitchen), daily = true), clock, { zone }, "en",
            saved = {
                assertFalse(locked)
                notifications++
            })
        round.load()
        round.lookedOver()
        assertNotNull(round.snapshot.failure)
        assertFalse(round.snapshot.done)
        assertTrue(rawKind("timeline").isEmpty())
        assertTrue(rawKind("putOffs").isEmpty())
        assertEquals(0, notifications)

        full = false
        round.lookedOver()
        assertTrue(round.snapshot.done)
        assertEquals(1, rawKind("timeline").size)
        assertEquals(
            setOf(JsonPrimitive(PutOffs.DAILY_ROUND), JsonPrimitive(PutOffs.water(id(1), day(-20)))),
            rawKind("putOffs").map { it["key"] }.toSet(),
        )
        assertEquals(1, notifications)
    }

    @Test
    fun lookedOverOnADuePlantWritesAnEntryAndWaitsForTheReminder() = runBlocking {
        rooms()
        plant(1, "Alpha", living)
        plant(4, "Delta", living)
        val round = loaded(RoundRequest.Due)
        val guess = round.snapshot.cards[0].guess!!
        val key = PutOffs.water(id(1), guess.lastWatered)
        assertEquals("water:${id(1)}:${day(-20)}", key)

        round.lookedOver()

        val entry = record("timeline", 9001)
        assertEquals(JsonPrimitive("LookedOver"), entry["event"])
        assertEquals(JsonPrimitive(id(1)), entry["subjectId"])
        val wait = store.find(RecordKey(space, "putOffs", PutOffs.id(key)))!!.data
        assertEquals(JsonPrimitive(key), wait["key"])
        // Not dry yet: the reminder waits a fraction of the usual time, and says nothing about watering
        assertEquals(JsonPrimitive(day(maxOf(1, Math.round(guess.usualDays!! / 4.0).toInt())).toString()), wait["until"])
        assertEquals(id(9001), round.snapshot.days[0].lookedOverId)
        assertEquals(1, round.snapshot.pos)

        // Taking it back also takes back the wait: the plant is due on Today again
        round.back()
        round.lookedOver()

        assertNotNull((record("timeline", 9001)["deletedAt"] as? JsonPrimitive)?.takeIf { it.isString })
        assertEquals(JsonPrimitive(today.toString()), store.find(RecordKey(space, "putOffs", PutOffs.id(key)))!!.data["until"])
        assertNull(round.snapshot.days[0].lookedOverId)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun lookedOverOnAMeterPlantWithAReadingTodayWaitsForNothing() = runBlocking {
        rooms()
        plant(1, "Alpha", living)
        // Dry at 2 between two waterings, so the plant goes by its meter
        store.put(
            "careLogs",
            """{"id":"${id(801)}","plantId":"${id(1)}","occurredOn":"${day(-22)}","kind":"MoistureReading","moisture":2}""",
        )
        val round = loaded(RoundRequest.Due)
        assertEquals(WateringMode.Meter, round.snapshot.cards[0].guess!!.mode)
        assertTrue(round.snapshot.cards[0].dueNow)

        round.reading(6)
        round.lookedOver()

        assertEquals(1, rawKind("timeline").size)
        assertTrue(rawKind("putOffs").isEmpty())
        assertTrue(failures.isEmpty())
    }

    @Test
    fun restoringAfterSkippingKeepsTheCardAndTheDailyRoundIsFinishedOnlyOnce() = runBlocking {
        fourInTheKitchen()
        val request = RoundRequest.Room(id(kitchen), daily = true)
        val first = loaded(request)
        first.skip()
        first.water()
        val next = session(request)
        next.load(keep = id(3), visit = RoundProgress(today.toString(), false, null))
        assertEquals(2, next.snapshot.pos)
        assertTrue(rawKind("putOffs").isEmpty())
        next.skip()
        next.skip()
        assertTrue(next.snapshot.done)
        val writes = made
        val review = session(request)
        review.load(keep = id(3), visit = RoundProgress(today.toString(), true, null))
        assertEquals(listOf(0, 2, 3), review.snapshot.queue)
        assertEquals(1, review.snapshot.pos)
        review.skip()
        review.skip()
        assertTrue(review.snapshot.done)
        assertEquals(writes, made)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun aDailyRoomRoundIsPutOffUntilTomorrowOnceAtTheEnd() = runBlocking {
        rooms()
        plant(2, "Beta", kitchen)
        plant(3, "Gamma", kitchen)
        val round = loaded(RoundRequest.Room(id(kitchen), daily = true))

        round.skip()
        assertTrue(rawKind("putOffs").isEmpty())
        round.skip()

        assertTrue(round.snapshot.done)
        val key = RecordKey(space, "putOffs", PutOffs.id(PutOffs.DAILY_ROUND))
        val put = store.find(key)!!
        assertEquals(JsonPrimitive(day(1).toString()), put.data["until"])

        // Going through the skipped again and reaching the end is not another put-off
        round.goThroughSkipped()
        round.skip()
        round.skip()
        assertTrue(round.snapshot.done)
        assertEquals(put, store.find(key))
        assertEquals(1, rawKind("putOffs").size)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun aDueRoundAndAnEmptyDailyRoundWriteNoPutOff() = runBlocking {
        rooms()
        plant(1, "Alpha", living)
        val due = loaded(RoundRequest.Due)
        due.skip()
        assertTrue(due.snapshot.done)
        assertTrue(rawKind("putOffs").isEmpty())

        // Nothing to go round is not the end of a round
        val empty = loaded(RoundRequest.Room(id(kitchen), daily = true))
        assertEquals(RoundPhase.Empty, empty.snapshot.phase)
        assertTrue(rawKind("putOffs").isEmpty())
    }

    @Test
    fun theEndCountsWhatWasDoneAndGoesThroughWhatWasSkipped() = runBlocking {
        rooms()
        plant(1, "Alpha", kitchen)
        plant(2, "Beta", kitchen)
        plant(3, "Gamma", kitchen)
        val round = loaded(RoundRequest.Room(id(kitchen)))

        round.water()
        round.lookedOver()
        round.skip()

        assertTrue(round.snapshot.done)
        val summary = GoingRound.summarise(round.snapshot.days)
        assertEquals(1, summary.watered)
        assertEquals(1, summary.lookedOver)
        assertEquals(1, summary.skipped)

        round.goThroughSkipped()

        assertFalse(round.snapshot.done)
        assertEquals(listOf(2), round.snapshot.queue)
        assertEquals(0, round.snapshot.pos)
        assertEquals(id(3), round.snapshot.cards[round.snapshot.index!!].subject.id)
        // Back and Skip stay inside what is left
        round.back()
        assertEquals(0, round.snapshot.pos)
        round.skip()
        assertTrue(round.snapshot.done)
    }

    @Test
    fun aWriteThatFailsShowsTheTypeAndLeavesTheCard() = runBlocking {
        rooms()
        plant(2, "Beta", kitchen)
        plant(3, "Gamma", kitchen)
        store.put(
            "careLogs",
            """{"id":"${id(800)}","plantId":"${id(2)}","occurredOn":"$today","kind":"Watered"}""",
        )
        // An edit finds the record gone
        val failing = object : RecordStore by store {
            override suspend fun find(key: RecordKey): RawRecord? = if (key.id == id(800)) null else store.find(key)
        }
        val round = RoundSession(failing, RoundRequest.Room(id(kitchen)), clock, { zone }, "en", failed = { failures += it })
        round.load()
        round.back()

        round.water()

        assertEquals("RecordGoneException", round.snapshot.failure)
        assertFalse(round.snapshot.busy)
        assertEquals(0, round.snapshot.pos)
        assertEquals(id(800), round.snapshot.days[0].wateredId)
        assertEquals(listOf("RecordGoneException"), failures.map { it.javaClass.simpleName })

        // The next answer starts clean
        round.skip()
        assertNull(round.snapshot.failure)
    }

    /** Alpha in Living is due, and gets its feed with the watering. */
    private suspend fun alphaWithAFeed() {
        rooms()
        store.put("products", """{"id":"${id(60)}","name":"Fertiliser"}""")
        store.put(
            "feeds",
            """{"id":"${id(61)}","name":"Aroid feed","products":[{"productId":"${id(60)}","name":"Fertiliser","amount":2}]}""",
        )
        store.put("plants", """{"id":"${id(1)}","nickname":"Alpha","placeId":"${id(living)}","wateringFeedId":"${id(61)}"}""")
        store.weeklyWatering(plant = 1)
    }

    private suspend fun loggedToday() = rawKind("careLogs")
        .filter { it["occurredOn"] == JsonPrimitive(today.toString()) && it["deletedAt"].let { at -> at == null || at == JsonNull } }
        .map { (it["kind"] as JsonPrimitive).content }

    @Test
    fun aPotThatBecomesSelfWateringRedrawsTheRoundBeforeRecordingADifferentKind() = runBlocking {
        rooms()
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","placeId":"${id(kitchen)}","innerPotId":"${id(70)}"}""")
        store.put("pots", """{"id":"${id(70)}"}""")
        val round = loaded(RoundRequest.Room(id(kitchen)))
        store.put("pots", """{"id":"${id(70)}","selfWatering":"Wick"}""")

        round.water()
        assertTrue(rawKind("careLogs").isEmpty())
        assertEquals(app.stikling.core.care.WateringForm.Reservoir, round.snapshot.cards.single().form)
        round.water()
        assertEquals(listOf("ToppedUp"), loggedToday())
        assertTrue(failures.isEmpty())
    }

    @Test
    fun wateringDoesNotLogARecipeRemovedOnAnotherDeviceWhileTheCardWasOpen() = runBlocking {
        alphaWithAFeed()
        val round = loaded(RoundRequest.Due)
        store.put("feeds", """{"id":"${id(61)}","deletedAt":"${clock.now()}"}""")

        round.water()

        assertNull(round.snapshot.failure)
        assertEquals(listOf("Watered"), loggedToday())
    }

    @Test
    fun takingBackAWateringAlsoTakesBackTheFeedLoggedWithIt() = runBlocking {
        alphaWithAFeed()
        // A second plant, so the round goes on to another card instead of ending
        plant(4, "Delta", living)
        val round = loaded(RoundRequest.Due)
        round.water()
        assertEquals(listOf("Watered", "Fertilised"), loggedToday())

        round.back()
        round.water()

        assertEquals(emptyList<String>(), loggedToday())
        assertNull(round.snapshot.days[0].wateredId)
        assertTrue(failures.isEmpty())
    }

    private class MovingClock(var moment: Instant) : Clock {
        override fun now() = moment
    }

    private suspend fun dailyKitchenRound(moving: Clock): RoundSession {
        rooms()
        plant(2, "Beta", kitchen)
        plant(3, "Gamma", kitchen)
        return RoundSession(
            store, RoundRequest.Room(id(kitchen), daily = true), moving, { zone }, "en",
            newId = { id(9000 + ++made) }, failed = { failures += it },
        ).also { it.load() }
    }

    @Test
    fun returningFromTheCameraAfterMidnightKeepsThePlantAndReloadsTodaysCards() = runBlocking {
        val moving = MovingClock(Instant.parse("2026-12-17T23:59:00Z"))
        val round = dailyKitchenRound(moving)
        suspend fun careLogs() = rawKind("careLogs").associateBy { it.getValue("id") }
        val prior = careLogs()
        val wateredPlant = round.snapshot.cards[round.snapshot.index!!].subject.id
        round.water()
        val afterWater = careLogs()
        val newIds = afterWater.keys - prior.keys
        assertEquals(1, newIds.size)
        assertEquals(prior, afterWater - newIds)
        val watering = afterWater.getValue(newIds.single())
        assertEquals(JsonPrimitive(wateredPlant), watering["plantId"])
        assertEquals(JsonPrimitive(today.toString()), watering["occurredOn"])
        assertEquals(JsonPrimitive("Watered"), watering["kind"])
        val openPlant = round.snapshot.cards[round.snapshot.index!!].subject.id
        assertNotNull(round.snapshot.days[0].wateredId)
        moving.moment = Instant.parse("2026-12-18T00:01:00Z")
        plant(4, "New plant", kitchen)
        store.put("photos", """{"id":"${id(80)}","subjectType":"Plant","subjectId":"$openPlant","takenAt":"${moving.now()}"}""")
        // The new arrival brings its own historical waterings. Returning a photo must not touch any of them.
        val beforeReturn = careLogs()
        val photosBeforeReturn = rawKind("photos")
        assertEquals(1, photosBeforeReturn.size)
        assertTrue(rawKind("putOffs").isEmpty())
        round.photosAdded(openPlant)

        val fresh = RoundSession(store, RoundRequest.Room(id(kitchen), daily = true), moving, { zone }, "en").also { it.load() }
        assertEquals(day(1), round.snapshot.today)
        assertEquals(ids(fresh), ids(round))
        assertEquals(openPlant, round.snapshot.cards[round.snapshot.index!!].subject.id)
        assertEquals(id(80), round.snapshot.covers[openPlant])
        assertEquals(photosBeforeReturn, rawKind("photos"))
        assertTrue(round.snapshot.days.none { it.wateredId != null })
        assertEquals(beforeReturn, careLogs())
        assertTrue(rawKind("putOffs").isEmpty())
    }

    @Test
    fun backOnANewDayDoesNotDisplayYesterdaysCheckmarksOrFinishTheRound() = runBlocking {
        val moving = MovingClock(Instant.parse("2026-12-17T23:59:00Z"))
        val round = dailyKitchenRound(moving)
        round.water()
        val second = round.snapshot.cards[round.snapshot.index!!].subject.id
        assertNotNull(round.snapshot.days[0].wateredId)

        moving.moment = Instant.parse("2026-12-18T00:01:00Z")
        round.back()

        assertEquals(day(1), round.snapshot.today)
        assertEquals(second, round.snapshot.cards[round.snapshot.index!!].subject.id)
        assertTrue(round.snapshot.days.none { it.wateredId != null })
        assertTrue(rawKind("putOffs").isEmpty())
        round.back()
        assertEquals(0, round.snapshot.pos)
    }

    @Test
    fun midnightWhileWaitingForThePullLockRebuildsTheCardsNotOnlyTheirDates() = runBlocking {
        val moving = MovingClock(Instant.parse("2026-12-17T23:59:00Z"))
        rooms()
        plant(2, "Beta", kitchen)
        var atMidnight = false
        val delayed = object : RecordStore by store {
            override suspend fun <T> withPullLock(block: suspend () -> T): T {
                if (atMidnight) {
                    atMidnight = false
                    moving.moment = Instant.parse("2026-12-18T00:01:00Z")
                    plant(3, "Gamma", kitchen)
                }
                return store.withPullLock(block)
            }
        }
        val round = RoundSession(delayed, RoundRequest.Room(id(kitchen), daily = true), moving, { zone }, "en")
        round.load()
        assertEquals(listOf(id(2)), ids(round))
        atMidnight = true
        round.skip()
        assertEquals(day(1), round.snapshot.today)
        assertEquals(listOf(id(2), id(3)), ids(round))
        assertEquals(0, round.snapshot.pos)
        assertTrue(rawKind("putOffs").isEmpty())
    }

    @Test
    fun midnightWhileChangingHandFilterRebuildsTheDayWithoutHidingTodaysCards() = runBlocking {
        val moving = MovingClock(Instant.parse("2026-12-17T23:59:00Z"))
        rooms()
        store.put("plants", """{"id":"${id(2)}","nickname":"Beta","placeId":"${id(kitchen)}","needsAHand":["Heavy"]}""")
        var atMidnight = false
        var savedDay: String? = null
        val delayed = object : RecordStore by store {
            override suspend fun <T> withPullLock(block: suspend () -> T): T {
                if (atMidnight) {
                    atMidnight = false
                    moving.moment = Instant.parse("2026-12-18T00:01:00Z")
                    plant(3, "Gamma", kitchen)
                }
                return store.withPullLock(block)
            }
        }
        val request = RoundRequest.Room(id(kitchen), daily = true)
        val round = RoundSession(delayed, request, moving, { zone }, "en", failed = { failures += it },
            handDay = { savedDay }, saveHandDay = { savedDay = it })
        round.load()
        assertEquals(listOf(id(2)), ids(round))
        atMidnight = true
        round.leaveOutHand(true)
        round.refreshIfNewDay()

        val fresh = RoundSession(store, request, moving, { zone }, "en").also { it.load() }
        assertEquals(day(1), round.snapshot.today)
        assertEquals(ids(fresh), ids(round))
        assertEquals(fresh.snapshot.queue, round.snapshot.queue)
        assertFalse(round.snapshot.leaveOutHand)
        assertFalse(round.snapshot.done)
        assertEquals(null, savedDay)
        assertTrue(rawKind("putOffs").isEmpty())
        assertTrue(rawKind("careLogs").none { it["occurredOn"] == JsonPrimitive(day(1).toString()) })
        assertTrue(failures.isEmpty())
    }

    @Test
    fun midnightAfterSavedWateringReopensTodaysRoundWithoutReplayingTheAnswer() = runBlocking {
        val moving = MovingClock(Instant.parse("2026-12-17T23:59:00Z"))
        rooms()
        store.put("plants", """{"id":"${id(2)}","nickname":"Beta","placeId":"${id(kitchen)}"}""")
        var afterSave = false
        var notifications = 0
        val delayed = object : RecordStore by store {
            override suspend fun <T> withPullLock(block: suspend () -> T): T {
                val result = store.withPullLock(block)
                if (afterSave) {
                    afterSave = false
                    moving.moment = Instant.parse("2026-12-18T00:01:00Z")
                    store.put("plants", """{"id":"${id(3)}","nickname":"Gamma","placeId":"${id(kitchen)}"}""")
                }
                return result
            }
        }
        val request = RoundRequest.Room(id(kitchen), daily = true)
        val round = RoundSession(delayed, request, moving, { zone }, "en", failed = { failures += it },
            saved = { notifications++ })
        round.load()
        assertEquals(listOf(id(2)), ids(round))
        afterSave = true
        round.water()
        round.refreshIfNewDay()

        val fresh = RoundSession(store, request, moving, { zone }, "en").also { it.load() }
        assertEquals(day(1), round.snapshot.today)
        assertEquals(ids(fresh), ids(round))
        assertEquals(fresh.snapshot.queue, round.snapshot.queue)
        assertFalse(round.snapshot.done)
        assertTrue(round.snapshot.days.none { it.wateredId != null })
        val log = rawKind("careLogs").single()
        assertEquals(JsonPrimitive(today.toString()), log["occurredOn"])
        assertEquals(JsonPrimitive(id(2)), log["plantId"])
        assertEquals(JsonPrimitive(day(1).toString()), rawKind("putOffs").single()["until"])
        assertEquals(1, notifications)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun aSkipAfterMidnightWorksOutTheNewDayFirstAndPutsNothingOff() = runBlocking {
        val moving = MovingClock(Instant.parse("2026-12-17T23:59:00Z"))
        val round = dailyKitchenRound(moving)
        round.skip()

        moving.moment = Instant.parse("2026-12-18T00:01:00Z")
        round.skip()

        assertFalse(round.snapshot.done)
        assertEquals(day(1), round.snapshot.today)
        assertTrue(rawKind("putOffs").isEmpty())
        assertTrue(failures.isEmpty())
    }

    @Test
    fun finishingTheDailyRoundAgainOnANewDayPutsItOffForThatDayToo() = runBlocking {
        val moving = MovingClock(Instant.parse("2026-12-17T12:00:00Z"))
        val round = dailyKitchenRound(moving)
        round.skip()
        round.skip()
        assertTrue(round.snapshot.done)
        round.goThroughSkipped()

        moving.moment = Instant.parse("2026-12-18T12:00:00Z")
        // The first tap on the new day works the round out again, and the ones after it finish it
        round.skip()
        round.skip()
        round.skip()

        assertTrue(round.snapshot.done)
        val wait = store.find(RecordKey(space, "putOffs", PutOffs.id(PutOffs.DAILY_ROUND)))!!.data
        assertEquals(JsonPrimitive(day(2).toString()), wait["until"])
        assertTrue(failures.isEmpty())
    }

    @Test
    fun aPlantMovedOutOfTheRoomByAPullLeavesTheRoomRound() = runBlocking {
        fourInTheKitchen()
        val (over, pull) = pulling("""{"id":"${id(1)}","nickname":"A","placeId":"${id(living)}","updatedAt":"${clock.now()}"}""")
        val round = roundOf(over)

        pull()
        round.water()

        assertEquals(listOf("B", "C", "D"), round.snapshot.cards.map { it.name })
        assertEquals(0, round.snapshot.pos)
        assertTrue(rawKind("careLogs").none { it["occurredOn"] == JsonPrimitive(today.toString()) })
        assertTrue(failures.isEmpty())
    }

    @Test
    fun skipOnAPlantDeletedByAPullTakesItOffTheRoundAndDoesNotCountIt() = runBlocking {
        fourInTheKitchen()
        val (over, pull) = pulling(
            """{"id":"${id(1)}","nickname":"A","placeId":"${id(kitchen)}","updatedAt":"${clock.now()}","deletedAt":"${clock.now()}"}""",
        )
        val round = roundOf(over)

        pull()
        round.skip()

        assertEquals(listOf("B", "C", "D"), round.snapshot.cards.map { it.name })
        assertEquals(0, round.snapshot.pos)
        assertTrue(failures.isEmpty())
    }

    private suspend fun putOffUntil(key: String) =
        store.find(RecordKey(space, "putOffs", PutOffs.id(key)))!!.data["until"]

    @Test
    fun takingBackLookedOverInALaterVisitAlsoEndsTheWaitItStarted() = runBlocking {
        rooms()
        plant(1, "Alpha", living)
        plant(4, "Delta", living)
        val first = loaded(RoundRequest.Room(id(living)))
        val key = PutOffs.water(id(1), first.snapshot.cards[0].guess!!.lastWatered)
        first.lookedOver()
        assertFalse(putOffUntil(key) == JsonPrimitive(today.toString()))

        // Android made the screen again, so nothing from the first visit is left in memory
        val later = loaded(RoundRequest.Room(id(living)))
        later.back()
        later.lookedOver()

        assertEquals(JsonPrimitive(today.toString()), putOffUntil(key))
        assertTrue(failures.isEmpty())
    }

    @Test
    fun takingBackLookedOverInALaterVisitEndsAWaitThatWasDatedByAFastClock() = runBlocking {
        rooms()
        plant(1, "Alpha", living)
        plant(4, "Delta", living)
        val key = PutOffs.water(id(1), loaded(RoundRequest.Room(id(living))).snapshot.cards[0].guess!!.lastWatered)
        // An earlier wait that is over, from a device whose clock was hours ahead
        store.put(
            "putOffs",
            """{"id":"${PutOffs.id(key)}","key":"$key","until":"$today","updatedAt":"${clock.now() + 5.hours}"}""",
        )
        loaded(RoundRequest.Room(id(living))).lookedOver()
        assertFalse(putOffUntil(key) == JsonPrimitive(today.toString()))

        val later = loaded(RoundRequest.Room(id(living)))
        later.back()
        later.lookedOver()

        assertEquals(JsonPrimitive(today.toString()), putOffUntil(key))
        assertTrue(failures.isEmpty())
    }

    @Test
    fun takingBackLookedOverLeavesAWaitThatWasStartedSomeOtherTime() = runBlocking {
        rooms()
        plant(1, "Alpha", living)
        plant(4, "Delta", living)
        val key = PutOffs.water(id(1), loaded(RoundRequest.Room(id(living))).snapshot.cards[0].guess!!.lastWatered)
        // Not yet was tapped on Today an hour before the plant was looked over, without a wait of its own
        store.put(
            "putOffs",
            """{"id":"${PutOffs.id(key)}","key":"$key","until":"${day(3)}","updatedAt":"2026-12-17T11:00:00.0000000+00:00"}""",
        )
        store.put(
            "timeline",
            """{"id":"${id(70)}","subjectType":"Plant","subjectId":"${id(1)}","kind":"Change","event":"LookedOver",""" +
                """"occurredAt":"2026-12-17T12:00:00.0000000+00:00","createdAt":"2026-12-17T12:00:00.0000000+00:00"}""",
        )
        val round = loaded(RoundRequest.Room(id(living)))
        round.back()
        assertEquals(id(70), round.snapshot.days[0].lookedOverId)

        round.lookedOver()

        assertNull(round.snapshot.days[0].lookedOverId)
        assertEquals(JsonPrimitive(day(3).toString()), putOffUntil(key))
        assertTrue(failures.isEmpty())
    }

    @Test
    fun aCardHasTheCoverOfItsPlantOrCuttingAndKeepsUpWithAPull() = runBlocking {
        rooms()
        store.put("plants", """{"id":"${id(1)}","nickname":"A","placeId":"${id(kitchen)}","coverPhotoId":"${id(80)}","updatedAt":"$stamp"}""")
        store.put("plants", """{"id":"${id(2)}","nickname":"B","placeId":"${id(kitchen)}"}""")
        store.put("propagations", """{"id":"${id(3)}","nickname":"C","placeId":"${id(kitchen)}"}""")
        store.put(
            "photos",
            """{"id":"${id(80)}","subjectType":"Plant","subjectId":"${id(1)}","takenAt":"${day(-9)}T10:00:00Z"}""",
            """{"id":"${id(81)}","subjectType":"Plant","subjectId":"${id(1)}","takenAt":"${day(-1)}T10:00:00Z"}""",
            """{"id":"${id(82)}","subjectType":"Propagation","subjectId":"${id(3)}","takenAt":"${day(-1)}T10:00:00Z"}""",
        )
        val (over, pull) = pulling(
            """{"id":"${id(1)}","nickname":"A2","placeId":"${id(kitchen)}","coverPhotoId":"${id(81)}","updatedAt":"${clock.now()}"}""",
        )
        val round = roundOf(over)
        assertEquals(mapOf(id(1) to id(80), id(3) to id(82)), round.snapshot.covers)

        while (round.snapshot.cards[round.snapshot.index!!].subject.id != id(1)) round.skip()
        pull()
        round.lookedOver()
        assertEquals(id(81), round.snapshot.covers[id(1)])
        assertEquals(id(82), round.snapshot.covers[id(3)])
    }

    @Test
    fun photosThatCanNotBeReadNeverStopTheRound() = runBlocking {
        fourInTheKitchen()
        val round = roundOf(object : RecordStore by store {
            // Today's own reading comes first, and only the covers after it fail here
            var timelines = 0
            override suspend fun list(space: app.stikling.core.storage.RecordSpace, kind: String): List<RawRecord> {
                if (kind == "timeline") timelines++
                if (kind == "photos" && timelines > 1) throw java.io.IOException()
                return store.list(space, kind)
            }
        })
        assertEquals(RoundPhase.Round, round.snapshot.phase)
        assertTrue(round.snapshot.covers.isEmpty())
        round.lookedOver()
        assertEquals(1, round.snapshot.pos)
        assertNull(round.snapshot.failure)
    }

    /** Looks a plant over, lets [change] rewrite the wait that started, and takes it back in a later visit. */
    private suspend fun takenBackAfter(change: (JsonObject) -> Map<String, JsonElement>): Pair<JsonObject, JsonObject> {
        rooms()
        plant(1, "Alpha", living)
        plant(4, "Delta", living)
        val first = loaded(RoundRequest.Room(id(living)))
        val key = RecordKey(space, "putOffs", PutOffs.id(PutOffs.water(id(1), first.snapshot.cards[0].guess!!.lastWatered)))
        first.lookedOver()
        val changed = JsonObject(change(store.find(key)!!.data))
        store.saveLocal(listOf(RawRecord.read(space, "putOffs", changed.toString())))

        val later = loaded(RoundRequest.Room(id(living)))
        later.back()
        later.lookedOver()
        assertTrue(failures.isEmpty())
        return changed to store.find(key)!!.data
    }

    @Test
    fun aWaitWhoseDayIsSpelledAnotherWayIsTakenBackToo() = runBlocking {
        val (_, after) = takenBackAfter { it - "until" + ("Until" to it.getValue("until")) }

        assertEquals(JsonPrimitive(today.toString()), after.webField("until"))
    }

    @Test
    fun aWaitRemovedUnderAnotherSpellingIsNotSavedAgain() = runBlocking {
        val (before, after) = takenBackAfter { it + ("DeletedAt" to JsonPrimitive("2026-12-17T11:00:00Z")) }

        assertEquals(before, after)
    }
}
