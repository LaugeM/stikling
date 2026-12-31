package app.stikling.plantform

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.work.testing.WorkManagerTestInitHelper
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.AccountSession
import app.stikling.account.FakeAuthServer
import app.stikling.account.FakeTokenStore
import app.stikling.account.StoredAccount
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Membership
import app.stikling.plants.OpenPages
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

/** A helper looks after the plants, so nothing on screen offers to change them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp", application = OnlyAHelper::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlantFormHelperTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as OnlyAHelper

    @After
    fun tearDown() = runBlocking {
        app.sync.hidden()
        app.account.signOut()
        withTimeout(10_000) { reminderScope.coroutineContext[Job]!!.children.toList().forEach { it.join() } }
        app.records.close()
    }

    private fun await(what: SemanticsMatcher) = ui.waitUntil("Shows ${what.description}", 10_000) { ui.onAllNodes(what).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun aHelperIsOfferedNoWayIn() {
        ui.onNodeWithText("Plants").performClick()
        await(hasText("Fern"))
        ui.onNodeWithText("Add plant").assertDoesNotExist()
        ui.onNodeWithText("Fern").performClick()
        await(hasText("About this plant"))
        ui.onNodeWithContentDescription("Edit plant").assertDoesNotExist()
        ui.onNodeWithContentDescription("More about this plant").performClick()
        await(hasText("Print its story") and hasClickAction())
        ui.onNodeWithText("Print a label").assertHasClickAction()
        // The helper may read and print, but must have no route from this sheet into an edit.
        listOf("Edit plant", "Add plant", "Delete plant", "Move", "Start a propagation", "Share and print").forEach {
            ui.onAllNodes(hasText(it) and hasClickAction()).assertCountEquals(0)
        }
        val reads = hasText("Print its story") or hasText("Print a label") or hasText("Share") or hasText("Describe my plant")
        val labelledAction = SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Text) and
            hasAnyAncestor(isDialog()) and hasClickAction()
        ui.onAllNodes(labelledAction).assertCountEquals(4)
        ui.onAllNodes(labelledAction).assertAll(reads)
    }

    @Test
    fun aFormThatWasOpenWhenTheRoleChangedCantBeSaved() {
        await(hasText("Plants"))
        ui.waitUntil(10_000) { app.sync.state.value.active?.role == CollectionRole.Helper }
        val view = app.collectionView.value
        ui.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { OpenPages(app, view, listOf("edit:${id(1)}|${id(70)}"), R.string.plants_back) {} } }
        }
        await(hasSetTextAction() and hasText("Genus"))
        ui.onNodeWithText("You can't change plants in this collection.").assertExists()
        ui.onNode(hasText("Save") and hasClickAction()).assertIsNotEnabled()
    }
}

/** Signed in and offline, in a collection where the person is a helper. */
internal class OnlyAHelper : StiklingApplication() {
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
            store.saveDirectory(CollectionDirectory(person, listOf(Membership(id(3), "Work", CollectionRole.Helper))))
            store.saveLocal(listOf(record("plants", """{"id":"${id(1)}","nickname":"Fern"}""", RecordSpace(RecordOwner.Collection, "${person}_${id(3)}"))))
        }
        super.onCreate()
    }
}
