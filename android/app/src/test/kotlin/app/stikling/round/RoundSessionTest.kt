package app.stikling.round

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.sync.CollectionRole
import app.stikling.core.care.WateringMode
import app.stikling.core.storage.JsonEdit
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
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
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
        store, request, clock, zone, "en",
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

    @Test
    fun aSinglePlantCanBeCheckedAndWateredWithoutAReminder() = runBlocking {
        store.put("plants", TodayRecords.monstera(), """{"id":"${id(2)}","nickname":"Fern","future":{"kept":true}}""")
        val request = RoundRequest.One(id(2))
        assertEquals(request, RoundRequest.restore(request.save()))
        val plants = rawKind("plants")
        val round = loaded(request)
        assertEquals(listOf(id(2)), ids(round))
        round.reading(3)
        val again = loaded(request)
        assertEquals(0, again.snapshot.index)
        again.reading(4)
        again.water()
        assertTrue(again.snapshot.done)
        assertEquals(JsonPrimitive(4), record("careLogs", 9001)["moisture"])
        assertEquals(JsonPrimitive("Watered"), record("careLogs", 9002)["kind"])
        assertTrue(rawKind("careLogs").all { it["plantId"] == JsonPrimitive(id(2)) })
        assertEquals(plants, rawKind("plants"))
        assertTrue(failures.isEmpty())
    }

    @Test
    fun aPlantThatLeavesJustBeforeTheWriteLockCannotBeWatered() = runBlocking {
        val stamp = "2026-12-17T10:00:00Z"
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","updatedAt":"$stamp"}""")
        val gone = TodayRecords.record("plants", """{"id":"${id(1)}","status":"GivenAway","updatedAt":"${clock.now()}"}""")
        val pulling = object : RecordStore by store {
            override suspend fun <T> withPullLock(block: suspend () -> T): T {
                store.saveFromServer(listOf(ServerCopy(gone, stamp)))
                return store.withPullLock(block)
            }
        }
        val round = RoundSession(pulling, RoundRequest.One(id(1)), clock, zone, "en")
        round.load()
        assertEquals(0, round.snapshot.index)
        round.water()
        assertEquals(RoundPhase.Empty, round.snapshot.phase)
        assertTrue(rawKind("careLogs").isEmpty())
    }

    @Test
    fun aHelperCannotAnswerEvenASingleCard() = runBlocking {
        val active = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Helper)
        store.saveLocal(listOf(TodayRecords.record("plants", TodayRecords.monstera(), active.space)))
        val round = RoundSession(store, RoundRequest.One(id(1)), clock, zone, "en", active = active)
        round.load()
        round.lookedOver()
        assertNotNull(round.snapshot.failure)
        assertTrue(store.list(active.space, "timeline").isEmpty())
    }

    @Test
    fun leaveOutHandSavesOnlyTheDayAndKeepsHiddenPlantsOutOfSkipped() = runBlocking {
        rooms()
        store.put("plants", """{"id":"${id(1)}","placeId":"${id(kitchen)}","nickname":"A","needsAHand":["Heavy"]}""")
        plant(2, "B", kitchen)
        val plants = rawKind("plants")
        var savedDay: String? = day(-1).toString()
        suspend fun open() = RoundSession(store, RoundRequest.Room(id(kitchen)), clock, zone, "en",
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
        val round = RoundSession(racing, RoundRequest.Due, clock, zone, "en")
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
        val round = RoundSession(store, RoundRequest.Room(id(kitchen)), clock, zone, "en",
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
        assertEquals(JsonPrimitive("2026-12-17T12:00:00.0000000+00:00"), log["deletedAt"])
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
            override suspend fun edit(key: RecordKey, edits: List<JsonEdit>): RawRecord? = null
        }
        val round = RoundSession(failing, RoundRequest.Room(id(kitchen)), clock, zone, "en", failed = { failures += it })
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
}
