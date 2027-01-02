package app.stikling.plantform

import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.plantform.SpeciesLikesOffer
import app.stikling.core.storage.MainSpaces
import app.stikling.plants.PlantListDestinations
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlantOffersScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    @After fun close() = runBlocking { app.records.close() }
    private fun txt(r:Int) = app.getString(r)
    private fun waitFor(m:SemanticsMatcher) = ui.waitUntil(10_000) { ui.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }

    @Test fun anOutsideParentIsPickedWithoutSavingTheOpenChild() {
        val raw = record("plants","""{"id":"${id(1)}","nickname":"Pip","origin":"Propagated"}""")
        runBlocking { app.records.open().saveLocal(listOf(raw)) }
        val active = checkNotNull(app.sync.state.value.active)
        ui.activityRule.scenario.onActivity { it.setContent {
            StiklingTheme { PlantFormRoute(app, PlantFormSubject(id(1), false), id(7), active, 0, R.string.plants_back, leave = {}, saved = {}) }
        } }
        val parent = hasText(txt(R.string.batch_form_parent_not_mine))
        waitFor(parent)
        ui.onNode(parent).performScrollTo().performClick()
        val field = hasText(txt(R.string.plant_form_nickname)) and hasSetTextAction()
        ui.onAllNodes(field).onLast().performScrollTo().performTextInput("Synthetic parent")
        ui.onNodeWithText(txt(R.string.plant_form_tag_add)).performScrollTo().performClick()
        ui.waitUntil(10_000) {
            runBlocking { app.records.open().list(MainSpaces.collection,"plants").size == 2 } &&
                ui.onAllNodesWithText(txt(R.string.batch_form_parent_sheet)).fetchSemanticsNodes().isEmpty()
        }
        // The picker exposes its label and selected value together, including that the plant lives elsewhere.
        val outside = app.getString(R.string.plant_form_parent_not_yours, "Synthetic parent")
        val selected = hasContentDescription("${txt(R.string.plant_form_parent)}: $outside") and hasClickAction()
        waitFor(selected)
        ui.onNode(selected).performScrollTo().assertIsDisplayed()
        val plants = runBlocking { app.records.open().list(MainSpaces.collection,"plants") }
        assertEquals(raw, plants.single { it.key.id == id(1) })
        assertEquals(JsonPrimitive(true), plants.single { it.key.id != id(1) }.data["livesElsewhere"])
    }

    @Test @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun anExplicitSecondConfirmationAppliesTheOfferInDanish() {
        fun plant(n:Int, water:String) = record("plants","""{"id":"${id(n)}","genus":"Hoya","species":"carnosa","nickname":"P$n","likesWater":"$water"}""")
        val saved = plant(1,"DryOut")
        val other = plant(2,"EvenlyMoist")
        val offer = checkNotNull(SpeciesLikesOffer.after(plant(1,"DryPartly").data,saved,listOf(other)))
        runBlocking { app.records.open().saveLocal(listOf(saved,other)) }
        val active = checkNotNull(app.sync.state.value.active)
        ui.activityRule.scenario.onActivity { it.setContent {
            var show by remember { mutableStateOf(true) }
            StiklingTheme { if (show) SpeciesLikesSheet(app, active, offer, PlantFormText(app.resources,true,PlantFormUnits())) { show = false } }
        } }
        waitFor(hasText("P2"))
        val go = hasText(app.getString(R.string.plant_set_for_all,1))
        ui.onNode(go).assertIsEnabled()
        assertEquals(other,runBlocking { app.records.open().find(other.key) })
        ui.onNode(go).performScrollTo().performClick()
        ui.waitUntil(10_000) { ui.onAllNodes(go).fetchSemanticsNodes().isEmpty() }
        assertEquals(JsonPrimitive("DryOut"),runBlocking { app.records.open().find(other.key) }?.data?.get("likesWater"))
    }

    @Test fun theOfferNamesBothUnnicknamedPlantsBeforeAnyBulkWrite() {
        val source = record("plants", """{"id":"${id(1)}","genus":"Hoya","species":"carnosa","likesWater":"DryOut"}""")
        fun specimen(n: Int, qualifier: String, note: String) = record("plants",
            """{"id":"${id(n)}","genus":"Hoya","species":"carnosa","cultivar":"Leaf","nameQualifier":"$qualifier","nameNote":"$note","likesWater":"EvenlyMoist"}""")
        val cf = specimen(2, "Cf", "LM 17")
        val aff = specimen(3, "Aff", "LM 18")
        val before = JsonObject(source.data + ("likesWater" to JsonPrimitive("DryPartly")))
        val offer = checkNotNull(SpeciesLikesOffer.after(before, source, listOf(cf, aff)))
        runBlocking { app.records.open().saveLocal(listOf(source, cf, aff)) }
        val active = checkNotNull(app.sync.state.value.active)
        ui.activityRule.scenario.onActivity { it.setContent {
            var show by remember { mutableStateOf(true) }
            StiklingTheme { if (show) SpeciesLikesSheet(app, active, offer, PlantFormText(app.resources,false,PlantFormUnits())) { show = false } }
        } }
        waitFor(hasText("Hoya cf. carnosa 'Leaf' LM 17"))
        ui.onNodeWithText("Hoya aff. carnosa 'Leaf' LM 18").assertExists()
        ui.onNodeWithText(app.getString(R.string.plant_set_for_all, 2)).assertIsEnabled()
        ui.onNodeWithText(txt(R.string.plant_only_this)).performScrollTo().performClick()
        runBlocking {
            assertEquals(cf, app.records.open().find(cf.key))
            assertEquals(aff, app.records.open().find(aff.key))
        }
    }

    private fun openPlants() {
        runBlocking {
            app.records.open().saveLocal(listOf(
                record("plants", """{"id":"${id(4)}","nickname":"Pip"}"""),
                record("plants", """{"id":"${id(5)}","nickname":"Mint"}"""),
            ))
        }
        val plants = hasText(txt(R.string.plants)) and hasClickAction()
        waitFor(plants)
        ui.onNode(plants).performClick()
        waitFor(hasText(txt(R.string.label_selection_select)))
    }

    private fun back() = ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
    private fun onPlantList(m: SemanticsMatcher) {
        ui.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(m)
    }

    @Test fun bothLinksOpenFromTheOrdinaryNewPlantFormAndReturningPreservesWhatWasTyped() {
        openPlants()
        val add = hasText(txt(R.string.plant_form_add)) and hasClickAction()
        onPlantList(add)
        ui.onNode(add).performClick()
        val quick = hasText(txt(R.string.quick_title)) and hasClickAction()
        val sheet = hasText(txt(R.string.plant_form_import_sheet)) and hasClickAction()
        val nickname = hasText(txt(R.string.plant_form_nickname)) and hasSetTextAction()
        waitFor(sheet)
        ui.onNode(nickname).performScrollTo().performTextInput("Synthetic unsaved plant")
        ui.onNode(quick).performScrollTo().performClick()
        waitFor(hasText(txt(R.string.quick_names)) and hasSetTextAction())
        back()
        waitFor(sheet)
        ui.onNode(nickname).assertTextContains("Synthetic unsaved plant")
        ui.onNode(sheet).performScrollTo().performClick()
        waitFor(hasText(txt(R.string.r7_transfer_account_importtitle)))
        back()
        waitFor(quick)
        ui.onNode(nickname).assertTextContains("Synthetic unsaved plant")
        assertEquals(2, runBlocking { app.records.open().list(MainSpaces.collection, "plants").size })
    }

    @Test fun floweringOpensFromTheRealPlantsListAndBackStillHasOnlyTheSelectedPlant() {
        openPlants()
        val select = hasText(txt(R.string.label_selection_select))
        onPlantList(select)
        ui.onNode(select).performClick()
        val pip = hasText("Pip") and isToggleable()
        onPlantList(pip)
        ui.onNode(pip).performClick().assertIsOn()
        val more = hasContentDescription(txt(R.string.more)) and hasClickAction()
        onPlantList(more)
        ui.onNode(more).performClick()
        ui.onNodeWithText(txt(R.string.plant_list_flowering)).performClick()
        waitFor(hasText(txt(R.string.week_flowering_flowering_empty_title)))
        back()
        waitFor(hasText(txt(R.string.label_selection_done)))
        onPlantList(pip)
        ui.onNode(pip).assertIsOn()
        val mint = hasText("Mint") and isToggleable()
        onPlantList(mint)
        ui.onNode(mint).assertIsOff()
    }

    @Test fun thePlantsMoreMenuOpensTheExistingFloweringCalendar() {
        var route = ""
        ui.activityRule.scenario.onActivity { it.setContent {
            StiklingTheme { PlantListDestinations(false, { route = it }, {}) }
        } }
        ui.onNodeWithContentDescription(txt(R.string.more)).performClick()
        ui.onNodeWithText(txt(R.string.plant_list_flowering)).performClick()
        ui.runOnIdle { assertEquals("flowering:",route) }
    }
}
