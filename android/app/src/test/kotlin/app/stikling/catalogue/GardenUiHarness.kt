package app.stikling.catalogue

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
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

abstract class GardenUiHarness {
    @get:Rule val rule=createAndroidComposeRule<MainActivity>()
    protected val app get()=rule.activity.application as StiklingApplication
    protected val space=MainSpaces.collection
    protected fun seen(label:String)=rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    protected fun waitFor(label:String) {
        try {
            rule.waitUntil(15000){shadowOf(Looper.getMainLooper()).idle();seen(label)}
        } catch(e:Exception) {
            throw AssertionError("Could not find '$label': "+rule.onRoot(useUnmergedTree=true).printToString(20),e)
        }
    }
    internal fun show(content:@Composable (CollectionView)->Unit) {
        val v=CollectionView(space,revision=123L)
        app.collectionView.value=v
        rule.waitUntil(12000){shadowOf(Looper.getMainLooper()).idle();app.sync.state.value.active!=null}
        rule.activityRule.scenario.onActivity{a->a.setContent{StiklingTheme {content(v)}}}
    }
    protected fun add(kind:String,name:String,extra:String="") {
        val r=RawRecord.read(space,kind,"""{"id":"22222222-2222-4222-a222-222222222222","name":"$name","createdAt":"2026-12-01T10:00:00Z","updatedAt":"2026-12-01T10:00:00Z","deletedAt":null$extra}""")
        runBlocking{app.records.open().saveLocal(listOf(r))}
    }
    @After fun close() {
        app.sync.hidden()
        if(app is PotRoleApplication) runBlocking{withTimeout(10000){app.account.signOut()}}
        val pending=checkNotNull(reminderScope.coroutineContext[Job])
        rule.waitUntil(12000){shadowOf(Looper.getMainLooper()).idle();pending.children.none()}
        runBlocking{withTimeout(10000){app.records.close()}}
    }
}
