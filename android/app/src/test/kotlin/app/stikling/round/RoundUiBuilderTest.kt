package app.stikling.round

import app.stikling.core.model.Plant
import app.stikling.core.care.CareKind
import app.stikling.core.care.CareLog
import app.stikling.core.care.MoistureReading
import app.stikling.core.care.WateringForm
import app.stikling.core.care.WateringGuess
import app.stikling.core.care.WateringMode
import app.stikling.core.today.RoundCard
import app.stikling.core.today.RoundDay
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import app.stikling.today.TodayRecords.wateringReminderOn
import app.stikling.today.TodayRecords.weeklyWatering
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoundUiBuilderTest {
    private val store = MemoryRecordStore()
    private val clock = object : Clock {
        override fun now(): Instant = TodayRecords.now
    }
    private var made = 0

    private suspend fun seed() {
        store.wateringReminderOn()
        store.put("places", """{"id":"${id(50)}","name":"Kitchen"}""", """{"id":"${id(52)}","name":"Living"}""")
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","genus":"nephrolepis","placeId":"${id(52)}"}""")
        store.put("plants", """{"id":"${id(3)}","nickname":"Gamma","placeId":"${id(50)}"}""")
        store.put("plants", """{"id":"${id(4)}","genus":"monstera","species":"deliciosa","placeId":"${id(52)}"}""")
        store.weeklyWatering(plant = 1)
        store.weeklyWatering(plant = 3)
        store.weeklyWatering(plant = 4)
    }

    private suspend fun round(request: RoundRequest, language: String = "en"): Pair<RoundSession, RoundUiBuilder> {
        val resources = RuntimeEnvironment.getApplication().resources
        val session = RoundSession(store, request, clock, { TimeZone.UTC }, language, newId = { id(9000 + ++made) })
        session.load()
        return session to RoundUiBuilder(resources, language, request)
    }

    @Test
    fun theFirstCardHasItsNameLinesAndHeading() = runBlocking {
        seed()
        val (session, builder) = round(RoundRequest.Due)

        val going = builder.build(session.snapshot) as RoundUi.Going

        assertEquals("Due for water", going.title)
        assertEquals("1 of 3", going.position)
        assertEquals(0, going.step)
        assertEquals(3, going.total)
        assertFalse(going.canGoBack)
        assertEquals("Kitchen", going.heading)
        assertFalse(going.busy)
        assertNull(going.status)
        val card = going.card
        assertEquals(id(3), card.key)
        assertEquals("Gamma", card.name)
        assertFalse(card.italicName)
        assertNull(card.species)
        assertEquals(listOf("watered 20 days ago", "Usually watered about every 7 days, it's been 20 days"), card.lines)
        assertEquals("Gamma, watered 20 days ago, Usually watered about every 7 days, it's been 20 days", card.description)
        assertTrue(card.showReadings)
        assertEquals("Watered", card.waterLabel)
        assertFalse(card.watered)
        assertFalse(card.lookedOver)
    }

    @Test
    fun theDueLineSaysTheUsualPaceOrWhatTheMeterTells() {
        val day = LocalDate(2026, 12, 22)
        fun guess(
            form: WateringForm, usual: Int = 10, mode: WateringMode = WateringMode.Interval, checkIn: Int = 0,
            reading: MoistureReading? = null, longer: Boolean = false,
        ) = WateringGuess(form, mode, null, 37, usual, 5, 0, day.plus(checkIn, DateTimeUnit.DAY), reading, longer, longer)
        val resources = RuntimeEnvironment.getApplication().resources
        fun line(guess: WateringGuess) = RoundUiBuilder(resources, "en", RoundRequest.Due).dueLine(guess, day)
        val three = MoistureReading(3, LocalDate(2026, 12, 20), 2)

        assertEquals("Usually watered about every 10 days, it's been 37 days", line(guess(WateringForm.TopWatered)))
        assertEquals("Usually watered about every day, it's been 37 days", line(guess(WateringForm.TopWatered, usual = 1)))
        assertEquals("The reservoir usually lasts about 10 days, it's been 37 days", line(guess(WateringForm.Reservoir)))
        assertEquals(
            "The water is usually topped up about every 10 days, it's been 37 days · Longer now the days are shorter.",
            line(guess(WateringForm.InWater, longer = true)),
        )
        val meter = { checkIn: Int, reading: MoistureReading? ->
            line(guess(WateringForm.TopWatered, mode = WateringMode.Meter, checkIn = checkIn, reading = reading))
        }
        assertEquals("Probably dry by now, check with the meter", meter(-2, null))
        assertEquals("Probably dry by now, check with the meter, last reading 3, 2 days ago", meter(0, three))
        assertEquals("Probably dry tomorrow, last reading 3, 2 days ago", meter(1, three))
        assertEquals("Probably dry in 4 days, last reading 3, 2 days ago", meter(4, three))
    }

    @Test
    fun aNicknameHasTheBotanicalNameUnderItAndAHeadingOnlyWhenItChanges() = runBlocking {
        seed()
        val (session, builder) = round(RoundRequest.Due)
        session.skip()

        val fern = builder.build(session.snapshot) as RoundUi.Going

        // Living comes after the Kitchen, so its first card has the heading
        assertEquals("Living", fern.heading)
        assertEquals("Fern", fern.card.name)
        assertEquals("Nephrolepis", fern.card.species)
        assertFalse(fern.card.italicName)
        assertTrue(fern.canGoBack)

        session.skip()
        val monstera = builder.build(session.snapshot) as RoundUi.Going

        // Same room as the card before, no heading; named by its botanical name, in italic
        assertNull(monstera.heading)
        assertEquals("Monstera deliciosa", monstera.card.name)
        assertTrue(monstera.card.italicName)
        assertNull(monstera.card.species)
    }

    @Test
    fun theEndShowsTheTilesAndWhatWasSkipped() = runBlocking {
        seed()
        val (session, builder) = round(RoundRequest.Due)

        session.water()
        session.reading(5)
        session.skip()
        session.skip()
        val done = builder.build(session.snapshot) as RoundUi.Done

        assertEquals("All done", done.title)
        // A reading counts as logged, so only the Monstera was skipped
        assertEquals(listOf(RoundTile(1, "Watered"), RoundTile(1, "Skipped")), done.tiles)
        assertEquals("1 reading", done.meta)
        assertEquals("Go through the 1 skipped", done.goThroughSkipped)

        session.goThroughSkipped()
        val again = builder.build(session.snapshot) as RoundUi.Going
        assertEquals("1 of 1", again.position)
        assertEquals("Monstera deliciosa", again.card.name)
    }

    @Test
    fun aWateredCardIsMarkedAndHasTheReadingToday() = runBlocking {
        seed()
        val (session, builder) = round(RoundRequest.Due)

        session.reading(4)
        val card = (builder.build(session.snapshot) as RoundUi.Going).card
        assertEquals(4, card.reading)
        assertEquals(listOf("watered 20 days ago · reads 4", "Usually watered about every 7 days, it's been 20 days"), card.lines)

        session.water()
        session.back()
        val watered = (builder.build(session.snapshot) as RoundUi.Going).card
        // Watered today, so the due line is gone
        assertTrue(watered.watered)
        assertEquals(listOf("watered today · reads 4"), watered.lines)
    }

    @Test
    fun theLastReadingIsNotRepeatedWhenTheDueLineNamesIt() {
        val day = LocalDate(2026, 12, 22)
        val plant = Plant(id = id(1), nickname = "Fern")
        val reading = MoistureReading(4, LocalDate(2026, 12, 20), 2)
        val guess = WateringGuess(
            WateringForm.TopWatered, WateringMode.Meter, LocalDate(2026, 12, 13), 9, 7, 1, 0, day, reading, false, false,
        )
        val card = RoundCard(plant, "Fern", null, WateringForm.TopWatered, guess, true, false)
        val snapshot = RoundSnapshot(
            phase = RoundPhase.Round,
            cards = listOf(card),
            days = listOf(RoundDay(null, null, null, false)),
            careLogs = listOf(
                CareLog(id(101), plant.id, LocalDate(2026, 12, 13), CareKind.Watered),
                CareLog(id(102), plant.id, reading.on, CareKind.MoistureReading, reading.value),
            ),
            queue = listOf(0),
            today = day,
        )
        val builder = RoundUiBuilder(RuntimeEnvironment.getApplication().resources, "en", RoundRequest.Due)

        val due = (builder.build(snapshot) as RoundUi.Going).card
        assertEquals(
            listOf("watered 9 days ago", "Probably dry by now, check with the meter, last reading 4, 2 days ago"),
            due.lines,
        )
        assertEquals("Fern, watered 9 days ago, Probably dry by now, check with the meter, last reading 4, 2 days ago", due.description)

        val notDue = (builder.build(snapshot.copy(cards = listOf(card.copy(dueNow = false)))) as RoundUi.Going).card
        assertEquals(listOf("watered 9 days ago · last reading 4, 2 days ago"), notDue.lines)
    }

    @Test
    fun aRoomRoundIsTitledWithTheRoomAndTheEmptyAndGoneMessagesAreTheWebs() = runBlocking {
        seed()
        val room = RoundRequest.Room(id(50))
        val (session, builder) = round(room)
        session.skip()
        val done = builder.build(session.snapshot) as RoundUi.Done
        assertEquals("Kitchen done", done.title)

        store.put("places", """{"id":"${id(60)}","name":"Attic"}""")
        val (attic, atticBuilder) = round(RoundRequest.Room(id(60)))
        assertEquals(
            RoundUi.Empty("Attic", "Nothing in Attic to go round yet. Plants and propagations you put here show up in its round."),
            atticBuilder.build(attic.snapshot),
        )

        val (gone, goneBuilder) = round(RoundRequest.Room(id(99)))
        assertEquals(
            RoundUi.Empty("Going round", "This room isn't there any more."),
            goneBuilder.build(gone.snapshot),
        )
        val (nothing, nothingBuilder) = round(RoundRequest.Next)
        assertEquals(
            RoundUi.Empty("Next round", "Nothing is waiting for the next round."),
            nothingBuilder.build(nothing.snapshot),
        )
    }

    @Test
    fun backPlaceNameFollowsTheOriginalRoomOrSpotThroughTheLiveRoundAndRestoreInBothLanguages() = runBlocking {
        seed()
        store.put("places", """{"id":"${id(51)}","name":"Windowsill","roomId":"${id(50)}"}""")
        store.put("plants", """{"id":"${id(5)}","nickname":"Pothos","placeId":"${id(51)}"}""")
        store.weeklyWatering(plant = 5)
        for (language in listOf("en", "da")) {
            RuntimeEnvironment.setQualifiers(language)
            for ((start, name) in listOf(null to "Kitchen", id(51) to "Kitchen / Windowsill")) {
                val opened = RoundRequest.Room(id(50), start = start, origin = RoomRoundOrigin.Map)
                val restored = checkNotNull(RoundRequest.restore(opened.save()))
                val (session, builder) = round(restored, language)
                val going = builder.build(session.snapshot) as RoundUi.Going
                assertEquals(name, going.backPlaceName)
                assertEquals(2, going.total)
                if (start != null) assertEquals(id(5), going.card.key)
                session.skip()
                assertEquals(name, builder.build(session.snapshot).backPlaceName)
                session.skip()
                assertEquals(name, (builder.build(session.snapshot) as RoundUi.Done).backPlaceName)
            }
            val spot = RoundRequest.Room(id(51), origin = RoomRoundOrigin.RoomPage)
            val (spotSession, spotBuilder) = round(checkNotNull(RoundRequest.restore(spot.save())), language)
            val single = spotBuilder.build(spotSession.snapshot) as RoundUi.Going
            assertEquals(1, single.total)
            assertEquals(id(5), single.card.key)
            assertEquals("Kitchen / Windowsill", single.backPlaceName)
            spotSession.skip()
            assertEquals("Kitchen / Windowsill", (spotBuilder.build(spotSession.snapshot) as RoundUi.Done).backPlaceName)
            val (daily, builder) = round(RoundRequest.Room(id(50), daily = true), language)
            assertNull(builder.build(daily.snapshot).backPlaceName)
        }
    }

    @Test
    fun emptyMapRoundsDoNotLoseTheirNamedOrigin() = runBlocking {
        seed()
        store.put("places", """{"id":"${id(60)}","name":"Attic"}""",
            """{"id":"${id(61)}","name":"Shelf","roomId":"${id(60)}"}""")
        for ((start, name) in listOf(null to "Attic", id(61) to "Attic / Shelf")) {
            val (session, builder) = round(RoundRequest.Room(id(60), start = start, origin = RoomRoundOrigin.Map))
            assertEquals(name, (builder.build(session.snapshot) as RoundUi.Empty).backPlaceName)
        }
    }

    @Test
    fun theTextsAreDanishInDanish() = runBlocking {
        seed()
        RuntimeEnvironment.setQualifiers("da")
        val (session, builder) = round(RoundRequest.Due, "da")

        val going = builder.build(session.snapshot) as RoundUi.Going

        assertEquals("Kan trænge til vand", going.title)
        assertEquals("1 af 3", going.position)
        assertEquals("Vandet", going.card.waterLabel)
        assertEquals("vandet for 20 dage siden", going.card.lines[0])
    }

    @Test
    fun theRoundStartsAtTheFirstCardWithNothingLogged() = runBlocking {
        seed()
        // A reading is a log, so a visit started again begins after it
        store.put(
            "careLogs",
            """{"id":"${id(801)}","plantId":"${id(3)}","occurredOn":"${TodayRecords.today}","kind":"MoistureReading","moisture":6}""",
        )
        val (session, builder) = round(RoundRequest.Due)

        val going = builder.build(session.snapshot) as RoundUi.Going

        assertEquals("2 of 3", going.position)
        assertEquals("Fern", going.card.name)
    }

    @Test
    fun aFailedSaveIsSaidInPlainWordsWithoutATechnicalName() = runBlocking {
        seed()
        val (session, builder) = round(RoundRequest.Due)
        val going = builder.build(session.snapshot.copy(failure = "SerializationException")) as RoundUi.Going

        assertEquals("Couldn't save that. Try again.", going.status)

        val done = builder.build(session.snapshot.copy(pos = 3, failure = "SerializationException")) as RoundUi.Done
        assertEquals("Couldn't save that. Try again.", done.status)

        val one = OnePlantUiBuilder(RuntimeEnvironment.getApplication().resources).build(
            OnePlantSnapshot(
                phase = OnePlantPhase.Plant, plant = session.snapshot.cards[0].subject as Plant,
                form = WateringForm.TopWatered, failure = "SerializationException",
            ),
        ) as OnePlantUi.Showing
        assertEquals("Couldn't save that. Try again.", one.status)
    }
}
