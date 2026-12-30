package app.stikling.today

import app.stikling.R
import app.stikling.core.storage.MainSpaces
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayLoader
import app.stikling.core.today.TodaySections
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.monstera
import app.stikling.today.TodayRecords.put
import app.stikling.today.TodayRecords.wateringReminderOn
import app.stikling.today.TodayRecords.weeklyWatering
import kotlin.time.measureTimedValue
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TodayUiBuilderTest {
    private val store = MemoryRecordStore()

    private suspend fun build(): TodayUi {
        val resources = RuntimeEnvironment.getApplication().resources
        val language = resources.getString(R.string.today_language)
        val data = TodayLoader(store, MainSpaces.person).load(MainSpaces.collection, TodayRecords.today, TimeZone.UTC)
        val sections = TodaySections.forDay(data, TodayRecords.today, TimeZone.UTC, TodayRecords.now, language)
        return TodayUiBuilder(resources, language).build(data, sections)
    }

    private suspend fun ready() = build() as TodayUi.Ready

    private fun TodayUi.Ready.section(key: String) = todo.single { it.key == key }

    @Test fun placementCountUsesTheOldRoomThroughItsSpotAndOnlyAnEditorSeesIt() = runBlocking {
        val day = kotlinx.datetime.LocalDate(2026, 12, 29)
        val old = "10000000-0000-4000-8000-000000000001"
        val spot = "10000000-0000-4000-8000-000000000002"
        val other = "10000000-0000-4000-8000-000000000003"
        val data = app.stikling.core.today.TodayData(
            places = app.stikling.core.today.Places(listOf(
                app.stikling.core.model.Place(id = old, name = "Previous", leftOn = day),
                app.stikling.core.model.Place(id = spot, name = "Shelf", roomId = old),
                app.stikling.core.model.Place(id = other, name = "Here"),
            )),
            plants = listOf(
                app.stikling.core.model.Plant("10000000-0000-4000-8000-000000000004", placeId = spot),
                app.stikling.core.model.Plant("10000000-0000-4000-8000-000000000005", placeId = old, livesElsewhere = true),
                app.stikling.core.model.Plant("10000000-0000-4000-8000-000000000006", placeId = other),
            ),
            propagations = listOf(app.stikling.core.model.Propagation("10000000-0000-4000-8000-000000000007", placeId = old)),
        )
        val sections = TodaySections.forDay(data, day, TimeZone.UTC)
        val builder = TodayUiBuilder(RuntimeEnvironment.getApplication().resources, "en")
        for (role in app.stikling.core.sync.CollectionRole.entries) {
            val result = builder.build(data, sections, role = role) as TodayUi.Ready
            assertEquals(if (role == app.stikling.core.sync.CollectionRole.Editor) 2 else 0, result.stillToPlace)
        }
    }

    @Test
    fun onlyEditorsGetTheSeasonalStocktakeAndNeverOnAnEasyDay() = runBlocking {
        val day = LocalDate(2027, 3, 5)
        store.put("plants", monstera())
        store.saveLocal(listOf(RawRecord.read(MainSpaces.person, "settings",
            """{"id":"$SETTINGS_ID","stocktakeReminder":true}""")))
        val resources = RuntimeEnvironment.getApplication().resources
        val language = resources.getString(R.string.today_language)
        val data = TodayLoader(store, MainSpaces.person).load(MainSpaces.collection, day, TimeZone.UTC)
        val sections = TodaySections.forDay(data, day, TimeZone.UTC, language = language)
        assertTrue(sections.stocktakeShows)
        fun board(role: CollectionRole, sectionsShown: TodaySections = sections) =
            TodayUiBuilder(resources, language).build(data, sectionsShown, role = role) as TodayUi.Ready
        assertTrue(board(CollectionRole.Editor).todo.any { it.key == "stocktake" })
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            assertTrue(board(role).todo.none { it.key == "stocktake" })
        }
        assertTrue(board(CollectionRole.Editor, sections.easyDayOnly()).todo.none { it.key == "stocktake" })
    }

    @Test
    fun anEmptyStoreIsTheFirstRun() = runBlocking {
        assertEquals(TodayUi.FirstRun("Thursday 17 December"), build())
    }

    @Test
    fun onlyDeletedRecordsAreStillTheFirstRun() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","deletedAt":"2026-12-01T10:00:00Z"}""")
        assertTrue(build() is TodayUi.FirstRun)
    }

    @Test
    fun onlyUnreadableRecordsAreNotTheFirstRun() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","medium":"Nothing"}""")
        assertTrue(build() is TodayUi.Failed)
    }

    @Test
    fun unreadableRecordsLeaveTheRestOfTheDayAndAreCounted() = runBlocking {
        store.wateringReminderOn()
        store.put("plants", monstera(), """{"id":"${id(2)}","medium":"Nothing"}""")
        store.weeklyWatering()
        store.put("careLogs", """{"id":"${id(3)}","plantId":"${id(1)}","occurredOn":"${day(-1)}","kind":"Sung"}""")

        val ui = ready()

        assertEquals("1 plant · 0 propagations going", ui.counts)
        assertEquals("20 days ago", ui.section("water").rows.single().meta)
        assertTrue(ui.unreadable!!.startsWith("2 records"))
    }

    @Test
    fun aPlantDueForWaterIsUnderWater() = runBlocking {
        store.wateringReminderOn()
        store.put("plants", monstera())
        store.weeklyWatering()

        val ui = ready()

        assertEquals("1 plant · 0 propagations going", ui.counts)
        val water = ui.section("water")
        assertEquals("Water", water.heading)
        val row = water.rows.single()
        assertEquals("Monstera deliciosa", row.name)
        assertTrue(row.italicName)
        assertEquals("20 days ago", row.meta)
        assertEquals(ThumbKind.Plant, row.thumb.kind)
        assertEquals("Monstera deliciosa, 20 days ago", row.description)
    }

    @Test
    fun aPestCaseDueSaysWhenInAlert() = runBlocking {
        store.put("plants", monstera())
        store.put(
            "pestCases",
            """{"id":"${id(2)}","pest":"Thrips","startedOn":"${day(-10)}","scope":"PickedPlants",""" +
                """"plantIds":["${id(1)}"],"intervalDays":4}""",
        )
        store.put(
            "pestTreatments",
            """{"id":"${id(3)}","caseId":"${id(2)}","kind":"Treated","occurredOn":"${day(-4)}"}""",
        )

        val section = ready().section("pestTreatments")

        assertEquals("Treatment due", section.heading)
        val row = section.rows.single()
        assertEquals("Thrips", row.name)
        assertEquals("due today", row.alertMeta)
        assertEquals("1 plant", row.meta)
        assertEquals("Thrips, due today, 1 plant", row.description)
    }

    @Test
    fun onlyEditorsAreToldHowToStartAPropagation() = runBlocking {
        store.put("plants", monstera())
        val day = LocalDate(2026, 12, 17)
        val resources = RuntimeEnvironment.getApplication().resources
        val data = TodayLoader(store, MainSpaces.person).load(MainSpaces.collection, day, TimeZone.UTC)
        val sections = TodaySections.forDay(data, day, TimeZone.UTC)
        fun empty(role: CollectionRole) =
            (TodayUiBuilder(resources, "en").build(data, sections, role = role) as TodayUi.Ready).worthALook!!.empty
        assertTrue(empty(CollectionRole.Editor)!!.contains("Start a propagation"))
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            assertEquals("No propagations on the go.", empty(role))
        }
    }

    @Test
    fun aPropagationGoingIsWorthALookWithItsDays() = runBlocking {
        store.put(
            "propagations",
            """{"id":"${id(1)}","genus":"monstera","species":"deliciosa","startedOn":"${day(-24)}",""" +
                """"type":"Cutting","medium":"Water","stage":"Rooting"}""",
        )

        val ui = ready()

        assertEquals("0 plants · 1 propagation going", ui.counts)
        val row = ui.worthALook!!.rows.single()
        assertEquals("Cutting of Monstera deliciosa", row.name)
        assertEquals("Rooting", row.badge)
        assertEquals("1× cutting · Water · no notes yet", row.meta)
        assertEquals(Thumb(ThumbKind.Propagation, 24), row.thumb)
        assertNull(ui.worthALook.empty)
    }

    @Test
    fun anAwayStretchAsksForNothing() = runBlocking {
        store.wateringReminderOn()
        store.put("plants", monstera())
        store.weeklyWatering()
        store.put("awayStretches", """{"id":"${id(2)}","from":"${day(-2)}","until":"${day(5)}","kind":"Away"}""")

        val ui = ready()

        val away = ui.away!!
        assertEquals("You're away", away.label)
        assertEquals("5 days to go", away.daysToGo)
        assertEquals("Tue 15 Dec", away.from)
        assertEquals("back Tue 22 Dec", away.until)
        assertEquals("15 December to 22 December, today is day 3 of 7, 1 visit", away.barDescription)
        assertEquals(2.5f / 7, away.progress, 0.001f)
        assertEquals(emptyList<SectionUi>(), ui.todo)
        assertNull(ui.worthALook)
    }

    @Test
    fun changeOpensTheStretchItIsStoredAs() = runBlocking {
        store.put("plants", monstera())
        store.put("awayStretches",
            """{"id":"${id(2)}","Id":"${id(3)}","from":"${day(-2)}","until":"${day(5)}","kind":"Away"}""",
            """{"id":"${id(3)}","from":"${day(20)}","until":"${day(25)}","kind":"Away"}""")

        assertEquals(id(2), ready().away!!.stretchId)
    }

    @Test
    fun theDayBackHasThePanelInPlaceOfTheWaterAndWorthALook() = runBlocking {
        store.put(
            "plants",
            """{"id":"${id(1)}","nickname":"Fern","attention":{"reason":"Brown tips","since":"${day(-5)}"}}""",
        )
        store.put("awayStretches", """{"id":"${id(2)}","from":"${day(-7)}","until":"$TODAY","kind":"Away"}""")

        val ui = ready()

        val back = ui.back!!
        assertEquals("Welcome back", back.title)
        assertTrue(back.lead.startsWith("7 days away. "))
        assertEquals("Flagged: Brown tips · 5 days ago", back.rows.single().meta)
        assertNotNull(ui.section("attention"))
        assertEquals("plant:${id(1)}", ui.section("attention").rows.single().open)
        assertNull(ui.worthALook)
    }

    @Test
    fun careFromAnIntervalAndAWaterChangeAreListed() = runBlocking {
        store.put("plants", monstera())
        store.put(
            "careIntervals",
            """{"id":"${id(2)}","kind":"Fertilised","every":2,"unit":"Weeks","startsOn":"${day(-60)}"}""",
        )
        store.put(
            "careLogs",
            """{"id":"${id(3)}","plantId":"${id(1)}","occurredOn":"${day(-30)}","kind":"Fertilised"}""",
        )
        store.put(
            "propagations",
            """{"id":"${id(4)}","nickname":"Jar","startedOn":"${day(-12)}","medium":"Water","waterChangeDays":7}""",
        )

        val ui = ready()

        assertTrue(ui.showWeek)
        val row = ui.section("care").care.single().rows.single()
        assertEquals("last 30 days ago", row.meta)
        assertEquals("${row.name}, Fertilise · last 30 days ago", row.description)
        val change = ui.section("changeWater").rows.single()
        assertEquals("Jar", change.name)
        assertEquals("propagation:${id(4)}", change.open)
        assertEquals("Water not changed yet", change.meta)
        assertEquals(12, change.thumb.days)
    }

    @Test
    @Config(qualifiers = "da")
    fun theTextFollowsDanish() = runBlocking {
        store.wateringReminderOn()
        store.put("plants", monstera())
        store.weeklyWatering()

        val ui = ready()

        assertEquals("torsdag den 17. december", ui.date)
        assertEquals("1 plante · 0 stiklinger i gang", ui.counts)
        val water = ui.section("water")
        assertEquals("Vand", water.heading)
        assertEquals("for 20 dage siden", water.rows.single().meta)
    }

    @Test
    fun aLargeCollectionIsBuiltInOneGo() = runBlocking {
        store.wateringReminderOn()
        store.put("plants", *(1..3000).map(::monstera).toTypedArray())
        store.put(
            "timeline",
            *(1..3000).map {
                """{"id":"${id(10_000 + it)}","subjectId":"${id(it)}","subjectType":"Plant","kind":"Note",""" +
                    """"occurredAt":"${day(-20)}T10:00:00Z"}"""
            }.toTypedArray(),
        )
        store.put(
            "careLogs",
            *(1..3000).flatMap { plant ->
                (0..3).map {
                    """{"id":"${id(100_000 + plant * 10 + it)}","plantId":"${id(plant)}",""" +
                        """"occurredOn":"${day(-20 - it * 7)}","kind":"Watered"}"""
                }
            }.toTypedArray(),
        )

        val (ui, took) = measureTimedValue { ready() }

        println("Today with 3000 plants took $took")
        assertEquals(3000, ui.section("water").rows.size)
        assertTrue("Today took $took", took.inWholeMilliseconds < 5000)
    }

    private companion object {
        val TODAY = TodayRecords.today.toString()
    }
}
