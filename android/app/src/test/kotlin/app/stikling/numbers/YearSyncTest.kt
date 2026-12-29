package app.stikling.numbers

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.PhotoSize
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The year page while a sync is at work, and what is left on the phone after it. All made up and local. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class YearSyncTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val application get() = ui.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    private val photo = "00000000-0000-4000-8000-000000000611"
    private lateinit var store: RecordStore
    private lateinit var owner: ActiveRecords
    private var gate: CompletableDeferred<Unit>? = null
    private var code: Int? = null
    private val picker = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
            options: ActivityOptionsCompat?) {
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, (input as Intent).action)
            code = requestCode
        }
    }
    private val pickerOwner = object : ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry = picker
    }
    private val output by lazy { File.createTempFile("year-sync-", ".jpg", application.cacheDir) }

    @After fun close() = runBlocking { application.records.close() }

    private fun string(id: Int, vararg args: Any) = ui.activity.getString(id, *args)
    private val save get() = string(R.string.numbers_year_save)
    private val missing get() = string(R.string.numbers_year_missing)
    private val saved get() = string(R.string.numbers_year_saved)
    private val failed get() = string(R.string.numbers_year_save_failed)
    private fun count(text: String) = ui.onAllNodesWithText(text).fetchSemanticsNodes().size
    private fun waitFor(text: String) = ui.waitUntil(15_000) { count(text) > 0 }
    private fun waitForSaveButton() = ui.waitUntil(15_000) {
        ui.onAllNodes(hasText(save) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
    }
    private fun click(text: String) = ui.onNodeWithText(text).performScrollTo().performClick()
    private fun files(folder: File) = folder.walk().filter { it.isFile }.toList()
    private val exports get() = File(application.cacheDir, "year-cards")
    private val waiting get() = File(application.noBackupFilesDir, "year-pending")

    private fun plant(number: Int) = RawRecord.read(space, "plants",
        """{"id":"00000000-0000-4000-8000-00000000060$number","createdAt":"2026-06-01T12:00:00Z","nickname":"Synthetic $number"}""")

    private fun picture(): ByteArray {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(Color.RED)
            ByteArrayOutputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it); it.toByteArray() }
        } finally { bitmap.recycle() }
    }

    /** As the app does after a sync that brought something. */
    private fun sync() = ui.runOnUiThread {
        val view = application.collectionView.value
        application.collectionView.value = view.copy(revision = view.revision + 1)
    }

    private fun show() {
        ui.waitUntil(12_000) { application.sync.state.value.active?.space == space }
        owner = checkNotNull(application.sync.state.value.active)
        store = runBlocking { application.records.open() }
        val record = RawRecord.read(space, "photos",
            """{"id":"$photo","createdAt":"2026-06-02T12:00:00Z","takenAt":"2026-06-02T12:00:00Z","subjectType":"Plant",""" +
                """"subjectId":"00000000-0000-4000-8000-000000000601"}""")
        runBlocking { store.saveLocal(listOf(plant(1), record)) }
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides pickerOwner) {
                        val view by application.collectionView.collectAsState()
                        val controller = rememberYearSaveController(yearOwnerIdentity(owner), view.revision)
                        Column {
                            YearSaveMessage(controller)
                            NumbersForOwner(CollectionView(view.space, view.revision), application, owner,
                                NumbersPage.Year, {}, {}, {}, {}, currentOwner = { owner },
                                open = { gate?.await(); store },
                                readDay = { NumbersDay(LocalDate(2026, 12, 24), TimeZone.UTC) },
                                saveController = controller)
                        }
                    }
                }
            }
        }
        waitFor(missing)
        waitForSaveButton()
    }

    private fun answerPicker() = ui.runOnUiThread {
        picker.dispatchResult(checkNotNull(code), Activity.RESULT_OK, Intent().setData(Uri.fromFile(output)))
    }

    @Test fun aPhotoThatArrivesLeavesTheButtonsWorkingAndIsThenDrawn() {
        show()
        // The image is here before the sync has said that anything changed.
        runBlocking { application.media.putFetchedPhoto(space, photo, PhotoSize.Thumbnail, picture()) }
        click(save)
        ui.waitUntil(15_000) { code != null }
        ui.runOnUiThread { picker.dispatchResult(checkNotNull(code), Activity.RESULT_CANCELED, null) }
        waitForSaveButton()
        code = null
        click(string(R.string.numbers_year_save_all, 2))
        ui.waitUntil(15_000) { code != null }
        ui.waitUntil(15_000) { files(exports).isEmpty() }
        ui.runOnUiThread { picker.dispatchResult(checkNotNull(code), Activity.RESULT_CANCELED, null) }
        sync()
        ui.waitUntil(15_000) { count(missing) == 0 }
    }

    @Test fun aSaveWaitingForThePickerOutlivesASyncThatChangesNoCard() {
        show()
        click(save)
        ui.waitUntil(15_000) { code != null }
        // The picker's own copy is the only one left.
        ui.waitUntil(15_000) { files(exports).isEmpty() }
        val payload = files(waiting).single().readBytes()
        val reading = CompletableDeferred<Unit>()
        gate = reading
        sync()
        ui.waitForIdle()
        answerPicker()
        ui.waitForIdle()
        assertEquals("Nothing is written until the collection has been read again", 0L, output.length())
        assertEquals(0, count(failed))
        reading.complete(Unit)
        waitFor(saved)
        assertArrayEquals(payload, output.readBytes())
        assertTrue(files(waiting).isEmpty())
    }

    @Test fun aSyncThatChangesTheCardsStopsTheWaitingSave() {
        show()
        click(save)
        ui.waitUntil(15_000) { code != null }
        runBlocking { store.saveLocal(listOf(plant(2))) }
        sync()
        ui.waitForIdle()
        answerPicker()
        waitFor(failed)
        assertEquals(0L, output.length())
        assertTrue(files(waiting).isEmpty())
    }

    private fun left(folder: File, name: String, daysOld: Long): File {
        val own = File(folder, name).apply { mkdirs() }
        File(own, "payload").writeBytes(byteArrayOf(1))
        assertTrue(own.setLastModified(System.currentTimeMillis() - daysOld * 24 * 60 * 60 * 1000))
        return own
    }

    @Test fun cleaningKeepsASaveThatStillWaits() {
        val recent = left(exports, "recent", 0)
        val old = left(exports, "old", 2)
        val stillWaiting = left(waiting, "waiting", 2)
        val orphan = left(waiting, "orphan", 8)
        cleanYearCopies(application.cacheDir)
        cleanYearSaves(application.noBackupFilesDir)
        assertEquals(listOf(true, false, true, false), listOf(recent, old, stillWaiting, orphan).map { it.exists() })
        // Another collection is opened: the exports go, as the copies of orders and labels do.
        cleanYearCopies(application.cacheDir, System.currentTimeMillis() + 1_000)
        assertFalse(recent.exists())
        assertTrue(stillWaiting.exists())
    }

    @Test fun removingTheAccountFromThePhoneRemovesExportsAndWaitingSaves() {
        left(exports, "recent", 0)
        left(waiting, "waiting", 0)
        application.forget(RecordSpace(RecordOwner.Person, "synthetic-person"))
        assertTrue(files(exports).isEmpty())
        assertTrue(files(waiting).isEmpty())
    }

    @Test fun aPageThatCouldNotBeReadStillHasItsTitleAndTheWayBack() {
        var page by mutableStateOf(NumbersPage.Money)
        var backs = 0
        val active = ActiveRecords()
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    key(page) {
                        NumbersForOwner(CollectionView(active.space), application, active, page, {}, { backs++ }, {}, {},
                            currentOwner = { active }, open = { error("synthetic read problem") },
                            namedParent = { null })
                    }
                }
            }
        }
        val more = hasText(string(R.string.more)) and hasClickAction()
        listOf(NumbersPage.Money to R.string.money_title, NumbersPage.Results to R.string.plant_stats_stats_title,
            NumbersPage.Year to R.string.more_year).forEachIndexed { index, (next, title) ->
            ui.runOnIdle { page = next }
            waitFor(string(R.string.numbers_read_error))
            waitFor(string(title))
            ui.onNode(more).performClick()
            assertEquals(index + 1, backs)
        }
    }
}
