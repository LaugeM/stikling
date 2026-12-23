package app.stikling.supplies

import androidx.activity.compose.setContent
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.work.testing.WorkManagerTestInitHelper
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.AccountSession
import app.stikling.account.FakeAuthServer
import app.stikling.account.FakeTokenStore
import app.stikling.account.StoredAccount
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Membership
import app.stikling.reminders.reminderScope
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

private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

/** The role comes from the sign-in here, so the pages decide for themselves what a viewer is offered. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp", application = OnlyAViewer::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SuppliesViewerTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    private val application get() = app.activity.application as OnlyAViewer

    @After
    fun tearDown() = runBlocking {
        application.sync.hidden()
        application.account.signOut()
        withTimeout(10_000) { reminderScope.coroutineContext[Job]!!.children.toList().forEach { it.join() } }
        application.records.close()
    }

    private fun waitFor(text: String) =
        app.waitUntil(10_000) { app.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    private fun open(row: String) {
        app.waitUntil(10_000) { application.sync.state.value.active?.role == CollectionRole.Viewer }
        val view = application.collectionView.value
        app.activityRule.scenario.onActivity { it.setContent { StiklingTheme { SuppliesScreen(view, onBack = {}) } } }
        waitFor("Everything you buy")
        app.onNodeWithText(row).performScrollTo().performClick()
    }

    @Test
    fun aViewerIsOfferedNothingOnTheStock() {
        open("Stock")
        waitFor("LECA")
        for (label in listOf("Add a supply", "Have it", "Bought…", "Counted…", "Edit", "Delete")) app.onNodeWithText(label).assertDoesNotExist()
    }

    @Test
    fun aViewerIsOfferedNothingOnTheShoppingList() {
        open("Shopping list")
        waitFor("Labels")
        app.onNode(hasSetTextAction()).assertDoesNotExist()
        app.onNodeWithText("Remove").assertDoesNotExist()
        app.onNodeWithContentDescription("Bought LECA").assertDoesNotExist()
    }
}

/** Signed in and offline, in a collection the person may only look at. */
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
            val space = RecordSpace(RecordOwner.Collection, "${person}_${id(3)}")
            fun record(kind: String, n: Int, json: String) = RawRecord.read(space, kind, """{"id":"${id(n)}",$json}""")
            store.saveDirectory(CollectionDirectory(person, listOf(Membership(id(3), "Work", CollectionRole.Viewer))))
            store.saveLocal(listOf(
                record("supplies", 1, """"name":"LECA","kind":"Mixing","unit":"Litres""""),
                record("supplyEntries", 11, """"supplyId":"${id(1)}","kind":"RunningLow","at":"2024-01-01T00:00:00Z""""),
                record("shoppingItems", 20, """"text":"Labels""""),
            ))
        }
        super.onCreate()
    }
}
