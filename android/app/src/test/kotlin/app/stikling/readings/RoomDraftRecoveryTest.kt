package app.stikling.readings

import androidx.compose.material3.*
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.*
import androidx.compose.ui.unit.Density
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.Restart
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Isolated saved-state recovery at large text; not a claim of a physical TalkBack or phone run. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],qualifiers="en-rGB-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoomDraftRecoveryTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @Test fun changingAFieldAtDoubleTextSizeSurvivesRebuildingTheSavedState() {
        val restart=Restart(ui)
        val id="a2000000-0000-4000-8000-000000000022"
        val raw=RawRecord.read(MainSpaces.collection,"growLights","{\"id\":\""+id+"\",\"name\":\"Before\"}")
        restart.show {
            val density=LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density,2f)) {
                val d=rememberRoomDraft(ActiveRecords().person)
                if(!d.open)Button(onClick={d.start(raw,mapOf("name" to "Before"))}){Text("Open lamp")}
                else BoxField(d,"name","Lamp name")
            }
        }
        ui.onNodeWithText("Open lamp").performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("A different lamp")
        restart.now()
        ui.onNode(hasSetTextAction()).assertTextContains("A different lamp")
    }

    @Test fun controlsAreDisabledWhileTheSubmittedValuesWaitForTheWriteLock() {
        val entered=CompletableDeferred<Unit>()
        val release=CompletableDeferred<Unit>()
        var stored=""
        Restart(ui).show {
            val scope=rememberCoroutineScope()
            val actions=remember(scope){ScreenActions(scope,{true})}
            val draft=remember {RoomDraft(mutableStateOf("")).apply {start(null,mapOf("name" to "A","placeId" to "first"))}}
            Column {
                if(draft.open){
                    BoxField(draft,"name","Lamp name",actions=actions)
                    RadioRow("Second room",draft.values["placeId"]=="second",actions){draft.set("placeId","second")}
                    Button(onClick={
                        val submitted=draft.values
                        actions.run(done=draft::close){entered.complete(Unit);release.await();stored=submitted.getValue("name")+":"+submitted.getValue("placeId")}
                    },enabled=!actions.busy){Text("Save")}
                } else Text("Closed")
            }
        }
        try {
            ui.onNodeWithText("Save").performClick()
            ui.waitUntil(10_000){entered.isCompleted}
            ui.onNodeWithText("A").assertIsNotEnabled()
            ui.onNodeWithText("Second room").assertIsNotEnabled()
        } finally {release.complete(Unit)}
        ui.waitUntil(10_000){ui.onAllNodesWithText("Closed").fetchSemanticsNodes().isNotEmpty()}
        assertEquals("A:first",stored)
    }
}
