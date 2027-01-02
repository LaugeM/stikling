package app.stikling.problems

import android.app.Application
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.StiklingTheme
import app.stikling.problems.ProblemRecords.collection
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlin.time.Clock
import kotlin.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], qualifiers="en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CaseNeighboursScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Test fun checkAndAddUseTheNamedNeighbourAndItsNameOpensItsOwnPlantPage() {
        val records=MemoryRecordStore()
        runBlocking { records.collection() }
        val clock=object:Clock { override fun now():Instant = TodayRecords.now }
        val model=ProblemsViewModel(app.activity.application as Application) {
            ProblemsSession(records,ActiveRecords(),clock,TimeZone.UTC,"en")
        }
        app.activityRule.scenario.onActivity { activity -> activity.setContent {
            StiklingTheme { ProblemsScreen("case:"+ProblemRecords.thrips,model,{}) { plant, close ->
                Text("Profile:"+plant)
                QuietButton("Close profile",true,close)
            } }
        } }
        model.load()
        fun tap(s:String) {
            app.waitUntil(10_000){ app.onAllNodesWithText(s).fetchSemanticsNodes().isNotEmpty() }
            app.onNodeWithText(s).performScrollTo().performClick()
        }
        tap("Check neighbours (1)")
        tap("Fig")
        app.onNodeWithText("Profile:"+ProblemRecords.fig).assertExists()
        // The test profile is not inside the case’s scrolling column.
        app.onNodeWithText("Close profile").performClick()
        tap("None found")
        app.waitUntil(10_000){ app.onAllNodesWithText("Checked today",ignoreCase=true).fetchSemanticsNodes().isNotEmpty() }
        tap("Add to case")
        app.waitUntil(10_000){ app.onAllNodesWithText("Check neighbours (1)").fetchSemanticsNodes().isEmpty() }
        // It still has its own profile link under the plants being treated.
        tap("Fig")
        app.onNodeWithText("Profile:"+ProblemRecords.fig).assertExists()
    }
}
