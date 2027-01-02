package app.stikling.plants

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.work.testing.WorkManagerTestInitHelper
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.account.AccountSession
import app.stikling.account.FakeAuthServer
import app.stikling.account.FakeTokenStore
import app.stikling.account.StoredAccount
import app.stikling.collectionSpace
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Membership
import app.stikling.reminders.reminderScope
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import java.io.IOException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp", application = OnlyAViewer::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SignedOutLeftTest {
    private val syncWith = "Sync with “Work”"

    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @After
    fun tearDown() = runBlocking {
        val app = ui.activity.application as OnlyAViewer
        // The app is still on the screen, so its timer would keep running.
        app.sync.hidden()
        app.account.signOut()
        withTimeout(10_000) { reminderScope.coroutineContext[Job]!!.children.toList().forEach { it.join() } }
        app.records.close()
    }

    @Test
    fun thePlantsTabSaysThatSignedOutPlantsAreStillHere() {
        ui.onNodeWithText("Plants").performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithText(syncWith).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Some records saved before you signed in", substring = true).assertDoesNotExist()
        // Offline, a yes opens the collection on the phone and the plant still waits
        ui.onNodeWithText(syncWith).performScrollTo().performClick()
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText("Some records saved before you signed in", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("Ivy", substring = true).assertExists()
        ui.onNodeWithText("Fern").assertDoesNotExist()
    }
}

/** Signed in and offline. The only collection is one to look at, and a plant was added before the sign-in. */
internal class OnlyAViewer : StiklingApplication() {
    private val person = id(2)
    // The token has run out and can't be renewed, so nothing here reaches a server.
    override val account = AccountSession(
        FakeTokenStore(StoredAccount("access", 0, "refresh", null, null, person, id(3))),
        FakeAuthServer().apply { onRefresh = { throw IOException() } },
    )

    override fun onCreate() {
        // The sync that can't get through asks for a job.
        WorkManagerTestInitHelper.initializeTestWorkManager(this)
        runBlocking {
            val store = records.open()
            store.saveDirectory(CollectionDirectory(person, listOf(Membership(id(3), "Work", CollectionRole.Viewer))))
            store.saveLocal(listOf(record("plants", """{"id":"${id(1)}","nickname":"Fern"}""")))
            store.saveLocal(listOf(record("plants", """{"id":"${id(4)}","nickname":"Ivy"}""", collectionSpace(person, id(3)))))
        }
        super.onCreate()
    }
}
