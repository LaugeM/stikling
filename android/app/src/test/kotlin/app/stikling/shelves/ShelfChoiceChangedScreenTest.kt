package app.stikling.shelves

import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.R
import app.stikling.core.storage.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],qualifiers="en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShelfChoiceChangedScreenTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    private val app get()=ui.activity.application as StiklingApplication
    private val space=MainSpaces.collection
    private fun id(n:Int)="ac300000-0000-4000-8000-"+n.toString().padStart(12,'0')
    private fun row(kind:String,n:Int,fields:String)=RawRecord.read(space,kind,"""{"id":"${id(n)}",$fields}""")
    private fun text(id:Int)=ui.activity.getString(id)
    private fun see(label:String){ui.waitUntil(20_000){ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()}}
    private fun tap(label:String){see(label);ui.onNode(hasText(label) and hasClickAction()).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)}
    @After fun finish()= runBlocking { app.records.close() }

    @Test fun changingTheSubjectBetweenOpeningThePickerAndSavingShowsWhyNoDotWasAdded() {
        val store=runBlocking { app.records.open() }
        val picture=row("photos",2,""""subjectType":"Place","subjectId":"${id(1)}"""")
        val edited=row("plants",3,""""nickname":"Trial fern","status":"Died","future":42""")
        runBlocking { store.saveLocal(listOf(row("places",1,""""name":"Trial room""""),picture,
            row("plants",3,""""nickname":"Trial fern""""))) }
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            StiklingTheme { ShelfPhotoScreen(CollectionView(space),id(2),{},{}) }
        } }
        tap(text(R.string.shelf_photos_mark_plants))
        tap(text(R.string.shelf_photos_pick_title))
        see("Trial fern")
        // No visible reload yet. The same choice is invalid by the time the transaction begins.
        runBlocking { store.saveLocal(listOf(edited)) }
        tap("Trial fern")
        see(text(R.string.shelf_choice_changed))
        assertTrue(runBlocking {store.list(space,"photoMarks")}.isEmpty())
        assertEquals(edited.json,runBlocking {store.find(edited.key)}!!.json)
        tap(text(R.string.shelf_mark_done))
        see(text(R.string.shelf_photos_mark_plants))
    }
}
