package app.stikling.identify

import android.app.Activity
import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.test.core.app.ActivityScenario
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.account.Login
import app.stikling.core.care.SubjectType
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.photos.OriginalPhoto
import app.stikling.photos.PhotoTarget
import app.stikling.photos.TestPhotos
import app.stikling.photos.forgetFileProviderFolders
import app.stikling.plants.OpenPages
import app.stikling.plants.newPlantPage
import app.stikling.testStatus
import app.stikling.today.TodayRecords.id
import java.io.File
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The sheet and its photo stay when the page is laid out anew, when Android stops the app, and when a save fails. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w1000dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class IdentifySheetPlaceTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val button = "Find the name from a photo"
    private val title = "What plant is this?"
    private val editor = ActiveRecords(Login(id(7)), id(7), id(8), CollectionRole.Editor)

    @Before
    fun newFolders() = forgetFileProviderFolders()

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun save(space: RecordSpace, vararg records: Pair<String, String>) = runBlocking {
        app.records.open().saveLocal(records.map { RawRecord.read(space, it.first, it.second) })
    }

    private fun await(text: String) = ui.waitUntil(10_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun openSheet(scrolls: Boolean = true) {
        await(button)
        ui.onNodeWithText(button).apply { if (scrolls) performScrollTo() }.performClick()
        ui.onNodeWithText(title).assertExists()
    }

    @Test
    fun theSheetStaysWhenThePlantPageGetsNarrowerAndWiderAgain() {
        save(MainSpaces.collection, "plants" to """{"id":"${id(1)}","nickname":"Fern"}""")
        var width by mutableStateOf(900.dp)
        val application = app
        Restart(ui).show {
            Box(Modifier.requiredWidth(width)) {
                OpenPages(application, CollectionView(), listOf("plant:${id(1)}"), R.string.back) {}
            }
        }
        await(button)
        ui.onNodeWithText(button).performClick()
        for (next in listOf(400.dp, 900.dp)) {
            ui.runOnIdle { width = next }
            ui.waitForIdle()
            ui.onNodeWithText(title).assertExists()
        }
    }

    @Test
    fun theSheetStaysWhenItsButtonLeavesAPropagationPage() {
        val notes = (1..25).map {
            "timeline" to """{"id":"${id(100 + it)}","subjectId":"${id(2)}","subjectType":"Propagation","kind":"Note",
                "occurredAt":"2026-03-${it.toString().padStart(2, '0')}T12:00:00Z","text":"Diary $it"}"""
        }
        save(MainSpaces.collection, *notes.toTypedArray(), "propagations" to
            """{"id":"${id(2)}","nickname":"Basil","type":"Seed","initialCount":5,"startedOn":"2026-03-01","stage":"Rooting"}""")
        val application = app
        Restart(ui).show { OpenPages(application, CollectionView(), listOf("propagation:${id(2)}"), R.string.back) {} }
        await(button)
        ui.onNodeWithText(button).performClick()
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(20)
        ui.waitForIdle()
        ui.onNodeWithText(button).assertDoesNotExist()
        ui.onNodeWithText(title).assertExists()
    }

    @Test
    fun aPhotoTakenFromAPlantPageComesBackAfterTheAppWasStopped() {
        signIn()
        save(editor.space, "plants" to """{"id":"${id(1)}","nickname":"Fern"}""")
        val application = app
        cameraAnswersAfterARestart {
            OpenPages(application, CollectionView(editor.space), listOf("plant:${id(1)}"), R.string.back) {}
        }
    }

    @Test
    fun aPhotoTakenFromANewPlantsFormComesBackAfterTheAppWasStopped() {
        signIn()
        val application = app
        var pages by mutableStateOf(listOf(newPlantPage()))
        cameraAnswersAfterARestart { OpenPages(application, CollectionView(editor.space), pages, R.string.back) { pages = it } }
    }

    private fun signIn() {
        app.testStatus().value = app.testStatus().value.copy(active = editor)
    }

    private fun cameraAnswersAfterARestart(content: @Composable () -> Unit) {
        val restart = Restart(ui)
        restart.show { content() }
        openSheet()
        val (request, shot) = takeAPhoto()
        restart.stop()
        // What the new process does when it starts
        cleanIdentificationCopies(app.cacheDir, System.currentTimeMillis() + 60_000)
        assertTrue(shot.exists())
        // It reads the same sign-in again, as a new object
        val login = Login(id(7))
        app.testStatus().value = app.testStatus().value.copy(active = editor.copy(login = login))
        // The day's limit is a way to see the photo arrive at the sheet without anything being sent
        identificationLimits.note(login, Answer(problem = Problem.Person))
        restart.start()
        await(title)
        answer(request)
        await("You’ve used today’s 10 identifications. Try again tomorrow.")
        ui.waitUntil(5_000) { !shot.exists() }
    }

    @Test
    fun aPhotoIsDroppedWhenSomeoneElseIsSignedInAfterTheAppWasStopped() {
        signIn()
        val restart = Restart(ui)
        restart.show { IdentifyButton(id(1), SubjectType.Plant) {} }
        openSheet(scrolls = false)
        val (request, shot) = takeAPhoto()
        restart.stop()
        app.testStatus().value = app.testStatus().value.copy(
            active = ActiveRecords(Login(id(6)), id(6), id(8), CollectionRole.Editor))
        restart.start()
        await(button)
        answer(request)
        ui.waitUntil(5_000) { !shot.exists() }
        ui.onNodeWithText(title).assertDoesNotExist()
    }

    @Test
    fun aNameThatCouldNotBeSavedCanBeTappedAgainWithItsPhoto() {
        signIn()
        save(editor.space, "plants" to """{"id":"${id(1)}","nickname":"Fern"}""")
        val key = RecordKey(editor.space, "plants", id(1))
        val opened = runBlocking { checkNotNull(app.records.open().find(key)) }
        var models: ViewModelStoreOwner? = null
        val application = app
        Restart(ui).show({ models = it }) {
            IdentifyButton(id(1), SubjectType.Plant, save = { active, row, name ->
                saveIdentified(application.records.open(), active, row, name.genus, name.species) { true }
            })
        }
        openSheet(scrolls = false)
        // An answer about a photo just taken, without the camera or the service
        val shot = cameraShot(app.cacheDir).apply { writeBytes(TestPhotos.jpeg()) }
        ui.runOnIdle {
            val session = ViewModelProvider(checkNotNull(models))[
                "identify|${PhotoTarget(editor.space, SubjectType.Plant, id(1))}|${editor.hashCode()}",
                IdentificationSession::class.java]
            session.opened.value = opened
            session.answer.value = Answer(listOf(Suggestion("Aloe", "vera", 0.9)))
            session.fresh.value = OriginalPhoto(shot, null, Instant.fromEpochSeconds(1), taken = true)
        }
        ui.onNodeWithText("Keep this photo on the plant").performScrollTo().performClick()
        // Sync brings another name before the tap
        save(editor.space, "plants" to """{"id":"${id(1)}","nickname":"Fern","genus":"Ficus","nameQualifier":"Cf"}""")
        ui.onNodeWithText("Aloe vera").performScrollTo().performClick()
        await("Couldn’t save the name. Check whether it changed and try again.")
        assertTrue(shot.exists())
        assertTrue(rows("photos").isEmpty())
        ui.onNodeWithText("Keep this photo on the plant").assertIsOn()

        ui.onNodeWithText("Aloe vera").performScrollTo().performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithText(title).fetchSemanticsNodes().isEmpty() }
        assertEquals(1, rows("photos").size)
        assertTrue(rows("plants").single().data.toString().contains("Aloe"))
        assertFalse(shot.exists())
    }

    private fun rows(kind: String) = runBlocking { app.records.open().list(editor.space, kind) }

    @Test
    fun onlyANewStartWithNothingSavedClearsACameraPhotoThatWasLeft() {
        val shot = cameraShot(app.cacheDir).apply { setLastModified(1_000) }
        val copy = cameraFile(app.cacheDir).apply { setLastModified(1_000) }
        cleanIdentificationCopies(app.cacheDir, System.currentTimeMillis())
        assertFalse(copy.exists())
        ui.activityRule.scenario.recreate()
        ui.waitForIdle()
        assertTrue(shot.exists())
        ActivityScenario.launch(MainActivity::class.java).use { ui.waitUntil(5_000) { !shot.exists() } }
    }

    @Test
    fun aPhotoIsTakenOnceCameraAccessIsGiven() {
        val started = askForTheCamera(android.content.pm.PackageManager.PERMISSION_GRANTED)
        assertNotNull(started.nextStartedActivityForResult)
        assertEquals(1, File(app.cacheDir, "identify/camera").listFiles()!!.size)
    }

    @Test
    fun withoutCameraAccessNothingIsLeftBehind() {
        val started = askForTheCamera(android.content.pm.PackageManager.PERMISSION_DENIED)
        assertNull(started.nextStartedActivityForResult)
        assertTrue(File(app.cacheDir, "identify/camera").listFiles().orEmpty().isEmpty())
    }

    /** Taps Take a photo without camera access and answers Android's question about it. */
    private fun askForTheCamera(answer: Int): org.robolectric.shadows.ShadowActivity {
        signIn()
        Restart(ui).show { IdentifyButton(id(1), SubjectType.Plant) {} }
        openSheet(scrolls = false)
        val access = android.Manifest.permission.CAMERA
        shadowOf(app).denyPermissions(access)
        val started = shadowOf(ui.activity)
        ui.onNodeWithText("Take a photo").performScrollTo().performClick()
        ui.waitForIdle()
        // The question itself is also started as an activity
        while (started.nextStartedActivityForResult != null) Unit
        ui.runOnUiThread {
            ui.activity.onRequestPermissionsResult(
                started.lastRequestedPermission.requestCode, arrayOf(access), intArrayOf(answer))
        }
        ui.waitForIdle()
        return started
    }

    /** Taps Take a photo and writes the photo, as the camera app does. Gives what the answer is to and the file. */
    private fun takeAPhoto(): Pair<Int, File> {
        shadowOf(app).grantPermissions(android.Manifest.permission.CAMERA)
        val started = shadowOf(ui.activity)
        while (started.nextStartedActivityForResult != null) Unit
        ui.onNodeWithText("Take a photo").performScrollTo().performClick()
        ui.waitForIdle()
        val request = checkNotNull(started.nextStartedActivityForResult).requestCode
        val shot = File(app.cacheDir, "identify/camera").listFiles()!!.single()
        shot.writeBytes(TestPhotos.jpeg())
        return request to shot
    }

    private fun answer(request: Int) = ui.runOnUiThread {
        val _ = ui.activity.activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, Intent())
    }
}
