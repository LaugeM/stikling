package app.stikling.settings

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.StiklingTheme
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import java.io.IOException
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A number box after the system has stopped the app: its state comes back, with a new view model's session. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NumberSettingRestoreTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val store = MemoryRecordStore()
    private var records: RecordStore = store
    private val clock = object : Clock {
        override fun now(): Instant = TodayRecords.now
    }

    private fun session() = PersonalSettingsSession(
        ActiveRecords(), { records }, recheck = {}, isCurrent = { true }, saved = {}, clock = clock, zone = { TimeZone.UTC },
    )

    /** One start of the app. */
    private class Start(val session: PersonalSettingsSession, restored: Map<String, List<Any?>>?) {
        val registry = SaveableStateRegistry(restored) { true }
        var open by mutableStateOf(true)
        var stopped = false
        /** What the boxes asked to have saved. */
        val sent = mutableListOf<String?>()
    }

    private var current by mutableStateOf<Start?>(null)

    /** Who does the save. Its state isn't seen by the page before the app is stopped. Null when it never happens. */
    private var saver: (Start) -> PersonalSettingsSession? = { session() }

    private val pot = "More than this much wider (cm)"

    @Before
    fun show() {
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    current?.let { start ->
                        CompositionLocalProvider(LocalSaveableStateRegistry provides start.registry) {
                            val ui by start.session.state.collectAsState()
                            val page = ui.page
                            if (start.open && page != null) Column(Modifier.verticalScroll(rememberScrollState())) {
                                val settings = PersonalSettings(ui, { setting, typed, pick ->
                                    if (!start.stopped) {
                                        start.sent += typed
                                        runBlocking { saver(start)?.choose(setting, typed, pick) }
                                    }
                                }, start.session::forget)
                                PlantSettings(settings, page)
                                WhereSettings(settings, page)
                            }
                        }
                    }
                }
            }
        }
        start(null)
    }

    private fun start(restored: Map<String, List<Any?>>?): Start {
        val next = Start(session(), restored)
        app.runOnIdle { current = next }
        app.waitForIdle()
        // The page is read after it is shown, as in the app
        runBlocking { next.session.load() }
        app.waitForIdle()
        return next
    }

    private fun restart(): Start {
        val old = checkNotNull(current)
        val restored = app.runOnIdle { old.registry.performSave() }
        old.stopped = true
        app.runOnIdle { current = null }
        app.waitForIdle()
        return start(restored)
    }

    private fun box(label: String) = app.onNode(hasSetTextAction() and hasText(label))

    private fun type(label: String, text: String) {
        box(label).performScrollTo().performTextReplacement(text)
        box(label).performImeAction()
        app.waitForIdle()
        assertEquals(listOf(text), current?.sent)
    }

    /** What leaving the page asks to have saved. */
    private fun leave(start: Start): List<String?> {
        app.runOnIdle { start.open = false }
        app.waitForIdle()
        return start.sent
    }

    private fun elsewhere(change: suspend PersonalSettingsSession.() -> Unit) = runBlocking { session().change() }

    @Test
    fun aSavedNumberIsNotSavedAgain() {
        type(pot, "12")
        val next = restart()
        box(pot).assertTextContains("12")
        assertEquals(emptyList<String?>(), leave(next))
    }

    @Test
    fun aNumberChangedOnAnotherDeviceAfterTheSaveIsShownAndKept() {
        type(pot, "12")
        elsewhere { choose(PersonalSetting.PotWarning) { setPotUpWarnCm("8") } }
        val next = restart()
        box(pot).assertTextContains("8")
        assertEquals(emptyList<String?>(), leave(next))
    }

    @Test
    fun aLimitedNumberIsShownAsItIsStored() {
        type(pot, "50")
        val next = restart()
        box(pot).assertTextContains("20")
        assertEquals(emptyList<String?>(), leave(next))
    }

    @Test
    fun aLatitudeChangedOnAnotherDeviceAfterTheSaveIsShownAndKept() {
        type("Latitude", "12")
        elsewhere { choose(PersonalSetting.Latitude) { setLatitude(55.0) } }
        val next = restart()
        box("Latitude").assertTextContains("55")
        assertEquals(emptyList<String?>(), leave(next))
    }

    @Test
    fun aNumberWhoseSaveNeverHappenedIsKept() {
        saver = { null }
        type(pot, "12")
        val next = restart()
        box(pot).assertTextContains("12")
        assertEquals(listOf<String?>("12"), leave(next))
    }

    @Test
    fun aNumberThatCouldntBeSavedIsKept() {
        elsewhere { choose(PersonalSetting.PotWarning) { setPotUpWarnCm("4") } }
        // Started again, so the page reads the stored width
        restart()
        records = object : RecordStore by store {
            override suspend fun edit(key: RecordKey, edits: List<JsonEdit>): RawRecord? = throw IOException("No room")
        }
        saver = { it.session }
        type(pot, "12")
        val next = restart()
        box(pot).assertTextContains("12")
        assertEquals(listOf<String?>("12"), leave(next))
    }
}
