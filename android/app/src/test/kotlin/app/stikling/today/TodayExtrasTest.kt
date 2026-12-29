package app.stikling.today

import app.stikling.R
import app.stikling.core.sync.CollectionRole
import app.stikling.core.care.AwayKind
import app.stikling.core.care.AwayStretch
import app.stikling.core.care.CareKind
import app.stikling.core.model.Attention
import app.stikling.core.model.CareInterval
import app.stikling.core.model.FloweringMark
import app.stikling.core.model.FloweringStage
import app.stikling.core.model.LooseDate
import app.stikling.core.model.PestCase
import app.stikling.core.model.PestTreatment
import app.stikling.core.model.Place
import app.stikling.core.model.PlanStep
import app.stikling.core.model.Plant
import app.stikling.core.model.Pollen
import app.stikling.core.model.PollenStorage
import app.stikling.core.model.Problem
import app.stikling.core.model.Promise
import app.stikling.core.model.PromiseOf
import app.stikling.core.model.Propagation
import app.stikling.core.model.PropagationStage
import app.stikling.core.model.SitterSheet
import app.stikling.core.model.UserSettings
import app.stikling.core.model.VisitPattern
import app.stikling.core.today.Places
import app.stikling.core.today.TodayData
import app.stikling.core.today.TodaySections
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.today
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

internal fun TodayData.ready(role: CollectionRole = CollectionRole.Editor): TodayUi.Ready {
    val resources = RuntimeEnvironment.getApplication().resources
    val language = resources.getString(R.string.today_language)
    val sections = TodaySections.forDay(this, today, TimeZone.UTC, TodayRecords.now, language)
    return TodayUiBuilder(resources, language).build(this, sections, role = role) as TodayUi.Ready
}

internal fun careData(count: Int) = TodayData(
    plants = (1..count).map { Plant("p$it", nickname = "Fern $it") },
    careIntervals = listOf(
        CareInterval("feed", startsOn = day(-15)),
        CareInterval("turn", kind = CareKind.Rotated, startsOn = day(-13)),
    ),
)

