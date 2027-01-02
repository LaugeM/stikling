package app.stikling.plantform

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.storage.MainSpaces
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A field of one's own can be made while a plant is being edited, without leaving the form. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlantFormOwnFieldTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    @After fun closeStore() = runBlocking { app.records.close() }

    private val fern = """{"id":"${id(1)}","nickname":"Fern","genus":"Nephrolepis"}"""
    private fun seed() = runBlocking { app.records.open().saveLocal(listOf(record("plants", fern))) }

    private fun storedPlant() = runBlocking { app.records.open().list(MainSpaces.collection, "plants") }.single().data.toString()

    private fun await(what: SemanticsMatcher) = ui.waitUntil("Shows ${what.description}", 10_000) {
        ui.onAllNodes(what).fetchSemanticsNodes().isNotEmpty()
    }
    private fun await(text: String) = await(hasText(text))
    private fun label(res: Int, vararg with: Any) = app.getString(res, *with)
    private fun field(name: String) = ui.onNode(hasSetTextAction() and hasText(name))

    private fun openEdit() {
        await("Plants")
        ui.onNodeWithText("Plants").performClick()
        await("Fern")
        ui.onNodeWithText("Fern").performClick()
        await(hasEdit())
        ui.onNode(hasEdit() and hasClickAction()).performClick()
        await(hasSetTextAction() and hasText("Genus"))
    }

    private fun hasEdit() = hasContentDescription(label(R.string.plant_form_edit))

    /** Opens the part of More details that holds the person's own fields. */
    private fun openFields() {
        await(label(R.string.plant_form_more))
        ui.onNode(hasText(label(R.string.plant_form_fields)) and SemanticsMatcher.keyIsDefined(SemanticsActions.Expand))
            .performScrollTo().performClick()
        // The link waits until the fields there are have been read
        await(hasText(label(R.string.plant_form_add_own_field)) and isEnabled())
    }

    @Test
    fun aFieldMadeWhileEditingAPlantIsThereToFillInAtOnceAndWhatWasTypedStays() {
        seed()
        openEdit()
        // What is typed before the field is made is kept
        field(label(R.string.plant_form_nickname)).performScrollTo().performTextReplacement("Big fern")
        openFields()
        ui.onNodeWithText(label(R.string.plant_form_add_own_field)).performScrollTo().performClick()
        await(label(R.string.own_fields_add))
        field(label(R.string.plant_form_name)).performTextReplacement("Clone name")
        ui.onNodeWithText(label(R.string.own_fields_form_add)).performScrollTo().performClick()
        // The sheet closes and the new box is on the form, ready to be filled in
        ui.waitUntil(10_000) {
            ui.onAllNodes(hasSetTextAction() and hasText("Clone name")).fetchSemanticsNodes().isNotEmpty()
        }
        field("Clone name").performScrollTo().performTextReplacement("Zebra")
        // Making the field did not save the plant
        assertEquals(1, runBlocking { app.records.open().list(MainSpaces.collection, "ownFields") }.size)
        assertTrue(storedPlant().contains("\"Fern\""))
        // What was typed is still there when the activity is made again
        ui.activityRule.scenario.recreate()
        await(hasSetTextAction() and hasText("Zebra"))
        await(hasSetTextAction() and hasText("Big fern"))
        ui.onNodeWithText(label(R.string.plant_form_save)).performClick()
        val ownFields = runBlocking { app.records.open().list(MainSpaces.collection, "ownFields") }.single()
        ui.waitUntil(10_000) {
            runBlocking { app.records.open().list(MainSpaces.collection, "plants").single().data["ownFields"].toString() }
                .contains("Zebra")
        }
        val plant = runBlocking { app.records.open().list(MainSpaces.collection, "plants").single().data }
        assertTrue(plant.toString().contains("Big fern"))
        assertTrue(ownFields.data.toString().contains("Clone name"))
    }
}
