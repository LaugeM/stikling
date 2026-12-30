package app.stikling.settings

import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import app.stikling.AppearanceSettings
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.openSettings
import app.stikling.StiklingTheme
import app.stikling.core.settings.LengthUnit
import app.stikling.core.settings.SyncedSettingsPage
import app.stikling.core.settings.TemperatureUnit
import app.stikling.core.storage.MainSpaces
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import kotlin.time.Clock
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The person's settings in the real app, with its own database, on a phone without an account. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PersonalSettingsScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val store get() = (app.activity.application as StiklingApplication).records

    private fun stored(field: String): JsonElement? =
        runBlocking { store.open().list(MainSpaces.person, "settings").singleOrNull()?.data?.get(field) }

    private fun waitFor(text: String) =
        app.waitUntil(10_000) { app.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun waitForStored(field: String, value: String) =
        app.waitUntil(10_000) { stored(field)?.toString() == value }

    private fun open(more: String = "More", settings: String = "Settings", first: String = "Lengths") {
        app.openSettings(more, settings)
        waitFor(first)
    }

    private fun tap(text: String) = app.onNodeWithText(text).performScrollTo().performClick()

    private fun box(label: String) = app.onNode(hasSetTextAction() and hasText(label))

    @Test
    fun savesThemeModeWithTheWebValue() {
        open()
        tap("Dark")
        waitForStored("theme", "\"Dark\"")
        app.activityRule.scenario.recreate()
        waitFor("Dark")
        tap("System")
        waitForStored("theme", "\"System\"")
    }

    @Test
    fun savesTextSizeWithTheWebValue() {
        open()
        tap("Largest")
        waitForStored("textSize", "\"Largest\"")
        app.activityRule.scenario.recreate()
        waitFor("Largest")
        tap("Normal")
        waitForStored("textSize", "\"Normal\"")
    }

    @Test
    fun keepingTheScreenOnDefaultsToOnAndCanBeTurnedOff() {
        open()
        val label = "Keep the screen on during a round"
        app.onNodeWithText(label).performScrollTo().assertIsOn().performClick()
        waitForStored("keepScreenOn", "false")
        app.activityRule.scenario.recreate()
        waitFor(label)
        app.onNodeWithText(label).performScrollTo().assertIsOff()
    }

    @Test
    fun aSwitchIsSavedAndStaysOnWhenThePhoneIsTurned() {
        open()
        app.onNodeWithText("Daily round").performScrollTo().assertIsOff().assertHeightIsAtLeast(48.dp).performClick()
        waitForStored("dailyRound", "true")
        app.waitUntil(10_000) { app.onAllNodes(hasText("Daily round") and isOn()).fetchSemanticsNodes().isNotEmpty() }

        app.activityRule.scenario.recreate()

        waitFor("Daily round")
        app.onNodeWithText("Daily round").assertIsOn()
    }

    @Test
    fun turningThePhoneLeavesThePageWhereItWas() {
        open()
        app.activityRule.scenario.recreate()
        waitFor("Lengths")
        box("More than this much wider (cm)").assertIsNotFocused()
        app.onNodeWithText("System colours (Material You)").assertIsDisplayed()
    }

    // Android 12, where a notification needs no permission
    @Test
    @Config(sdk = [32])
    fun aRoundDayIsSavedAndIsThenOfferedForTheNotification() {
        open()
        app.onNodeWithContentDescription("Sunday").performScrollTo().performClick()
        waitForStored("roundDays", """["Sunday"]""")
        app.waitUntil(10_000) { app.onAllNodes(hasContentDescription("Sunday") and isSelected()).fetchSemanticsNodes().isNotEmpty() }
        tap("Daily notification")
        app.waitUntil(10_000) { app.onAllNodesWithText("Round days").fetchSemanticsNodes().size == 2 }
    }

    @Test
    fun theOuterPotReminderShowsItsWaitWhileItIsOn() {
        open()
        app.onNodeWithText("Remind me to empty the outer pot").performScrollTo().assertIsOn()
        app.onNodeWithContentDescription("Remind me after: 1 hour").performScrollTo().performClick()
        app.onNodeWithText("30 minutes").performClick()
        waitForStored("emptyOuterPotMinutes", "30")
        tap("Remind me to empty the outer pot")
        waitForStored("emptyOuterPotMinutes", "0")
        app.waitUntil(10_000) {
            app.onAllNodesWithContentDescription("Remind me after: 30 minutes").fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun thePotWidthThatIsTypedStaysWhenThePhoneIsTurnedAndIsSavedWhenDone() {
        open()
        val label = "More than this much wider (cm)"
        box(label).performScrollTo().assertTextContains("5").performTextReplacement("1")

        app.activityRule.scenario.recreate()

        waitFor(label)
        box(label).assertTextContains("1")
        assertEquals(null, stored("potUpWarnCm"))
        box(label).performScrollTo().performTextReplacement("7.5")
        box(label).performImeAction()
        waitForStored("potUpWarnCm", "7.5")
        box(label).assertTextContains("7.5")
    }

    @Test
    fun pickingTheWaitAlreadyShownIsAChoice() {
        open()
        app.onNodeWithContentDescription("Remind me after: 1 hour").performScrollTo().performClick()
        app.onNodeWithText("1 hour").performClick()
        waitForStored("emptyOuterPotMinutes", "60")
    }

    @Test
    fun typingThePotWidthAlreadyShownIsAChoice() {
        open()
        val label = "More than this much wider (cm)"
        box(label).performScrollTo().performTextClearance()
        box(label).performTextInput("5")
        box(label).performImeAction()
        waitForStored("potUpWarnCm", "5")
    }

    private fun waitForChoice(description: String) = app.waitUntil(10_000) {
        app.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun theLatitudeIsPickedAsACityOrTypedAndCanBeCleared() {
        open()
        app.onNodeWithContentDescription("Pick a city: Not set").performScrollTo().performClick()
        waitFor("Amsterdam")
        app.onNodeWithText("Amsterdam").performClick()
        waitForStored("latitude", "52.37")
        waitForChoice("Pick a city: Amsterdam")
        box("Latitude").performScrollTo().assertTextContains("52.37").performTextReplacement("-33.87")
        box("Latitude").performImeAction()
        waitForStored("latitude", "-33.87")
        waitForChoice("Pick a city: Sydney")
        // A number that is still being typed is not saved over the later choice
        box("Latitude").performTextReplacement("12")
        tap("Clear")
        waitForStored("latitude", "null")
        waitForChoice("Pick a city: Not set")
        // "Not set" is shown for a latitude that is no city as well, so the wait above can end while 12 is still
        // the one shown. Wait for the clear to reach the screen.
        app.waitUntil(10_000) { app.onAllNodesWithText("Clear").fetchSemanticsNodes().isEmpty() }
        app.waitUntil(10_000) { app.onAllNodesWithText("12").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun aFrostDateHasAMonthAndThenADay() {
        open()
        app.onNodeWithContentDescription("First frost, day", substring = true).assertDoesNotExist()
        app.onNodeWithContentDescription("First frost, month: Not set").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        app.onNodeWithText("October").performScrollTo().performClick()
        waitForStored("firstFrost", "\"10-01\"")
        waitForChoice("First frost, day: 1")
        app.onNodeWithContentDescription("First frost, day: 1").performScrollTo().performClick()
        app.onNodeWithText("15").performScrollTo().performClick()
        waitForStored("firstFrost", "\"10-15\"")
        waitForChoice("First frost, day: 15")
        app.onNodeWithContentDescription("Last frost, month: Not set").assertExists()
        app.onNodeWithContentDescription("First frost, month: October").performScrollTo().performClick()
        app.onNodeWithText("Not set").performScrollTo().performClick()
        waitForStored("firstFrost", "null")
    }

    @Test
    fun leavingThePageSavesThePotWidth() {
        open()
        box("More than this much wider (cm)").performScrollTo().performTextReplacement("50")
        tap("Back")
        waitForStored("potUpWarnCm", "20")
    }

    @Test
    fun aPotWidthThatIsBeingTypedIsSavedInTheUnitItWasTypedIn() {
        open()
        box("More than this much wider (cm)").performScrollTo().performTextReplacement("10")
        tap("Inches")
        waitForStored("lengths", "\"Inches\"")
        waitForStored("potUpWarnCm", "10")
        waitFor("More than this much wider (in)")
        box("More than this much wider (in)").assertTextContains("3.94")
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun thePageIsInDanishWithADecimalComma() {
        open("Mere", "Indstillinger", "Længder")
        for (text in listOf("Temperatur", "Rundedage", "Vandingspåmindelse", "Karantænens længde", "Karantæne for nye planter")) {
            app.onNodeWithText(text).performScrollTo()
        }
        app.onNodeWithContentDescription("Første frost, måned: Ikke valgt").assertExists()
        app.onNodeWithContentDescription("Vælg en by: Ikke sat").assertExists()
        val label = "Mere end så meget bredere (cm)"
        box(label).performScrollTo().performTextReplacement("6,5")
        box(label).performImeAction()
        waitForStored("potUpWarnCm", "6.5")
        box(label).assertTextContains("6,5")
    }

    @Test
    @Config(fontScale = 2.0f)
    fun theChoicesStandUnderEachOtherWithLargeText() {
        open()
        fun box(text: String) = app.onNodeWithText(text).fetchSemanticsNode().boundsInRoot
        assertEquals(box("6 weeks").left, box("8 weeks").left)
        app.onNodeWithText("Centimetres").assertIsSelected().assertHeightIsAtLeast(48.dp)
        tap("Inches")
        waitForStored("lengths", "\"Inches\"")
    }

    @Test
    fun aChoiceThatCouldntBeSavedSaysWhy() {
        val page = SyncedSettingsPage(
            LengthUnit.Centimetres, TemperatureUnit.Celsius, photoReminder = false, goodMonthsLine = false,
            stocktakeReminder = false, promisesOnToday = null, wateringReminder = false, outerPotMinutes = 0, dailyRound = false,
            roundDays = emptyList(), latitude = null, firstFrost = null, lastFrost = null, potWarningCm = "5", cleanWeeks = 4, quarantineDays = 14, quarantineNewPlants = false,
        )
        fun show(ui: PersonalSettingsUi) = app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    AppearanceSettings(false, true, {}, {}, personal = PersonalSettings(ui, { _, _, _ -> }) {})
                }
            }
        }
        show(PersonalSettingsUi(page, troubles = mapOf(PersonalSetting.PotWarning to SettingTrouble(needsSync = false, typed = "8"))))
        app.onNodeWithText("Couldn't save that. Try again.").performScrollTo()
        box("More than this much wider (cm)").assertTextContains("8")
        app.onNodeWithText("Rooted reserved cuttings on Today").assertDoesNotExist()

        // The width that wasn't saved follows the unit it is shown in, and other settings have messages of their own
        show(PersonalSettingsUi(page.copy(lengths = LengthUnit.Inches), troubles = mapOf(
            PersonalSetting.PotWarning to SettingTrouble(needsSync = false, typed = "8"),
            PersonalSetting.CleanWeeks to SettingTrouble(needsSync = false),
        )))
        box("More than this much wider (in)").assertTextContains("3.15")
        app.onAllNodesWithText("Couldn't save that. Try again.").assertCountEquals(2)

        show(PersonalSettingsUi(page.copy(promisesOnToday = false), troubles = mapOf(PersonalSetting.DailyRound to SettingTrouble(needsSync = true))))
        app.onNodeWithText("Sync your settings before changing them.", substring = true).performScrollTo()
        app.onNodeWithText("Rooted reserved cuttings on Today").performScrollTo().assertIsOff()

        show(PersonalSettingsUi(unreadable = true))
        app.onNodeWithText("Your settings couldn’t be read", substring = true).performScrollTo()
        app.onNodeWithText("Daily round").assertDoesNotExist()
    }

    private fun localToday() = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date

    @Test
    fun anEasyDayIsTurnedOnAndOffFromToday() {
        val message = "Nothing today that can't wait."
        runBlocking { store.open().put("plants", """{"id":"${id(1)}","nickname":"Fern"}""") }
        app.activityRule.scenario.recreate()
        waitFor("Easy day")
        val before = localToday()
        app.onNodeWithText("Easy day").performClick()
        waitFor("Show everything")
        app.onNodeWithText(message).assertExists()
        val saved = stored("easyDay")
        val after = localToday()
        assertTrue(saved == JsonPrimitive(before.toString()) || saved == JsonPrimitive(after.toString()))
        app.onNodeWithText("Easy day").assertDoesNotExist()
        app.onNodeWithText("Just one plant").assertExists()
        app.onNodeWithText("Show everything").performClick()
        waitFor("Easy day")
        app.onNodeWithText(message).assertDoesNotExist()
        assertEquals(JsonNull, stored("easyDay"))
    }
}
