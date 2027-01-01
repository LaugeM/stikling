package app.stikling.sellers

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.awaitNode
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "da-rDK-w360dp-h720dp", fontScale = 2f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SellerCaseCoverageScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication

    @After fun closeStore() = runBlocking { app.records.close() }

    @Test fun moreOpensBothSellerSummariesWithAnOldCaseContainingANullPlantId() {
        runBlocking {
            app.records.open().saveLocal(listOf(
                record("sellers", """{"id":"${id(1)}","name":"Nord"}"""),
                record("sellers", """{"id":"${id(2)}","name":"Syd"}"""),
                record("plants", """{"id":"${id(11)}","nickname":"Mynte","sellerId":"${id(1)}","acquiredOn":"2026-03-01"}"""),
                record("plants", """{"id":"${id(12)}","nickname":"Salvie","sellerId":"${id(2)}","acquiredOn":"2026-03-01"}"""),
                record("pestCases", """{"id":"${id(31)}","scope":"PickedPlants","startedOn":"2026-03-31","plantIds":[null,"${id(11)}",null,"${id(11)}"]}"""),
            ))
        }

        ui.onNodeWithText("Mere").performClick()
        ui.onNodeWithText("Sælgere").performScrollTo().performClick()
        val back = hasText("Sælgere") and hasClickAction()
        val list = ui.onNode(hasScrollToIndexAction())
        for ((shop, outcome) in listOf(
            "Nord" to "1 sag i de første 30 dage, på 1 plante",
            "Syd" to "Ingen sager i de første 30 dage",
        )) {
            ui.awaitNode(hasText("Sælgere") and !hasClickAction())
            list.performScrollToNode(hasText(shop))
            ui.onNode(hasText(shop) and hasClickAction()).performClick()
            ui.awaitNode(back)
            val summary = hasText("Skadedyr i starten") and hasText(outcome)
            list.performScrollToNode(summary)
            ui.onNode(summary).assertIsDisplayed()
            // The merged label/value is one TalkBack stop. Both texts wrap rather than clip.
            for (label in listOf("Skadedyr i starten", outcome)) {
                val layouts = mutableListOf<TextLayoutResult>()
                ui.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
                    .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
                val text = layouts.single()
                assertFalse(text.didOverflowHeight)
                assertTrue(text.lineCount > 0)
                for (line in 0 until text.lineCount) {
                    assertFalse(text.isLineEllipsized(line))
                    assertTrue(text.getLineRight(line) - text.getLineLeft(line) <= text.size.width + 1)
                }
            }
            list.performScrollToNode(back)
            ui.onNode(back).performClick()
        }
        ui.awaitNode(hasText("Sælgere") and !hasClickAction())
    }
}
