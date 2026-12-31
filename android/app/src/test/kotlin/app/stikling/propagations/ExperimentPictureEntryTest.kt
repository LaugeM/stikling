package app.stikling.propagations

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.R
import app.stikling.account.Login
import app.stikling.core.model.GrowingMedium
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Membership
import app.stikling.photos.forgetFileProviderFolders
import app.stikling.today.TodayUi
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowActivity

/** Only synthetic local records, a Robolectric document result and an inspected chooser. Nothing is sent. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w400dp-h850dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExperimentPictureEntryTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val name = "Forsøg / Tray!"
    private val collection = "fe310000-0000-4000-8000-000000000001"
    private val person = "fe320000-0000-4000-8000-000000000001"

    @After fun close() = runBlocking { app.records.close() }

    private fun waitFor(matcher: SemanticsMatcher) = ui.waitUntil(20_000) {
        ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    }

    private fun action(id: Int) = hasText(app.getString(id)) and hasClickAction()
    private fun sheetAction(id: Int) = action(id) and hasAnyAncestor(isDialog())
    private fun tap(matcher: SemanticsMatcher) {
        waitFor(matcher); ui.onNode(matcher).performScrollTo().performClick()
    }

    private fun open(role: CollectionRole, owner: Boolean = false,
                     previewRevision: () -> Long? = { null }): Pair<Restart, List<RawRecord>> {
        val active = ActiveRecords(Login(person), person, collection, role)
        val rows = GrowingMedium.entries.mapIndexed { i, medium ->
            val id = "fe330000-0000-4000-8000-" + (i + 1).toString().padStart(12, '0')
            val rooted = if (i == 0) ""","rootedOn":"2026-03-01"""" else ""
            RawRecord.read(active.space, "propagations",
                """{"id":"$id","nickname":"Seedling $i","type":"Seed","initialCount":1,"experiment":"$name","medium":"${medium.name}","startedOn":"2026-03-01"$rooted}""")
        }
        runBlocking { app.records.open().saveLocal(rows) }
        val application = app
        ui.runOnIdle {
            application.testStatus().value = SyncStatus(signedIn = true, localLoaded = true, active = active,
                memberships = listOf(Membership(collection, "Test tray", role, isOwner = owner)))
            application.collectionView.value = CollectionView(active.space, 7)
        }
        val restart = Restart(ui)
        restart.show {
            val status by application.sync.state.collectAsState()
            val source by application.collectionView.collectAsState()
            val listed = previewRevision()?.let { source.copy(revision = it) } ?: source
            StiklingApp(application.account, TodayUi.Loading, status, {}, listed, plants = { _, _ -> },
                onStartRound = {}, systemColours = false, systemColoursAvailable = false, onSystemColoursChanged = {})
        }
        waitFor(action(R.string.propagate))
        ui.onNode(action(R.string.propagate)).performClick()
        val share = hasContentDescription(application.getString(R.string.prop_result_share, name))
        ui.waitUntil(20_000) {
            runCatching { ui.onNode(hasScrollToIndexAction()).performScrollToKey("experiment:$name") }.isSuccess
        }
        ui.onNode(share).performScrollTo().performClick()
        if (previewRevision() == null) waitFor(sheetAction(R.string.swap_pictures_save) and isEnabled())
        else waitFor(hasText(application.getString(R.string.swap_pictures_draw_failed)))
        return restart to rows
    }

    private fun chooseStory() {
        val label = app.getString(R.string.swap_pictures_size)
        tap(hasText("$label:", substring = true) and hasClickAction() and hasAnyAncestor(isDialog()))
        tap(hasText("9:16") and hasClickAction())
        val description = app.getString(R.string.prop_result_more, 1)
        waitFor(hasContentDescription(description, substring = true))
        waitFor(sheetAction(R.string.swap_pictures_save) and isEnabled())
    }

    private fun requestSave(): ShadowActivity.IntentForResult {
        val save = sheetAction(R.string.swap_pictures_save) and isEnabled()
        waitFor(save)
        val click = ui.onNode(save).performScrollTo().fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        ui.runOnIdle { click(); click() }
        var picker: ShadowActivity.IntentForResult? = null
        ui.waitUntil(20_000) {
            picker = shadowOf(ui.activity).nextStartedActivityForResult
            picker != null
        }
        val request = checkNotNull(picker)
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, request.intent.action)
        assertEquals("image/jpeg", request.intent.type)
        assertEquals("stikling-forsøg-tray-result.jpg", request.intent.getStringExtra(Intent.EXTRA_TITLE))
        assertNull(shadowOf(ui.activity).nextStartedActivityForResult)
        return request
    }

    private fun verifyExport(role: CollectionRole, owner: Boolean = false) {
        val (restart, rows) = open(role, owner)
        chooseStory()
        val zeroDays = if (app.getString(R.string.today_language) == "da") "1 af 1, 0 dage" else "1 of 1, 0 days"
        ui.onNodeWithContentDescription(zeroDays, substring = true).assertExists()
        val picker = requestSave()
        val output = File(app.cacheDir, "synthetic-tray-output.jpg")
        try {
            // A new process need not have the same in-memory revision, but owner, rows and pictures match.
            restart.stop()
            ui.runOnIdle { app.collectionView.value = app.collectionView.value.copy(revision = 0) }
            restart.start()
            // Save is also disabled during the first draw. Wait for the restored story preview.
            waitFor(hasContentDescription(zeroDays, substring = true))
            waitFor(sheetAction(R.string.swap_pictures_save) and !isEnabled())
            ui.activityRule.scenario.onActivity {
                assertTrue(it.activityResultRegistry.dispatchResult(picker.requestCode, Activity.RESULT_OK,
                    Intent().setData(Uri.fromFile(output))))
            }
            waitFor(hasText(app.getString(R.string.swap_pictures_saved)))
            val picture = requireNotNull(BitmapFactory.decodeFile(output.path))
            try {
                assertEquals(1080, picture.width); assertEquals(1920, picture.height)
                // No footer text or row may sit underneath the host's story controls (the last fifth).
                for (y in 1548 until picture.height step 3) for (x in 0 until picture.width step 5) {
                    val pixel = picture.getPixel(x, y)
                    assertTrue("Unexpected ink at $x,$y", minOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel)) > 246)
                }
            } finally { picture.recycle() }
            forgetFileProviderFolders()
            tap(sheetAction(R.string.swap_pictures_share) and isEnabled())
            var chooser: Intent? = null
            ui.waitUntil(20_000) { chooser = shadowOf(ui.activity).nextStartedActivity; chooser?.action == Intent.ACTION_CHOOSER }
            val send = requireNotNull(chooser).getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
            assertEquals(Intent.ACTION_SEND, send.action)
            assertEquals("image/jpeg", send.type)
            assertEquals(1, send.clipData!!.itemCount)
            val chosen = send.clipData!!.getItemAt(0).uri
            assertEquals("content", chosen.scheme)
            assertEquals("stikling-forsøg-tray-result.jpg", chosen.lastPathSegment)
            assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertArrayEquals(output.readBytes(), app.contentResolver.openInputStream(chosen)!!.use { it.readBytes() })
            runBlocking { rows.forEach { assertEquals(it, app.records.open().find(it.key)) } }
        } finally { output.delete() }
    }

    @Test fun ownerCanSaveTheSamePictureThatTheChooserHoldsOffline() = verifyExport(CollectionRole.Editor, owner = true)

    @Test @Config(qualifiers = "da-rDK-w360dp-h800dp", fontScale = 2f)
    fun viewerCanRestoreTheDanishResultAndSaveAtDoubleTextSize() = verifyExport(CollectionRole.Viewer)

    @Test fun anotherSizeClearsTheFailedPreviewAndCanBeSaved() {
        // The list was read at 6, but the local media is already at 7; the first real drawing is refused.
        open(CollectionRole.Editor, previewRevision = { 6L })
        val failure = hasText(app.getString(R.string.swap_pictures_draw_failed))
        ui.onNode(failure).assertExists()
        ui.onNode(sheetAction(R.string.swap_pictures_save)).assertIsNotEnabled()
        // The synthetic media now matches the unchanged list. Only picking a different size starts a new draw.
        ui.runOnIdle { app.collectionView.value = app.collectionView.value.copy(revision = 6) }
        chooseStory()
        ui.onNode(failure).assertDoesNotExist()
        ui.onNode(sheetAction(R.string.swap_pictures_save)).assertIsEnabled()
    }

    @Test fun aSuccessfulSaveDoesNotHideTheReasonAnUnchangedPictureCannotBeRedrawn() {
        val listedRevision = mutableStateOf<Long?>(null)
        open(CollectionRole.Editor, previewRevision = { listedRevision.value })
        val request = requestSave()
        val output = File(app.cacheDir, "synthetic-preview-receipt.jpg")
        try {
            ui.activityRule.scenario.onActivity {
                it.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK,
                    Intent().setData(Uri.fromFile(output)))
            }
            val saved = hasText(app.getString(R.string.swap_pictures_saved))
            waitFor(saved)
            assertTrue(output.length() > 0)
            // Same picture and owner. Its new source revision is not locally available, so this draw fails.
            ui.runOnIdle { listedRevision.value = 8 }
            waitFor(hasText(app.getString(R.string.swap_pictures_draw_failed)))
            ui.onNode(saved).assertExists()
            ui.onNode(sheetAction(R.string.swap_pictures_save)).assertIsNotEnabled()
            ui.onNode(sheetAction(R.string.swap_pictures_share)).assertIsNotEnabled()
        } finally { output.delete() }
    }

    @Test fun helperCanPreviewTheResultWithoutEditAccess() {
        app.getSharedPreferences("share-card", 0).edit().putString("picture", "4:5").apply()
        open(CollectionRole.Helper)
        waitFor(hasText(app.getString(R.string.swap_pictures_size) + ": 4:5"))
        chooseStory()
        assertEquals("9:16", app.getSharedPreferences("share-card", 0).getString("picture", null))
        ui.onNode(sheetAction(R.string.swap_pictures_share)).assertIsEnabled()
    }

    @Test fun changedResultWhileTheEditorIsPickingDoesNotWriteTheOldJpeg() {
        val (_, rows) = open(CollectionRole.Editor)
        val picker = requestSave()
        val changed = RawRecord.read(rows.first().key.space, "propagations",
            rows.first().json.replace("\"initialCount\":1", "\"initialCount\":5"))
        runBlocking { app.records.open().saveLocal(listOf(changed)) }
        ui.runOnIdle { app.collectionView.value = app.collectionView.value.copy(revision = 8) }
        waitFor(hasContentDescription("5 of 5", substring = true))
        val output = File(app.cacheDir, "synthetic-unchanged.jpg").apply { writeText("unchanged") }
        try {
            ui.activityRule.scenario.onActivity {
                it.activityResultRegistry.dispatchResult(picker.requestCode, Activity.RESULT_OK, Intent().setData(Uri.fromFile(output)))
            }
            waitFor(hasText(app.getString(R.string.swap_pictures_save_failed)))
            assertEquals("unchanged", output.readText())
        } finally { output.delete() }
    }
}
