package app.stikling.today

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApp
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.SyncStatus
import app.stikling.account.Login
import app.stikling.core.sync.CollectionRole
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TodayPhotoEntryTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val application get() = ui.activity.application as StiklingApplication
    @After fun close() = runBlocking { application.records.close() }

    private fun show(active: ActiveRecords, state: TodayUi = TodayUi.FirstRun("Thursday")) {
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    StiklingApp(application.account, state, SyncStatus(active = active, localLoaded = true),
                        refresh = {}, collection = CollectionView(), plants = { _, _ -> },
                        onStartRound = {}, systemColours = false, systemColoursAvailable = false,
                        onSystemColoursChanged = {})
                }
            }
        }
    }

    private fun word(id: Int) = ui.activity.getString(id)
    private fun click(id: Int) = ui.onNode(hasText(word(id)) and hasClickAction()).performScrollTo().performClick()
    private fun exists(id: Int) = ui.waitUntil(20_000) {
        ui.onAllNodesWithText(word(id)).fetchSemanticsNodes().isNotEmpty()
    }
    private fun backToToday() {
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val label = SemanticsMatcher.expectValue(SemanticsProperties.Text, listOf(AnnotatedString(word(R.string.today))))
        ui.onNode(label and button).performScrollTo().performClick()
        exists(R.string.home_first_quick)
    }

    @Test fun emptyEditableCollectionOpensPhotoFirstFormAndCancelCreatesNoRecord() {
        ui.waitUntil(20_000) { application.sync.state.value.active != null }
        val active = checkNotNull(application.sync.state.value.active)
        fun snapshot() = runBlocking {
            listOf("plants","photos","timeline").associateWith { kind -> application.records.open().list(active.space,kind).map { it.json } }
        }
        val before = snapshot()
        show(active)
        click(R.string.plant_from_photos_link)
        exists(R.string.plant_from_photos_pick)
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        exists(R.string.home_first_quick)
        assertEquals(before,snapshot())
    }
}
