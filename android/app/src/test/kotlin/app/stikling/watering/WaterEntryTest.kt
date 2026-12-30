package app.stikling.watering

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.R
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.isDeleted
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import app.stikling.today.TodayRecords.wateringReminderOn
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Start from the real Plants tab, including its page stack and the local store. No server, camera or emulator. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WaterEntryTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    @After fun close() = runBlocking { app.records.close() }
    private fun await(text: String) = ui.waitUntil("Shows $text", 15_000) {
        ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }
    private fun logCount() = runBlocking { app.records.open().list(MainSpaces.collection, "careLogs").count { !it.isDeleted() } }
    private fun scroll(key: String) = ui.onNodeWithTag("water-list").performScrollToKey(key)

    @Test fun soilSurvivesGoingToThePlantRecreationAndUndoReturnsOnlyTheWatering() {
        runBlocking {
            val store = app.records.open()
            store.put("plants", """{"id":"${id(1)}","nickname":"Window fern"}""")
        }
        ui.onNodeWithText("Plants").performClick(); await("Water plants")
        ui.onNodeWithText("Water plants").performClick(); await("How you check")
        scroll("plant:${id(1)}")
        ui.onNodeWithText("Dry").performScrollTo().performClick(); await("dry to the touch")
        assertEquals(0, logCount())
        ui.onNodeWithText("Window fern").performScrollTo().performClick()
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ui.activityRule.scenario.recreate()
        ui.waitUntil(15_000) { ui.onAllNodesWithTag("water-list").fetchSemanticsNodes().isNotEmpty() }
        scroll("plant:${id(1)}"); await("dry to the touch")
        ui.onNodeWithText("Watered").performScrollTo().performClick()
        ui.waitUntil(15_000) { logCount() == 1 }
        scroll("plant:${id(1)}")
        ui.onNodeWithText("Undo").performScrollTo().performClick()
        ui.waitUntil(15_000) { logCount() == 0 }
        scroll("plant:${id(1)}"); await("dry to the touch")
    }

    @Test fun aClockJumpWhileJustOnePlantIsOpenReenablesWateringWithoutWritingIt() {
        val prior = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("GMT-12:00"))
            runBlocking { app.records.open().put("plants", """{"id":"${id(1)}","nickname":"Night fern"}""") }
            app.collectionView.value = CollectionView(revision = app.collectionView.value.revision + 1)
            val one = app.getString(R.string.round_one)
            ui.waitUntil("Open Just one plant from the real Today page", 15_000) {
                runCatching { ui.onNode(hasScrollAction()).performScrollToNode(hasText(one)) }.isSuccess
            }
            ui.onNodeWithText(one).performClick()
            // The real card merges its name and location into one spoken description.
            ui.waitUntil("Just one plant shows the test plant", 15_000) {
                ui.onAllNodes(hasContentDescription("Night fern", substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
            val water = app.getString(R.string.round_done_watered)
            ui.onNodeWithText(water).performScrollTo().performClick()
            ui.waitUntil(15_000) {
                logCount() == 1 && ui.onAllNodes(hasText(water) and isNotEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Pacific/Kiritimati"))
            ui.runOnIdle {
                app.sendBroadcast(android.content.Intent(android.content.Intent.ACTION_TIMEZONE_CHANGED).setPackage(app.packageName))
            }
            ui.waitUntil(15_000) {
                ui.onAllNodes(hasText(water) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(1, logCount())
        } finally {
            java.util.TimeZone.setDefault(prior)
        }
    }

    @Test fun todayStartsTheDueListAndDoesNotWaterUntilTheUserSaysSo() {
        val today = java.time.LocalDate.now()
        runBlocking {
            val store = app.records.open()
            store.wateringReminderOn()
            store.put("plants", """{"id":"${id(1)}","nickname":"Kitchen fern"}""")
            store.put("careLogs", *(0..4).map { n ->
                val date = today.minusDays(20L + n * 7L)
                """{"id":"${id(100+n)}","plantId":"${id(1)}","kind":"Watered","occurredOn":"$date"}"""
            }.toTypedArray())
        }
        app.collectionView.value = CollectionView(revision = app.collectionView.value.revision + 1)
        val start = app.getString(R.string.round_start)
        ui.waitUntil("Start the watering round from Today", 15_000) {
            runCatching { ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(start)) }.isSuccess
        }
        ui.onNodeWithText(start).performClick(); await("Which plants")
        ui.onNodeWithText("Start").performScrollTo().performClick(); await("How you check")
        scroll("plant:${id(1)}")
        ui.onNodeWithText("Dry").performScrollTo().performClick(); await("dry to the touch")
        assertEquals(5, logCount())
        ui.onNodeWithText("Watered").performScrollTo().performClick()
        ui.waitUntil(15_000) { logCount() == 6 }
    }

    @Test @Config(qualifiers = "da-rDK-w360dp-h800dp")
    fun aDanishPassThroughTheRoomsUsesTheirPickedOrderAndShowsTheCuttings() {
        runBlocking {
            val store = app.records.open()
            store.put("places", """{"id":"${id(10)}","name":"Stuen"}""", """{"id":"${id(11)}","name":"Køkkenet"}""")
            store.put("plants", """{"id":"${id(1)}","nickname":"Vinduesplante","placeId":"${id(10)}"}""")
            store.put("propagations", """{"id":"${id(2)}","nickname":"Prøvestikling","medium":"Soil","placeId":"${id(11)}"}""")
        }
        ui.onNodeWithText("Planter").performClick(); await("Vand planter")
        ui.onNodeWithText("Vand planter").performClick(); await("Køkkenet")
        ui.onNodeWithText("Køkkenet").performScrollTo().performClick()
        ui.onNodeWithText("Stuen").performScrollTo().performClick()
        scroll("start"); ui.onNodeWithText("Start").performClick()
        scroll("propagation:${id(2)}"); await("Prøvestikling")
        ui.onAllNodesWithText("Vandet").onFirst().performScrollTo().performClick()
        ui.waitUntil(15_000) { runBlocking { app.records.open().list(MainSpaces.collection,"propagationCareLogs").count { !it.isDeleted() } } == 1 }
        assertEquals(0, logCount())
    }
    private fun longLabelsWrap() {
        val name = "Monstera deliciosa in the kitchen window"
        runBlocking { app.records.open().put("plants", """{"id":"${id(1)}","nickname":"$name"}""") }
        ui.onNodeWithText(app.getString(R.string.plants)).performClick()
        val title = app.getString(R.string.wp_water_title)
        await(title)
        ui.onNodeWithText(title).performScrollTo().performClick()
        await(app.getString(R.string.wp_water_how_you_check))
        for (label in listOf(app.getString(R.string.wp_water_lead_soil), name, app.getString(R.string.wp_water_still_damp))) {
            ui.onNodeWithTag("water-list").performScrollToNode(hasText(label))
            val layouts = mutableListOf<TextLayoutResult>()
            ui.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
            val text = layouts.single()
            assertTrue(text.lineCount > 0)
            assertFalse(text.didOverflowHeight)
            for (i in 0 until text.lineCount) {
                assertFalse(text.isLineEllipsized(i))
                assertTrue(text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
            }
        }
    }

    @Test @Config(qualifiers = "en-rGB-w320dp-h640dp", fontScale = 2.0f)
    fun englishAtDoubleSize() = longLabelsWrap()

    @Test @Config(qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2.0f)
    fun danishAtDoubleSize() = longLabelsWrap()
}