internal fun flowerData() = TodayData(
    plants = listOf(Plant("p", nickname = "Mint", genus = "Hoya")),
    floweringMarks = listOf(FloweringMark("m", "p", FloweringStage.InFlower, LooseDate(day(-1).toString()))),
    pollen = listOf(
        Pollen("old", fromName = "Rose", genus = "Hoya", collectedOn = day(-3), keptIn = PollenStorage.Freezer),
        Pollen("new", fromName = "Snow", genus = "Hoya", collectedOn = today),
    ),
    settings = UserSettings(promisesOnToday = true),
    propagations = listOf(
        Propagation("jar", nickname = "Jar", stage = PropagationStage.Rooted, startedOn = day(-20),
            initialCount = 5, splitOffCount = 2, pottedUpCount = 1),
    ),
    promises = listOf(Promise("reserved", PromiseOf.Propagation, "jar", to = "Kim")),
)

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TodayExtrasTest {
    private val data = flowerData().let { flowers ->
        flowers.copy(
            plants = listOf(flowers.plants.single().copy(
                needsAHand = listOf("Heavy", " heavy "), attention = Attention("Pale", day(-3)),
            )),
            problems = listOf(Problem("problem", "p", day(-12), today, signs = listOf("YellowLeaves", "Drooping"))),
            pestCases = listOf(PestCase("case", startedOn = day(-10), planSteps = listOf(PlanStep("step")),
                planName = "Neem", planStartedOn = day(-10))),
            pestTreatments = listOf(PestTreatment("log", "case", planStepId = "step", occurredOn = day(-5))),
            stretches = listOf(AwayStretch("trip", day(1), day(8))),
        )
    }

    private fun TodayUi.Ready.row(key: String) = todo.single { it.key == key }.rows.single()

    @Test
    fun floweringLinksToThePlantForEveryoneButOnlyEditorsCanStartWithItsMatchingPollen() {
        val editor = data.ready().row("flowers")
        assertEquals("plant:p", editor.open)
        assertEquals("breeding:crosses/new?pod=p&stored=new", editor.recordCross)
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            val reader = data.ready(role).row("flowers")
            assertEquals("plant:p", reader.open)
            assertNull(reader.recordCross)
        }
    }

    @Test
    fun eachRowUsesTheDetailsOfItsOwnRecords() {
        val ui = data.ready()
        assertTrue(ui.upcoming!!.startsWith("Away from Friday 18 December."))
        assertTrue(ui.row("planDone").meta.startsWith("Done with Neem · "))
        assertEquals("needs a hand: heavy", ui.row("attention").details.single())
        assertEquals("Yellow leaves, drooping · 12 days", ui.row("lookAgain").details.single())
        assertEquals("In flower", ui.row("flowers").meta)
        assertEquals(listOf("Pollen from Snow. Collected today", "Pollen from Rose. Collected 3 days ago · freezer"),
            ui.row("flowers").details)
        assertEquals("promises", ui.todo.last().key)
        assertEquals("Reserved for Kim, rooted, ready to hand over", ui.row("promises").details.single())
        assertEquals("3× cutting · Water · no notes yet", ui.worthALook!!.rows.single().meta)
    }

    @Test
    @Config(qualifiers = "da-rDK")
    fun theDetailsFollowDanish() {
        val ui = data.ready()
        assertTrue(ui.upcoming!!.startsWith("Ude fra og med fredag den 18. december."))
        assertTrue(ui.row("planDone").meta.startsWith("Færdig med Neem · "))
        assertEquals("kræver en ekstra hånd: heavy", ui.row("attention").details.single())
        assertEquals("Gule blade, hængende · 12 dage", ui.row("lookAgain").details.single())
        assertEquals("I blomst", ui.row("flowers").meta)
        assertEquals("Pollen fra Rose. Samlet for 3 dage siden · fryser", ui.row("flowers").details.last())
        assertEquals("Reserveret til Kim, har slået rødder og er klar til at blive afleveret",
            ui.row("promises").details.single())
        assertEquals("3× stikling · Vand · ingen noter endnu", ui.worthALook!!.rows.single().meta)
        assertEquals("15. december til 21. december, i dag er dag 3 af 6, 2 besøg", onTrip().away!!.barDescription)
    }

    private fun onTrip(kind: AwayKind = AwayKind.Away) = data.copy(
        stretches = listOf(AwayStretch("trip", day(-2), day(4), kind)),
        sitterSheet = SitterSheet(visits = VisitPattern.EveryTwoDays),
    ).ready()

    @Test
    fun visitsAreCentredOnTheDaysOfTheTripAndQuietTimeHasNone() {
        val ui = onTrip()
        assertNull(ui.upcoming)
        assertTrue(ui.todo.isEmpty())
        assertEquals(listOf(2.5f / 6, 4.5f / 6), ui.away!!.visits)
        assertEquals("15 December to 21 December, today is day 3 of 6, 2 visits", ui.away.barDescription)
        assertTrue(onTrip(AwayKind.Quiet).away!!.visits.isEmpty())
    }

    @Test
    fun tripsAndOptionalSectionsStayHiddenWhenTheyDoNotApply() {
        assertFalse(data.copy(settings = UserSettings()).ready().todo.any { it.key == "promises" })
        val easy = data.copy(settings = data.settings.copy(easyDay = today)).ready()
        assertNull(easy.upcoming)
        assertNull(easy.worthALook)
        val back = data.copy(stretches = listOf(AwayStretch("trip", day(-7), today))).ready()
        assertTrue(back.back != null)
        for (ui in listOf(easy, back)) {
            assertFalse(ui.todo.any { it.key == "flowers" || it.key == "promises" })
        }
    }

    @Test
    fun eachCareGroupPreviewsFiveAndCanShowTheRest() {
        fun section(size: Int) = careData(size).ready().todo.single { it.key == "care" }
        assertFalse(section(5).care.single().hasMore)
        val care = section(7)
        for (group in care.care + care.careComing) {
            assertTrue(group.hasMore)
            assertEquals(5, group.shown(expanded = false).size)
            assertEquals(7, group.shown(expanded = true).size)
        }
    }

    @Test
    fun whatAPlantToleratesIsInTheUnitThePersonReads() {
        val data = TodayData(
            plants = listOf(Plant("p", nickname = "Lemon", placeId = "out", lowestTemperature = 2.5)),
            places = Places(listOf(Place("out", "Patio", outdoors = true))),
            settings = UserSettings(firstFrost = "12-22"),
        )
        val resources = RuntimeEnvironment.getApplication().resources
        val sections = TodaySections.forDay(data, today, TimeZone.UTC, TodayRecords.now, "en")
        fun meta(fahrenheit: Boolean) = (TodayUiBuilder(resources, "en").build(data, sections, fahrenheit = fahrenheit) as TodayUi.Ready)
            .todo.single { it.key == "bringIn" }.rows.single().description
        assertTrue(meta(false), meta(false).contains("2.5 °C"))
        assertTrue(meta(true), meta(true).contains("36.5 °F"))
    }
}
