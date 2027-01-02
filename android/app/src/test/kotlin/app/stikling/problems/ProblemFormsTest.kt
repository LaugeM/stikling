package app.stikling.problems

import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.stikling.R
import app.stikling.core.storage.MainSpaces
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.problems.ProblemRecords.collection
import app.stikling.reminders.ReminderNotification
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import java.time.LocalDate
import java.time.Year
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Every form of pests and problems asks before what was changed on it is dropped. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProblemFormsTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication

    private val question = "Leave without saving?"

    @Before
    fun seed() {
        runBlocking {
            val store = app.records.open()
            store.collection()
            store.put(
                "treatmentPlans",
                """{"id":"${id(610)}","name":"Rounds","steps":[{"id":"${id(611)}","daysAfter":0,"what":"Spray"}]}""",
                """{"id":"${id(612)}","name":"Soak","steps":[{"id":"${id(613)}","daysAfter":0,"what":"Dip"}]}""",
            )
            // One that follows a plan, for moving its step, and one that is only watched, for finding some again
            store.put(
                "pestCases",
                """{"id":"${id(702)}","pest":"Aphids","startedOn":"${day(-3)}","status":"Active","scope":"PickedPlants","plantIds":["${ProblemRecords.fig}"],"foundOnPlantIds":["${ProblemRecords.fig}"],"intervalDays":7,"planName":"Rounds","planStartedOn":"${day(-3)}","planSteps":[{"id":"${id(7020)}","daysAfter":0,"what":"Spray"},{"id":"${id(7021)}","daysAfter":30,"what":"Rinse"}]}""",
                """{"id":"${id(703)}","pest":"Scale","startedOn":"${day(-20)}","status":"Monitoring","scope":"PickedPlants","plantIds":["${ProblemRecords.fig}"],"foundOnPlantIds":["${ProblemRecords.fig}"],"intervalDays":7}""",
            )
        }
        ui.activityRule.scenario.recreate()
    }

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun await(what: SemanticsMatcher) = ui.waitUntil("Shows ${what.description}", 20_000) {
        shadowOf(Looper.getMainLooper()).idle()
        ui.onAllNodes(what).fetchSemanticsNodes().isNotEmpty()
    }
    private fun await(text: String) = await(hasText(text))
    private fun button(text: String) = hasText(text) and hasClickAction()
    private fun tap(text: String) = ui.onNode(button(text)).performScrollTo().performClick()
    private fun box(label: String) = ui.onNode(hasSetTextAction() and hasText(label))
    private fun type(label: String, text: String) = box(label).performScrollTo().performTextInput(text)
    private fun typed(label: String, text: String) { box(label).assertTextContains(text) }
    private fun chip(text: String) = ui.onNode(button(text))
    private fun tick(name: String) = ui.onNode(hasText(name) and isToggleable())
    private fun noQuestion() = ui.onNodeWithText(question).assertDoesNotExist()
    private fun answer(button: String) = ui.onNodeWithText(button).performClick()
    private fun tapTab(name: String) =
        ui.onNode(hasText(name) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()

    private fun back() { tap("Back") }
    private fun cancel() { tap("Cancel") }
    private fun systemBack() { ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() } }
    private fun todayTab() { tapTab("Today") }
    private fun widget() {
        val open = Intent.makeMainActivity(ComponentName(app, MainActivity::class.java))
            .putExtra(ReminderNotification.EXTRA_OPEN_TODAY, true)
        ui.activityRule.scenario.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, open) }
    }

    private fun turn() {
        ui.activityRule.scenario.recreate()
        await(button("Cancel"))
    }

    private fun list() {
        tapTab("More")
        await("Pests and problems")
        tap("Pests and problems")
        await("Thrips")
    }

    private fun case(pest: String) {
        list()
        tap(pest)
        await("Delete case")
    }

    private fun problem() {
        list()
        ui.onNodeWithText("Yellow leaves", substring = true).performScrollTo().performClick()
        await("What happened")
    }

    private fun aForm() = await(button("Cancel"))

    private fun treat() { case("Thrips"); tap("Log treatment"); aForm() }

    private fun plantPage() {
        await(hasScrollToNodeAction())
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Something's wrong"))
    }

    private fun report() {
        problem()
        tap("Fern")
        plantPage()
        ui.onNodeWithText("Something's wrong").performClick()
        aForm()
    }

    /** Picks another day in the calendar of the one date button on the form, by typing it. */
    private fun pickDay(day: LocalDate) {
        ui.onNode(hasText(Year.now().toString(), substring = true) and hasClickAction()).performScrollTo().performClick()
        ui.onNodeWithContentDescription("Switch to text input mode").performClick()
        ui.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
            .performTextReplacement(day.format(DateTimeFormatter.ofPattern("ddMMyyyy")))
        ui.onNodeWithText("OK").performClick()
    }

    /**
     * [reach] opens the form from any tab, [change] changes something on it and [kept] looks that it is still so.
     * [save] stores it and waits for what comes after.
     */
    private fun asksOnlyAfterAChange(reach: () -> Unit, change: () -> Unit, kept: () -> Unit, save: () -> Unit) {
        val ways = listOf(::back, ::cancel, ::systemBack, ::todayTab, ::widget)
        for (way in ways) {
            reach()
            way()
            noQuestion()
            // Also later, the form that was left is not asked about
            todayTab()
            noQuestion()
        }

        fun asksAndStays() {
            for (way in ways) {
                way()
                await(question)
                answer("Keep editing")
                kept()
            }
        }
        reach()
        change()
        asksAndStays()
        turn()
        kept()
        asksAndStays()

        for (way in ways) {
            way()
            await(question)
            answer("Leave")
            todayTab()
            noQuestion()
            reach()
            change()
        }

        save()
        noQuestion()
        widget()
        noQuestion()
    }

    @Test
    fun anImportedKnownSignStaysSelectedOnRotationAndCanBeRemoved() {
        runBlocking {
            app.records.open().put("problems", """{"id":"${ProblemRecords.yellow}","subjectId":"${ProblemRecords.fern}",
                "startedOn":"${day(-5)}","signs":["0"," BrownTips ","FutureSign"],"futureInfo":"keep"}""")
        }
        problem()
        tap("Change what you saw")
        chip("Yellow leaves").assertIsSelected()
        tap("Yellow leaves")
        turn()
        chip("Brown or crispy tips").assertIsSelected()
        tap("Save")
        await("What happened")
        val row = runBlocking { app.records.open().list(MainSpaces.collection, "problems").single() }
        assertEquals("""["FutureSign","BrownTips"]""", row.data["signs"].toString())
        assertEquals("\"keep\"", row.data["futureInfo"].toString())
    }

    @Test
    fun aTreatment() = asksOnlyAfterAChange(
        ::treat,
        change = { type("What you used", "Soap spray") },
        kept = { typed("What you used", "Soap spray") },
        save = { tap("Log treatment"); await("Delete case") },
    )

    @Test
    fun aTrapCount() = asksOnlyAfterAChange(
        reach = { case("Thrips"); tap("Count trap"); aForm() },
        change = { type("On the trap", "3") },
        kept = { typed("On the trap", "3") },
        save = { tap("Log count"); await("Delete case") },
    )

    @Test
    fun aPlanToFollow() = asksOnlyAfterAChange(
        reach = { case("Thrips"); tap("Follow a plan"); aForm() },
        change = { tap("Soak") },
        kept = { chip("Soak").assertIsSelected() },
        save = { tap("Start the plan"); await("Delete case") },
    )

    @Test
    fun aStepToMove() = asksOnlyAfterAChange(
        reach = { case("Aphids"); tap("Move"); aForm() },
        change = { pickDay(LocalDate.now().plusDays(40)) },
        // The question itself shows that the day is still the picked one
        kept = {},
        save = { tap("Move"); await("Delete case") },
    )

    @Test
    fun aMoveStaysOnItsOriginalStepAfterRemoteCompletionAndRecreation() {
        case("Aphids")
        tap("Move")
        aForm()
        pickDay(LocalDate.now().plusDays(40))
        // Same rows a pull would install. Recreate before the old Move could see the fresh case.
        runBlocking {
            app.records.open().put(
                "pestTreatments",
                """{"id":"${id(7022)}","caseId":"${id(702)}","occurredOn":"${day(0)}","planStepId":"${id(7020)}","planRound":1}""",
            )
        }
        turn()
        await(app.getString(R.string.garden_changed))
        ui.onNode(button("Move")).assertIsNotEnabled()
        cancel()
        await(question)
        answer("Leave")
        await("Delete case")
        // A newly opened Move for Rinse is usable; the stale date never reached either step.
        tap("Move")
        aForm()
        ui.onNode(button("Move")).assertIsEnabled()
        org.junit.Assert.assertTrue(runBlocking {
            app.records.open().list(MainSpaces.collection, "putOffs").isEmpty()
        })
    }

    @Test
    fun aStepLogCannotAttachItsTypedTreatmentToTheNextStepAfterRecreation() {
        case("Aphids")
        tap(app.getString(R.string.problems_case_log_step))
        aForm()
        type("What you used", " with soap")
        runBlocking {
            app.records.open().put(
                "pestTreatments",
                """{"id":"${id(7022)}","caseId":"${id(702)}","occurredOn":"${day(0)}","planStepId":"${id(7020)}","planRound":1}""",
            )
        }
        turn()
        await(app.getString(R.string.garden_changed))
        box("What you used").assertTextContains("with soap", substring = true)
        ui.onNode(button("Log treatment")).assertIsNotEnabled()
        cancel()
        await(question)
        answer("Leave")
        await("Delete case")
        tap(app.getString(R.string.problems_case_log_step))
        aForm()
        typed("What you used", "Rinse")
        ui.onNode(button("Log treatment")).assertIsEnabled()
    }

    @Test
    fun aDeliberatelyExtraTreatmentCanBeLoggedAfterTheStepIsCompletedElsewhere() {
        case("Aphids")
        tap(app.getString(R.string.problems_case_log_step))
        aForm()
        tick("Not a step of the plan").performScrollTo().performClick()
        type("What you used", " with soap")

        runBlocking {
            app.records.open().put(
                "pestTreatments",
                """{"id":"${id(7022)}","caseId":"${id(702)}","occurredOn":"${day(0)}","planStepId":"${id(7020)}","planRound":1}""",
            )
        }
        turn()
        tick("Not a step of the plan").assertIsOn()
        box("What you used").assertTextContains("with soap", substring = true)

        // Switching back to an ordinary step write still blocks the old form.
        tick("Not a step of the plan").performScrollTo().performClick()
        ui.onNode(button("Log treatment")).assertIsNotEnabled()
        tick("Not a step of the plan").performScrollTo().performClick()
        ui.onNode(button("Log treatment")).assertIsEnabled()
        tap("Log treatment")
        await("Delete case")

        val rows = runBlocking { app.records.open().list(MainSpaces.collection, "pestTreatments") }
        org.junit.Assert.assertEquals(2, rows.size)
        val extra = rows.single { it.key.id != id(7022) }.data
        org.junit.Assert.assertEquals(JsonNull, extra["planStepId"])
        org.junit.Assert.assertEquals(JsonPrimitive(0), extra["planRound"])

        // Step 2 remains the current step, not completed by the extra treatment.
        tap(app.getString(R.string.problems_case_log_step))
        aForm()
        typed("What you used", "Rinse")
    }

    @Test
    fun whereThePestWasFound() = asksOnlyAfterAChange(
        reach = { case("Scale"); tap("Found some"); aForm() },
        change = { tick("Fig").performScrollTo().performClick() },
        kept = { tick("Fig").assertIsOff() },
        save = {
            tap("Back to treating")
            await("What you used")
            // The form that follows has nothing typed yet
            back()
            noQuestion()
        },
    )

    @Test
    fun aFindingFromElsewhereStaysTickedAlongsideMyDraftAfterRotation() {
        case("Scale")
        tap("Found some")
        aForm()
        tick("Fig").performScrollTo().performClick()
        val active = requireNotNull(app.sync.state.value.active)
        runBlocking {
            val session = ProblemsSession(app.records.open(), active, kotlin.time.Clock.System, kotlinx.datetime.TimeZone.UTC,
                "en", saved = { app.sync.localWrite(active) })
            session.seen(id(703), listOf(ProblemRecords.fern), emptyList())
        }
        await(hasText("Fern") and isToggleable())
        ui.activityRule.scenario.recreate()
        await(hasText("Fern") and isToggleable())
        tick("Fern").assertIsOn()
        tick("Fig").assertIsOff()
        tap("Back to treating")
        await("What you used")
        runBlocking {
            val session = ProblemsSession(app.records.open(), active, kotlin.time.Clock.System, kotlinx.datetime.TimeZone.UTC, "en")
            org.junit.Assert.assertEquals(listOf(ProblemRecords.fern), session.load().cases.single { it.id == id(703) }.view.case.foundOnPlantIds)
        }
    }

    @Test
    fun aCaseThatIsEdited() = asksOnlyAfterAChange(
        reach = { case("Thrips"); tap("Edit"); aForm() },
        change = { tap("Watching") },
        kept = { chip("Watching").assertIsSelected() },
        save = { tap("Save"); await("Delete case") },
    )

    @Test
    fun aNewCase() = asksOnlyAfterAChange(
        reach = { list(); tap("Open a pest case"); aForm() },
        change = { type("Notes", "On the stem") },
        kept = { typed("Notes", "On the stem") },
        save = {
            tick("Fern").performScrollTo().performClick()
            tap("Open case")
            await("Delete case")
        },
    )

    /** The two cases from here, the one that waits and the problem. The resolved case doesn't count. */
    @Test
    fun theRowUnderMoreSaysHowManyAreOpen() {
        tapTab("More")
        await("4 open")
        tap("Pests and problems")
        await("Thrips")
        ui.onNodeWithText("Yellow leaves", substring = true).performScrollTo().performClick()
        await("What happened")
        tap("It's over")
        aForm()
        tap("Got better")
        await("It came back")
        back()
        // The list says where it goes back to, and the tab at the bottom has the same word
        ui.onNode(button("More") and !SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performScrollTo().performClick()
        await("3 open")
    }

    @Test
    fun howAProblemLooks() = asksOnlyAfterAChange(
        reach = { problem(); tap("How does it look?"); aForm() },
        change = { type("Note", "New spots") },
        kept = { typed("Note", "New spots") },
        save = { tap("Save"); await("What happened") },
    )

    @Test
    fun whatWasSeenOnAProblem() = asksOnlyAfterAChange(
        reach = { problem(); tap("Change what you saw"); aForm() },
        change = { tap("Spots on leaves") },
        kept = { chip("Spots on leaves").assertIsSelected() },
        save = { tap("Save"); await("What happened") },
    )

    @Test
    fun anUpdateThatIsCorrected() {
        runBlocking {
            app.records.open().put("problemUpdates",
                """{"id":"${id(810)}","problemId":"${ProblemRecords.yellow}","occurredOn":"${day(-1)}","trend":"Worse","note":"Spreading"}""")
        }
        ui.activityRule.scenario.recreate()
        asksOnlyAfterAChange(
            reach = { problem(); tap("Change this update"); await(button("Delete update")) },
            change = { tap("Better") },
            kept = { chip("Better").assertIsSelected() },
            save = { tap("Save"); await("What happened") },
        )
    }

    @Test
    fun howAProblemEnded() = asksOnlyAfterAChange(
        reach = { problem(); tap("It's over"); aForm() },
        change = { pickDay(LocalDate.now().minusDays(1)) },
        kept = {},
        save = { tap("Got better"); await("It came back") },
    )

    @Test
    fun whatIsWrongWithAPlant() = asksOnlyAfterAChange(
        ::report,
        change = { type("Note", "Since Monday") },
        kept = { typed("Note", "Since Monday") },
        save = {
            tap("Spots on leaves")
            tap("Save")
            await("What happened")
        },
    )

    @Test
    fun theSymptomCheckKeepsItsAnswersAndTheFormBelowItWhenThePhoneIsTurned() {
        report()
        tap("Yellow leaves")
        type("Note", "Since Monday")
        tap("What could it be?")
        await("Likely causes")
        tap("Wet")

        ui.activityRule.scenario.recreate()
        await("Likely causes")
        chip("Wet").assertIsSelected()

        back()
        aForm()
        typed("Note", "Since Monday")
        back()
        await(question)
    }

    @Test
    fun aStatusChangedOnACaseFromTodayIsNotDroppedByTheTodayTab() {
        await(hasContentDescription("Thrips", substring = true))
        ui.onNodeWithContentDescription("Thrips", substring = true).performClick()
        await("Delete case")
        tap("Edit")
        aForm()
        tap("Watching")

        todayTab()
        await(question)
        answer("Keep editing")
        chip("Watching").assertIsSelected()
        todayTab()
        answer("Leave")
        await(hasContentDescription("Thrips", substring = true))
    }

    @Test
    fun aLookInTheSearchAsksNothingAndKeepsWhatIsTyped() {
        treat()
        type("What you used", "Soap spray")

        for (turned in listOf(false, true)) {
            ui.onNodeWithContentDescription("Search").performClick()
            await("Search everything")
            noQuestion()
            if (turned) {
                ui.activityRule.scenario.recreate()
                await("Search everything")
            }
            ui.onNodeWithContentDescription("Close search").performClick()
            noQuestion()
            aForm()
            typed("What you used", "Soap spray")
        }
    }

    @Test
    fun aProblemOpenedFromTheSearchAsksBeforeItTakesTheFormsPlace() {
        treat()
        type("What you used", "Soap spray")
        ui.onNodeWithContentDescription("Search").performClick()
        await(hasSetTextAction())
        ui.onNode(hasSetTextAction()).performTextInput("Fern")
        val hit = hasText("Fern") and hasClickAction() and !hasSetTextAction()
        await(hit)
        ui.onNode(hit).performClick()
        await("Yellow leaves")

        ui.onNodeWithText("Yellow leaves").performScrollTo().performClick()
        await(question)
        ui.onNodeWithText("1 form you have open isn't saved yet.", substring = true).assertExists()
        answer("Keep editing")
        ui.onNodeWithContentDescription("Close search").performClick()
        aForm()
        typed("What you used", "Soap spray")

        ui.onNodeWithContentDescription("Search").performClick()
        await(hasSetTextAction())
        ui.onNode(hasSetTextAction()).performTextInput("Fern")
        await(hit)
        ui.onNode(hit).performClick()
        await("Yellow leaves")
        ui.onNodeWithText("Yellow leaves").performScrollTo().performClick()
        await(question)
        answer("Leave")
        await("What happened")
        todayTab()
        noQuestion()
    }
}
