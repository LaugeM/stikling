package app.stikling.pots

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.account.AccountSession
import app.stikling.account.FakeAuthServer
import app.stikling.account.FakeTokenStore
import app.stikling.account.StoredAccount
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Membership
import app.stikling.reminders.reminderScope
import androidx.work.testing.WorkManagerTestInitHelper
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

private fun roleId(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

abstract class PotRoleApplication(private val role: CollectionRole) : StiklingApplication() {
    private val person = roleId(2)
    override val account = AccountSession(
        FakeTokenStore(StoredAccount("access", 0, "refresh", null, null, person, roleId(3))),
        FakeAuthServer().apply { onRefresh = { throw IOException() } },
    )

    override fun onCreate() {
        WorkManagerTestInitHelper.initializeTestWorkManager(this)
        runBlocking {
            records.open().saveDirectory(CollectionDirectory(person,
                listOf(Membership(roleId(3), "Work", role))))
        }
        super.onCreate()
    }
}

internal class PotViewerApplication : PotRoleApplication(CollectionRole.Viewer)
internal class PotHelperApplication : PotRoleApplication(CollectionRole.Helper)

abstract class PotRoleTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @After
    fun tearDown() = runBlocking {
        val app = ui.activity.application as StiklingApplication
        app.sync.hidden()
        app.account.signOut()
        withTimeout(10_000) { reminderScope.coroutineContext[Job]!!.children.toList().forEach { it.join() } }
        app.records.close()
    }

    fun thePotsRowIsHidden() {
        ui.onNodeWithText("More").performClick()
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText("Move from the web app").fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("Settings").assertExists()
        ui.onNodeWithText("Pots").assertDoesNotExist()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp", application = PotViewerApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PotsViewerTest : PotRoleTest() {
    @Test
    fun aViewerSeesNoButtons() = thePotsRowIsHidden()
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp", application = PotHelperApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PotsHelperTest : PotRoleTest() {
    @Test
    fun aHelperSeesNoPotsRow() = thePotsRowIsHidden()
}
