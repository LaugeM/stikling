package app.stikling.problems

import android.app.Application
import android.view.ViewGroup
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import app.stikling.awaitUiSignal
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingTheme
import app.stikling.core.storage.MainSpaces
import app.stikling.problems.ProblemRecords.collection
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "da-rDK-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RestoredPlantCheckTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test
    fun resumingTheDanishFormAfterACommittedCheckDoesNotSaveItTwice() {
        val store = MemoryRecordStore()
        runBlocking { store.collection() }
        val app = ui.activity.application as Application
        val clock = object : Clock { override fun now() = TodayRecords.now }
        val committed = CompletableDeferred<Unit>()
        var made = 0
        fun model(stop: Boolean) = ProblemsViewModel(app) {
            ProblemsSession(store, ActiveRecords(), clock, TimeZone.UTC, "da", newId = { TodayRecords.id(9000 + ++made) }, saved = {
                if (stop) {
                    committed.complete(Unit)
                    throw CancellationException("Simulated stop after commit")
                }
            })
        }
        val first = model(true)
        val next = model(false)
        var fresh = false
        var closed = false
        val page = Pages.checkPlant(ProblemRecords.fig)
        val restore = StateRestorationTester(ui)
        ui.activityRule.scenario.onActivity { it.findViewById<ViewGroup>(android.R.id.content).removeAllViews() }
        restore.setContent {
            val current = remember { if (fresh) next else first }
            LaunchedEffect(current) { current.load() }
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                StiklingTheme { ProblemsScreen(page, current, onClose = { closed = true }) }
            }
        }
        val noSigns = app.getString(R.string.problems_check_no_signs)
        val notes = hasSetTextAction() and hasText(app.getString(R.string.problems_check_notes))
        val save = hasText(noSigns) and hasClickAction() and isEnabled()
        fun awaitForm() = ui.waitUntil(10_000) { ui.onAllNodes(save).fetchSemanticsNodes().isNotEmpty() }
        awaitForm()
        ui.onNode(notes).performScrollTo().performTextInput("Under bladene")
        ui.onNode(save).performScrollTo().performClick()
        ui.awaitUiSignal("The first check committed", 10_000) { committed.isCompleted }
        val before = runBlocking { store.list(MainSpaces.collection, "pestTreatments").single() }
        fresh = true
        restore.emulateSavedInstanceStateRestore()
        awaitForm()
        ui.onNode(notes).assertTextContains("Under bladene")
        ui.onNode(save).performScrollTo().performClick()
        ui.awaitUiSignal("The restored check acknowledged the existing save", 10_000) { closed }
        assertEquals(listOf(before.data), runBlocking { store.list(MainSpaces.collection, "pestTreatments").map { it.data } })
    }
}
