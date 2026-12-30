package app.stikling.today

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.work.testing.WorkManagerTestInitHelper
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.account.AccountSession
import app.stikling.account.FakeAuthServer
import app.stikling.account.FakeTokenStore
import app.stikling.account.StoredAccount
import app.stikling.collectionSpace
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.ServerCopy
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Membership
import app.stikling.core.sync.SyncState
import app.stikling.reminders.reminderScope
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import java.io.IOException
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A real SQLite collection on a signed-in viewer's device. The expired synthetic token can never authorize HTTP. */
internal open class EmptyMemorySettingsApp : StiklingApplication() {
    protected open val emptyPull = true
    val person = RecordSpace(RecordOwner.Person, id(80))
    private val collection = id(81)
    override val todayClock = object : Clock { override fun now() = Instant.parse("2027-01-03T12:00:00Z") }
    override val account = AccountSession(
        FakeTokenStore(StoredAccount("access", 0, "refresh", null, null, person.id, collection)),
        FakeAuthServer().apply { onRefresh = { throw IOException() } },
    )
    override fun onCreate() {
        WorkManagerTestInitHelper.initializeTestWorkManager(this)
        runBlocking {
            val store = records.open()
            store.saveDirectory(CollectionDirectory(person.id, listOf(Membership(collection, "Plants", CollectionRole.Viewer))))
            if (emptyPull) store.saveSyncState(person, SyncState(2, ""))
            val space = collectionSpace(person.id, collection)
            val fern = record("plants", """{"id":"${id(1)}","nickname":"Fern","acquiredOn":"2026-03-08","updatedAt":"2026-03-08T12:00:00Z"}""", space)
            store.saveFromServer(listOf(ServerCopy(fern, null)))
        }
        super.onCreate()
    }
}
internal class BeforeMemorySettingsApp : EmptyMemorySettingsApp() { override val emptyPull = false }

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp", application = EmptyMemorySettingsApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MemoryEntryTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as EmptyMemorySettingsApp

    @After fun close() = runBlocking {
        app.sync.hidden()
        app.account.signOut()
        withTimeout(10_000) { reminderScope.coroutineContext[Job]!!.children.toList().forEach { it.join() } }
        app.records.close()
    }

    private fun bring(text: String) {
        // The list is there before its rows are read
        ui.waitUntil("Today shows $text", 20_000) {
            runCatching { ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text)) }.isSuccess
        }
    }
    private fun row(id: Int) = app.getString(id).also(::bring)

    @Test fun anEmptyPullLeavesTheSeasonHiddenAfterTheActualActivityClosesAndStartsAgain() = launchAndHide()

    @Test @Config(application = BeforeMemorySettingsApp::class)
    fun noFirstSettingsPullDoesNotDisableHide() = launchAndHide()

    private fun launchAndHide() {
        ActivityScenario.launch(MainActivity::class.java).use { first ->
            ui.waitUntil(20_000) { app.sync.state.value.active?.person == app.person && app.sync.state.value.localLoaded }
            assertEquals(CollectionRole.Viewer, app.sync.state.value.active?.role)
            assertEquals(app !is BeforeMemorySettingsApp, app.sync.state.value.settingsReady)
            val see = row(R.string.memory_see)
            ui.onNodeWithText(see).performClick()
            val heading = app.getString(R.string.plant_stats_year_heading, 2026)
            ui.waitUntil(20_000) { ui.onAllNodesWithText(heading).fetchSemanticsNodes().isNotEmpty() }

            first.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            val hide = row(R.string.memory_hide)
            ui.onNodeWithText(hide).assertIsEnabled().performClick()
            ui.waitUntil(20_000) { DeviceYearChoices(app).read(app.person) == 2026 }
            row(R.string.memory_so_far)
            ui.onNodeWithText(hide).assertDoesNotExist()
        }
        // No Bundle, fake routing, callback, or replacement content: start MainActivity from scratch.
        ActivityScenario.launch(MainActivity::class.java).use {
            row(R.string.memory_so_far)
            ui.onNodeWithText(app.getString(R.string.memory_only_on_device)).assertExists()
            ui.onNodeWithText(app.getString(R.string.memory_hide)).assertDoesNotExist()
            assertEquals(2026, DeviceYearChoices(app).read(app.person))
            assertNull(DeviceYearChoices(app).read(RecordSpace(RecordOwner.Person, id(82))))
            assertTrue(runBlocking { app.records.open().list(app.person, "settings").isEmpty() })
        }
    }
}
