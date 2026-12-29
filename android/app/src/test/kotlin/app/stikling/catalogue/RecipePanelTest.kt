package app.stikling.catalogue

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.R
import app.stikling.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.pots.PotViewerApplication
import app.stikling.pots.PotHelperApplication
import app.stikling.pots.PotRoleApplication
import app.stikling.reminders.reminderScope
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],qualifiers="en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RecipePanelTest : GardenUiHarness() {
    @Test
    @Config(sdk=[34],qualifiers="en-rGB-w640dp-h360dp-land")
    fun aLongRecipeAtDoubleTextSizeKeepsTheDoseActionAndNamedReturnReachable() {
        val name = "Synthetic recipe with a long plant name"
        add("treatmentRecipes", name, ""","ingredients":[{"name":"First","amount":1,"unit":"Drops","per":1,"perUnit":"Litres"},{"name":"Second","amount":2,"unit":"Drops","per":1,"perUnit":"Litres"}]""")
        var returned by mutableStateOf(false)
        show { v ->
            val density = androidx.compose.ui.platform.LocalDensity.current
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides
                androidx.compose.ui.unit.Density(density.density,2f)) {
                if (returned) androidx.compose.material3.Text("Parent page reached")
                else RecipesScreen(v,R.string.feeds_back_to_supplies,"22222222-2222-4222-a222-222222222222") { returned=true }
            }
        }
        waitFor(name)
        rule.onNodeWithText("First · 1 drop/L").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Second · 2 drops/L").performScrollTo().assertIsDisplayed()
        val measure = rule.activity.getString(R.string.feeds_recipes_mix_batch)
        rule.onNode(hasClickAction() and hasText(measure)).performScrollTo().assertIsDisplayed()
        rule.onNode(hasClickAction() and hasText("Supplies")).performScrollTo().performClick()
        waitFor("Parent page reached")
        Assert.assertEquals(1,runBlocking { app.records.open().list(space,"treatmentRecipes") }.size)
    }

    @Test fun recipesSheetAcceptsANameAndSaveClosesOnlyAfterTheRecordIsWritten(){
        show{RecipesScreen(it,back={})};waitFor("Add recipe")
        rule.onNodeWithText("Add recipe").performScrollTo().performClick()
        rule.waitUntil(12000){rule.onAllNodes(hasSetTextAction() and hasText("Name")).fetchSemanticsNodes().isNotEmpty()}
        rule.onNode(hasSetTextAction() and hasText("Name")).performTextReplacement("Synthetic recipe")
        // The list behind the sheet has a button with the same words
        rule.onAllNodes(hasClickAction() and hasText("Add recipe")).onLast().performScrollTo().performClick()
        fun rows()=runBlocking {app.records.open().list(space,"treatmentRecipes")}
        // The fields can't be typed in while the form saves, so they also seem gone before the row is written
        rule.waitUntil(15000) {
            shadowOf(Looper.getMainLooper()).idle()
            rows().isNotEmpty() && rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() && seen("Synthetic recipe")
        }
        Assert.assertEquals("Synthetic recipe",rows().single().data.txt("name"))
    }

    @Test fun typedRecipeSurvivesProcessRestorationAndCancelAsksBeforeDiscarding() {
        var registry by mutableStateOf(androidx.compose.runtime.saveable.SaveableStateRegistry(null){true})
        var alive by mutableStateOf(true)
        var owner by mutableStateOf<androidx.lifecycle.ViewModelStoreOwner>(rule.activity)
        show{ v -> if(alive) CompositionLocalProvider(
            androidx.compose.runtime.saveable.LocalSaveableStateRegistry provides registry,
            androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner provides owner
        ) { RecipesScreen(v,back={}) } }
        waitFor("Add recipe");rule.onNodeWithText("Add recipe").performScrollTo().performClick()
        val field=hasSetTextAction() and hasText("Name")
        rule.waitUntil(12000){rule.onAllNodes(field).fetchSemanticsNodes().isNotEmpty()}
        rule.onNode(field).performTextReplacement("Draft after a restart");rule.waitForIdle()
        val saved=rule.runOnUiThread {registry.performSave()}
        rule.runOnUiThread{alive=false};rule.waitForIdle()
        rule.runOnUiThread{
            owner=object:androidx.lifecycle.ViewModelStoreOwner,androidx.lifecycle.HasDefaultViewModelProviderFactory {
                override val viewModelStore=androidx.lifecycle.ViewModelStore()
                override val defaultViewModelProviderFactory get()=rule.activity.defaultViewModelProviderFactory
                override val defaultViewModelCreationExtras get()=rule.activity.defaultViewModelCreationExtras
            }
            registry=androidx.compose.runtime.saveable.SaveableStateRegistry(saved){true};alive=true
        }
        waitFor("Draft after a restart")
        rule.onNode(hasClickAction() and hasText("Cancel")).performScrollTo().performClick()
        waitFor("Leave without saving?")
        rule.onNodeWithText("Keep editing").performClick();waitFor("Draft after a restart")
        Assert.assertTrue(runBlocking {app.records.open().list(space,"treatmentRecipes")}.isEmpty())
    }


    private fun rolePage(role:CollectionRole, recipe:Boolean) {
        rule.waitUntil(15000){shadowOf(Looper.getMainLooper()).idle();app.sync.state.value.active?.role==role}
        val active=requireNotNull(app.sync.state.value.active);val v=CollectionView(active.space,234L)
        if(recipe) {
            val row=RawRecord.read(active.space,"treatmentRecipes","""{"id":"22222222-2222-4222-a222-222222222222","name":"Synthetic calculation","keepsMonths":3,"ingredients":[],"deletedAt":null}""")
            runBlocking{app.records.open().saveLocal(listOf(row))}
        }
        app.collectionView.value=v
        rule.activityRule.scenario.onActivity{a->a.setContent{StiklingTheme {
            if(recipe) RecipesScreen(v,back={}) else FeedsScreen(v,{}, {})
        }}}
        if(recipe){
            waitFor("Synthetic calculation")
            rule.onNodeWithText("Mix a batch").performScrollTo().performClick()
            rule.waitUntil(10000){rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()}
            rule.onNodeWithText("Mixed a bottle").assertDoesNotExist()
            rule.onNodeWithText("Save changes").assertDoesNotExist()
        }else {
            waitFor("No feeds yet.")
            rule.onNodeWithText("+ Add a feed").assertDoesNotExist()
            rule.onNodeWithText("Fertiliser and products").assertDoesNotExist()
        }
    }

    @Test @Config(application=PotViewerApplication::class)
    fun viewersCanReadFeedsButNeverOpenTheirEditor()=rolePage(CollectionRole.Viewer,false)

    @Test @Config(application=PotHelperApplication::class)
    fun helpersCanCalculateButCannotSaveABottle()=rolePage(CollectionRole.Helper,true)

}
