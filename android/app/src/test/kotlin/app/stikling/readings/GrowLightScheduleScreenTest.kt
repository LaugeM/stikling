package app.stikling.readings

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.awaitNode
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.reachItem
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Open a spot’s grow lights from More using only local test records. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GrowLightScheduleScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private fun text(id: Int) = ui.activity.getString(id)
    private fun tap(label: String) {
        val link = hasText(label) and hasClickAction()
        ui.awaitNode(link)
        ui.onNode(link).performScrollTo().performClick()
    }
    private fun field(id: Int) = ui.onNode(hasSetTextAction() and hasText(text(id)))
    private fun type(id: Int, value: String) = field(id).performScrollTo().performTextReplacement(value)
    private fun warning(id: Int, issue: Int) {
        val message = text(issue)
        field(id).assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, message))
        val hint = ui.onNodeWithText(message, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        hint.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        val layout = layouts.single()
        assertFalse(layout.didOverflowHeight)
        assertTrue(layout.lineCount > 0)
        for (i in 0 until layout.lineCount) {
            assertFalse(layout.isLineEllipsized(i))
            assertTrue(layout.getLineRight(i) - layout.getLineLeft(i) <= layout.size.width + 1)
        }
    }

    @After fun close() = runBlocking { app.records.close() }

    private fun checkSchedule(danish: Boolean) {
        val room = "a0000000-0000-4000-8000-000000000001"
        val spot = "a0000000-0000-4000-8000-000000000002"
        val lamp = RawRecord.read(MainSpaces.collection, "growLights",
            """{"id":"a0000000-0000-4000-8000-000000000003","name":"Reading lamp","placeId":"$room","watts":30,"hoursPerDay":75e-1,"future":"kept"}""")
        runBlocking {
            app.records.open().saveLocal(listOf(
                RawRecord.read(MainSpaces.collection, "places", """{"id":"$room","name":"Fern room"}"""),
                RawRecord.read(MainSpaces.collection, "places", """{"id":"$spot","roomId":"$room","name":"Upper shelf"}"""), lamp))
        }
        fun saved() = runBlocking { requireNotNull(app.records.open().find(lamp.key)) }
        fun label(watts: String, hours: String) = listOf("Reading lamp", ui.activity.getString(R.string.r7_lampwatts, watts),
            ui.activity.getString(R.string.r7_lamphours, hours), text(R.string.r7_lampfromroom)).joinToString(" · ")

        val more = hasText(text(R.string.more)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        ui.awaitNode(more)
        ui.onNode(more).performClick()
        tap(text(R.string.rooms_title))
        ui.reachItem("spot:$spot", 20_000)
        tap("Upper shelf")
        ui.reachItem("about", 20_000)
        tap(text(R.string.rooms_about_spot))
        ui.reachItem("about-content", 20_000)
        // Readings above the row arrive later and can move it away from under a tap
        val lamps = hasText(text(R.string.r7_lampsheading)) and hasClickAction() and !hasText(text(R.string.rooms_about_spot))
        ui.awaitNode(lamps)
        ui.onNode(lamps).performSemanticsAction(SemanticsActions.OnClick)
        val initially = if (danish) "7,5" else "7.5"
        tap(label("30", initially))

        field(R.string.r7_lamphourslabel).assertTextContains(initially)
        val save = ui.onNode(hasText(text(R.string.r7_save)) and hasClickAction())
        type(R.string.r7_lampwattslabel, "+1.500")
        warning(R.string.r7_lampwattslabel, R.string.r7_numbergrouped)
        save.assertIsNotEnabled()
        type(R.string.r7_lamphourslabel, "1e1")
        warning(R.string.r7_lamphourslabel, R.string.r7_numberinvalid)
        type(R.string.r7_lampwattslabel, "1500")
        save.assertIsNotEnabled()
        assertEquals(lamp.json, saved().json)

        type(R.string.r7_lamphourslabel, "8,5")
        save.performScrollTo().assertIsEnabled().performClick()
        ui.awaitNode(hasText(label("1500", if (danish) "8,5" else "8.5")) and hasClickAction())
        val after = saved()
        assertEquals("1500", after.data.getValue("watts").jsonPrimitive.content)
        assertEquals("8.5", after.data.getValue("hoursPerDay").jsonPrimitive.content)
        assertEquals("kept", after.data.getValue("future").jsonPrimitive.content)
        assertEquals(room, after.data.getValue("placeId").jsonPrimitive.content)
    }

    @Test fun groupedWattsAndAnInvalidScheduleCannotReplaceAnInheritedLight() = checkSchedule(danish = false)

    @Test @Config(qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2.0f)
    fun danishWarningsAndHalfHoursWorkAtDoubleType() = checkSchedule(danish = true)
}
