package app.stikling.account

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.app.ActivityOptionsCompat
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApp
import app.stikling.StiklingTheme
import app.stikling.SyncStatus
import app.stikling.core.sync.CollectionRole
import app.stikling.today.TodayUi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w393dp-h852dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AccountDataScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val title get() = ui.activity.getString(R.string.account_export_download)
    private var launches = 0
    private var code = -1
    private val registry = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, contract.createIntent(ui.activity, input).action)
            code = requestCode
            launches++
        }
    }
    private val owner = object : ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry = registry
    }
    private fun answer(result: Int, uri: Uri? = null) = ui.runOnIdle {
        registry.dispatchResult(code, result, uri?.let { Intent().setData(it) })
    }

    @Test @Config(qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2f)
    fun fromTodayAViewerCanChooseAFolderCancelAndRetryAtDoubleTextSize() {
        val session = AccountSession(FakeTokenStore(StoredAccount("synthetic", Long.MAX_VALUE, "made-up", "Test", null)), FakeAuthServer())
        var login: Login? = null
        runBlocking { session.observe { login = it } }
        val active = ActiveRecords(login, "11111111-1111-4111-8111-111111111111", "22222222-2222-4222-8222-222222222222", CollectionRole.Viewer)
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                        StiklingApp(session, TodayUi.Loading, SyncStatus(signedIn = true, localLoaded = true, active = active, accountLogin = login),
                            refresh = {}, collection = CollectionView(), plants = { _, _ -> }, onStartRound = {},
                            systemColours = false, systemColoursAvailable = false, onSystemColoursChanged = {})
                    }
                }
            }
        }
        ui.onNodeWithText(ui.activity.getString(R.string.more)).performClick()
        ui.onNodeWithText(title).performScrollTo().assertIsEnabled().performClick()
        ui.onNodeWithText(title).assertIsNotEnabled()
        assertEquals(1, launches)
        answer(Activity.RESULT_CANCELED)
        ui.onNodeWithText(title).assertIsEnabled()
        val measured = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(title, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(measured)
        val label = measured.single()
        assertFalse(label.didOverflowHeight)
        assertTrue(label.lineCount > 0)
        for (i in 0 until label.lineCount) {
            assertFalse(label.isLineEllipsized(i))
            assertTrue(label.getLineRight(i) - label.getLineLeft(i) <= label.size.width + 1)
        }
        ui.onNodeWithText(title).performClick()
        assertEquals(2, launches)
        answer(Activity.RESULT_CANCELED)
        runBlocking { session.signOut() }
        ui.onNodeWithText(title).assertDoesNotExist()
    }

    @Test
    fun pickerResultStartsOneWriteAndAnErrorAllowsANewAttempt() {
        val login = Login("synthetic")
        val chosen = Uri.parse("content://example.invalid/tree/chosen")
        val gate = CompletableDeferred<Unit>()
        var writes = 0
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                        AccountSection(AccountState.SignedIn("Test", null), false, false, {}, {}, download = {
                            AccountDataControl(login, false) { tree ->
                                assertEquals(chosen, tree)
                                if (++writes == 1) {
                                    gate.await()
                                    throw java.io.IOException("Synthetic disconnection")
                                }
                                if (writes == 2) AccountZipReceipt.Confirmed("stikling-data-2026-10-12.zip")
                                else AccountZipReceipt.CheckFolder
                            }
                        })
                    }
                }
            }
        }
        ui.onNodeWithText(title).performClick()
        answer(Activity.RESULT_OK, chosen)
        ui.onNodeWithText(ui.activity.getString(R.string.account_export_preparing)).assertExists()
        ui.onNodeWithText(title).assertIsNotEnabled()
        gate.complete(Unit)
        val failure = ui.activity.getString(R.string.account_export_failed)
        ui.waitUntil(7_000) { ui.onAllNodesWithText(failure).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(title).assertIsEnabled().performClick()
        answer(Activity.RESULT_OK, chosen)
        val saved = ui.activity.getString(R.string.account_export_saved, "stikling-data-2026-10-12.zip")
        ui.waitUntil(7_000) { ui.onAllNodesWithText(saved).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(2, writes)
        ui.onNodeWithText(title).performClick()
        answer(Activity.RESULT_OK, chosen)
        val check = ui.activity.getString(R.string.account_export_check_folder)
        ui.waitUntil(7_000) { ui.onAllNodesWithText(check).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(saved).assertDoesNotExist()
    }

    @Test
    fun aDownloadGoesOnWhileAnotherPageIsOpenAndShowsItsFileOnReturn() {
        val login = Login("synthetic")
        val gate = CompletableDeferred<Unit>()
        var shown by mutableStateOf(true)
        var writes = 0
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                        if (shown) AccountSection(AccountState.SignedIn("Test", null), false, false, {}, {}, download = {
                            AccountDataControl(login, false) {
                                writes++
                                gate.await()
                                AccountZipReceipt.Confirmed("stikling-data-2026-10-12.zip")
                            }
                        })
                    }
                }
            }
        }
        // The page goes away while the folder chooser is open, so its answer can't come any more.
        ui.onNodeWithText(title).performClick()
        ui.runOnIdle { shown = false }
        ui.onNodeWithText(title).assertDoesNotExist()
        ui.runOnIdle { shown = true }
        ui.onNodeWithText(title).assertIsEnabled().performClick()
        answer(Activity.RESULT_OK, Uri.parse("content://example.invalid/tree/chosen"))
        ui.onNodeWithText(title).assertIsNotEnabled()

        ui.runOnIdle { shown = false }
        ui.onNodeWithText(title).assertDoesNotExist()
        ui.runOnIdle { shown = true }
        ui.onNodeWithText(ui.activity.getString(R.string.account_export_preparing)).assertExists()
        ui.onNodeWithText(title).assertIsNotEnabled()

        ui.runOnIdle { shown = false }
        gate.complete(Unit)
        ui.waitForIdle()
        ui.runOnIdle { shown = true }
        val saved = ui.activity.getString(R.string.account_export_saved, "stikling-data-2026-10-12.zip")
        ui.waitUntil(7_000) { ui.onAllNodesWithText(saved).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, writes)
    }
}
