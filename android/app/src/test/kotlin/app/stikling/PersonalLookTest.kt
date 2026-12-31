package app.stikling

import android.app.UiModeManager
import android.content.res.Configuration
import androidx.activity.compose.setContent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.compositionContext
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.core.view.WindowCompat
import androidx.test.core.app.ActivityScenario
import app.stikling.account.JoinActivity
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.settings.LengthUnit
import app.stikling.core.settings.SyncedSettingsPage
import app.stikling.core.settings.TemperatureUnit
import app.stikling.core.settings.TextSize
import app.stikling.core.settings.ThemeMode
import app.stikling.core.storage.MainSpaces
import app.stikling.photos.ShareActivity
import app.stikling.settings.PersonalSettingsUi
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The chosen theme and text size reach every activity, and what it opens in windows of their own. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PersonalLookTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val app = RuntimeEnvironment.getApplication() as StiklingApplication

    @After
    fun closeTheStore() = runBlocking { app.records.close() }

    private fun page(theme: ThemeMode, size: TextSize, reduceMotion: Boolean = false) = PersonalSettingsUi(SyncedSettingsPage(
        LengthUnit.Centimetres, TemperatureUnit.Celsius, photoReminder = false, goodMonthsLine = false,
        stocktakeReminder = false, promisesOnToday = null, wateringReminder = false, outerPotMinutes = 0, dailyRound = false,
        roundDays = emptyList(), latitude = null, firstFrost = null, lastFrost = null, potWarningCm = "5", cleanWeeks = 4,
        quarantineDays = 14, quarantineNewPlants = false, theme = theme, textSize = size, reduceMotion = reduceMotion,
    ))

    private fun choose(theme: ThemeMode, size: TextSize = TextSize.Normal, active: ActiveRecords = ActiveRecords()) =
        app.look.follow(active, page(theme, size))

    private val StiklingActivity.night
        get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    private val StiklingActivity.lightBars
        get() = WindowCompat.getInsetsController(window, window.decorView)
            .run { listOf(isAppearanceLightStatusBars, isAppearanceLightNavigationBars) }

    private fun join() = Robolectric.buildActivity(JoinActivity::class.java).setup().get()

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun textInADialogASheetAndAMenuGrows() {
        fun heights(): List<Int> {
            val controller = Robolectric.buildActivity(JoinActivity::class.java).setup()
            val scales = mutableMapOf<String, Float>()
            @Composable fun Sample(name: String) {
                scales[name] = LocalDensity.current.fontScale
                Text(name)
            }
            controller.get().setContent {
                StiklingTheme {
                    Sample("page")
                    AlertDialog({}, {}, text = { Sample("dialog") })
                    ModalBottomSheet({}) { Sample("sheet") }
                    DropdownMenu(true, {}) { Sample("menu") }
                }
            }
            compose.waitForIdle()
            assertEquals(setOf("page", "dialog", "sheet", "menu"), scales.keys)
            assertEquals(1, scales.values.toSet().size)
            return scales.keys.sorted().map {
                compose.onNodeWithText(it, useUnmergedTree = true).fetchSemanticsNode().size.height
            }.also { controller.pause().stop().destroy() }
        }
        val before = heights()
        choose(ThemeMode.System, TextSize.Largest)
        heights().zip(before).forEach { (large, normal) -> assertTrue("$large, $normal", large > normal) }
    }

    @Test
    fun danishAndLargeTargetsReachDialogsWithoutScalingText() {
        val ui = page(ThemeMode.Dark, TextSize.Normal)
        app.look.follow(ActiveRecords(), ui.copy(page = checkNotNull(ui.page).copy(
            largeButtons = true, highContrast = true, language = "da", reduceMotion = true,
        )))
        val controller = Robolectric.buildActivity(JoinActivity::class.java).setup()
        val activity = controller.get()
        assertEquals("da", activity.getString(R.string.today_language))
        assertEquals("da", app.getString(R.string.today_language))
        val values = mutableMapOf<String, Float>()
        @Composable fun Sample(key: String) {
            values[key] = androidx.compose.material3.LocalMinimumInteractiveComponentSize.current.value
            assertEquals(androidx.compose.ui.graphics.Color.White, androidx.compose.material3.MaterialTheme.colorScheme.onSurface)
            Text(key)
        }
        // A new view is drawn at once. New content in the old one would wait for a dispatcher that every test in the
        // process shares, since the activity has a recomposer of its own with less motion, and a test before this one
        // can have left that dispatcher stuck.
        activity.setContentView(ComposeView(activity).apply {
            setContent {
                StiklingTheme {
                    Sample("page")
                    AlertDialog({}, {}, text = { Sample("dialog") })
                }
            }
        })
        compose.waitForIdle()
        assertEquals(mapOf("page" to 56f, "dialog" to 56f), values)
        assertEquals(app.resources.configuration.fontScale, activity.resources.configuration.fontScale, 0.001f)
        controller.pause().stop().destroy()
    }

    @Test
    @Config(fontScale = 2f)
    fun theSizeIsOnTopOfThePhonesOwn() {
        choose(ThemeMode.Dark)
        assertEquals(2f, join().resources.configuration.fontScale, 0.001f)
        choose(ThemeMode.Dark, TextSize.Larger)
        assertEquals(2.3f, join().resources.configuration.fontScale, 0.001f)
    }

    @Test
    fun aDarkAppOnALightPhoneHasLightIconsInTheBars() {
        assertEquals(listOf(true, true), join().lightBars)
        choose(ThemeMode.Dark)
        assertEquals(listOf(false, false), join().lightBars)
    }

    @Test
    @Config(qualifiers = "+night")
    fun aLightAppOnADarkPhoneHasDarkIconsInTheBars() {
        assertEquals(listOf(false, false), join().lightBars)
        choose(ThemeMode.Light)
        assertEquals(listOf(true, true), join().lightBars)
    }

    @Test
    fun everyActivityIsMadeInTheChosenLook() {
        choose(ThemeMode.Dark, TextSize.Largest)
        for (type in listOf(MainActivity::class.java, ShareActivity::class.java, JoinActivity::class.java)) {
            // Nothing has been drawn or read from the database yet
            val activity = Robolectric.buildActivity(type).create().get()
            assertTrue(type.simpleName, activity.night)
            assertEquals(type.simpleName, 1.3f, activity.resources.configuration.fontScale, 0.001f)
        }
    }

    @Test
    fun anOpenActivityFollowsANewChoice() {
        val controller = Robolectric.buildActivity(JoinActivity::class.java).setup()
        val first = controller.get()
        var background = 0f
        choose(ThemeMode.Dark)
        compose.waitUntil(10_000) {
            // Lets Robolectric's paused main looper advance
            compose.waitForIdle()
            controller.get() !== first
        }
        controller.get().setContent { StiklingTheme { background = MaterialTheme.colorScheme.background.luminance() } }
        compose.waitForIdle()
        assertTrue(controller.get().night)
        assertTrue("$background", background < 0.1f)
    }

    @Test
    fun turningLessMotionOffRecreatesTheActivityWithAWorkingWindow() {
        app.look.follow(ActiveRecords(), page(ThemeMode.System, TextSize.Normal, reduceMotion = true))
        val controller = Robolectric.buildActivity(JoinActivity::class.java).setup()
        val first = controller.get()
        val previous = checkNotNull(first.window.decorView.compositionContext)
        choose(ThemeMode.System)
        compose.waitUntil(10_000) {
            compose.waitForIdle()
            controller.get() !== first
        }
        val next = controller.get()
        assertNotSame(previous, next.window.decorView.compositionContext)
        next.setContent { Text("Motion restored") }
        compose.onNodeWithText("Motion restored").assertExists()
        controller.pause().stop().destroy()

        // Robolectric can give the new activity a fresh window. Also check Android's reused window case.
        val reused = Robolectric.buildActivity(JoinActivity::class.java)
        val window = reused.get().window.decorView
        window.compositionContext = previous
        reused.setup()
        assertNull(window.compositionContext)
        reused.pause().stop().destroy()
    }

    @Test
    fun systemFollowsThePhoneAndAChoiceDoesNot() {
        val controller = Robolectric.buildActivity(JoinActivity::class.java).setup()
        assertEquals(false, controller.get().night)
        RuntimeEnvironment.setQualifiers("+night")
        controller.recreate()
        assertEquals(true, controller.get().night)

        choose(ThemeMode.Light)
        assertEquals(false, join().night)
        choose(ThemeMode.System)
        assertEquals(true, join().night)
        RuntimeEnvironment.setQualifiers("+notnight")
        assertEquals(false, join().night)
    }

    @Test
    fun aChoiceBroughtBySyncKeepsTheOpenPageAndWhatWasTyped() {
        fun waitFor(text: String) =
            compose.waitUntil(20_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        val box = hasSetTextAction() and hasText("More than this much wider (cm)")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitFor("More")
            compose.openSettings()
            waitFor("Lengths")
            compose.onNode(box).performScrollTo().performClick()
            compose.onNode(box).performTextReplacement("7.5")
            var first: MainActivity? = null
            scenario.onActivity { first = it }

            // What a sync does when another device has changed the settings
            runBlocking {
                app.records.open().saveLocal(listOf(record(
                    "settings", """{"id":"$SETTINGS_ID","theme":"Dark","textSize":"Larger"}""", MainSpaces.person,
                )))
            }
            app.collectionView.value = app.collectionView.value.let { it.copy(revision = it.revision + 1) }

            compose.waitUntil(20_000) {
                compose.waitForIdle()
                app.look.state.value == Look(ThemeMode.Dark, TextSize.Larger)
            }
            waitFor("Lengths")
            scenario.onActivity {
                assertNotSame(first, it)
                assertTrue(it.night)
                assertEquals(1.15f, it.resources.configuration.fontScale, 0.001f)
            }
            compose.onNode(box).assertTextContains("7.5")
        }
    }

    @Test
    fun theLastPersonsChoiceIsNotLeftBehind() {
        val anna = ActiveRecords(personId = id(1))
        val bo = ActiveRecords(personId = id(2))
        val dark = Look(ThemeMode.Dark, TextSize.Largest)
        choose(dark.theme, dark.textSize, anna)
        // The next start of the app
        assertEquals(dark, PersonalLook(app).state.value)

        // Anna's own settings are waited for, offline too
        app.look.follow(anna, null)
        assertEquals(dark, app.look.state.value)
        app.look.follow(bo, null)
        assertEquals(Look(), app.look.state.value)
        assertEquals(Look(), PersonalLook(app).state.value)

        choose(dark.theme, dark.textSize, anna)
        app.forget(bo.person)
        assertEquals(dark, app.look.state.value)
        app.forget(anna.person)
        assertEquals(Look(), app.look.state.value)
        assertEquals(Look(), PersonalLook(app).state.value)
    }

    @Test
    fun aChoiceMadeBeforeSigningInStaysUntilTheAccountsIsKnown() {
        choose(ThemeMode.Dark)
        val anna = ActiveRecords(personId = id(1))
        app.look.follow(anna, null)
        assertEquals(ThemeMode.Dark, app.look.state.value.theme)
        choose(ThemeMode.Light, active = anna)
        assertEquals(ThemeMode.Light, app.look.state.value.theme)
    }

    @Test
    fun androidIsToldForTheWindowItShowsWhileTheAppStarts() {
        val mode = shadowOf(app.getSystemService(UiModeManager::class.java))
        choose(ThemeMode.Dark)
        assertEquals(UiModeManager.MODE_NIGHT_YES, mode.applicationNightMode)
        choose(ThemeMode.System)
        assertEquals(UiModeManager.MODE_NIGHT_AUTO, mode.applicationNightMode)
    }
}
