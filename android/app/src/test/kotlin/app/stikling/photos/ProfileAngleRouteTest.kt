package app.stikling.photos

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Looper
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.core.app.ActivityOptionsCompat
import app.stikling.*
import app.stikling.R
import app.stikling.account.Login
import app.stikling.core.care.SubjectType
import app.stikling.core.storage.MainSpaces
import app.stikling.core.sync.CollectionRole
import app.stikling.plants.OpenPages
import app.stikling.round.GhostSurface
import app.stikling.round.LocalGhostSurface
import app.stikling.round.RoundLens
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import java.io.ByteArrayInputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

/** Both actual profile routes. Only the lens, permission prompt and gallery result are synthetic. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProfileAngleRouteTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    private val space = MainSpaces.collection
    private val restart = Restart(ui)
    private var asks = 0
    private var picks = 0
    private var picked = emptyList<Uri>()
    private val captures = mutableListOf<PhotoTarget>()
    private var delayNext = false
    private var finishDelayed: (() -> kotlinx.coroutines.Job)? = null
    private var lastCameraFile: java.io.File? = null
    private val registry = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
                options: ActivityOptionsCompat?) {
                when (contract) {
                    is ActivityResultContracts.RequestPermission -> {
                        assertEquals(Manifest.permission.CAMERA, input)
                        asks++
                        dispatchResult(requestCode, false)
                    }
                    is ActivityResultContracts.PickMultipleVisualMedia -> { picks++; dispatchResult(requestCode, picked) }
                    else -> error("Unexpected external action")
                }
            }
        }
    }

    @After fun close() = runBlocking { app.records.close() }

    // Same subject id in both stores. A photo must be live, not a reference-library photo,
    // and belong to this type; otherwise the ordinary picker is all the menu should offer.
    private fun seed(own: SubjectType? = null) {
        val jpeg = TestPhotos.jpeg(32, 16)
        fun photo(n: Int, type: SubjectType, extra: String = "") = """{"id":"${id(n)}","subjectId":"${id(1)}","subjectType":"${type.name}","takenAt":"2026-03-01T10:00:00Z"$extra}"""
        runBlocking {
            val store = app.records.open()
            store.put("plants", """{"id":"${id(1)}","nickname":"Pip"}""")
            store.put("propagations", """{"id":"${id(1)}","nickname":"Sprig","startedOn":"2026-03-01"}""")
            store.put("photos", photo(2, SubjectType.Plant, ""","isReference":true"""),
                photo(3, SubjectType.Plant, ""","deletedAt":"2026-03-02T10:00:00Z""""))
            own?.let { store.put("photos", photo(4, it)) }
            for (n in listOf(2, 3, 4)) app.media.putPhoto(space, id(n), jpeg, jpeg)
        }
    }

    private fun open(page: String, role: CollectionRole? = null, device: Boolean = true, granted: Boolean = false, doubleText: Boolean = false) {
        val application = app
        waitUntilReady { application.sync.state.value.localLoaded }
        val active = if (role == null) ActiveRecords() else ActiveRecords(Login("synthetic"), personId = id(90), role = role)
        ui.runOnIdle {
            application.testStatus().value = SyncStatus(signedIn = role != null, localLoaded = true, active = active)
            shadowOf(application.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, device)
            if (granted) shadowOf(application).grantPermissions(Manifest.permission.CAMERA)
            else shadowOf(application).denyPermissions(Manifest.permission.CAMERA)
        }
        val jpeg = TestPhotos.jpeg(48, 24)
        val lens = RoundLens { _, photos, target, saved, _ ->
            captures += target
            val (receipt, file) = photos.prepareRoundShot(target)
            lastCameraFile = file
            val finish = {
                file.writeBytes(jpeg)
                photos.finishRoundShot(receipt, true).also { saved() }
            }
            if (delayNext) { finishDelayed = finish; delayNext = false } else finish()
            Unit
        }
        val surface: GhostSurface = { modifier, ready, _ ->
            Box(modifier)
            LaunchedEffect(lens) { ready(lens) }
        }
        restart.show {
            val view by application.collectionView.collectAsState()
            val density = LocalDensity.current
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry, LocalGhostSurface provides surface,
                LocalDensity provides if (doubleText) Density(density.density, 2f) else density) {
                OpenPages(application, view, listOf("$page:${id(1)}"), R.string.plants_back) {}
            }
        }
    }

    private val list = hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
    private fun label(id: Int) = app.getString(id)
    private fun waitUntilReady(condition: () -> Boolean) = ui.waitUntil(12_000) {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }
    private fun waitFor(label: String) = waitUntilReady { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    private fun menu() {
        val add = label(R.string.photos_add_one)
        waitUntilReady { ui.onAllNodes(list).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(list).performScrollToNode(hasText(add))
        ui.onNodeWithText(add).performClick()
    }
    private fun aim() {
        menu()
        val same = label(R.string.profile_angle_title)
        waitFor(same)
        ui.onNodeWithText(same).performClick()
    }
    private fun rows(kind: String) = runBlocking { app.records.open().list(space, kind) }

    @Test fun unrelatedCuttingDeletedAndLibraryPhotosDoNotOfferAPlantGhost() {
        seed(SubjectType.Propagation)
        open("plant")
        menu()
        ui.onNodeWithText(label(R.string.photos_take)).assertIsEnabled()
        ui.onNodeWithText(label(R.string.photos_choose)).assertIsEnabled()
        ui.onNodeWithText(label(R.string.profile_angle_title)).assertDoesNotExist()
        assertEquals(0, asks)
        assertTrue(rows("timeline").isEmpty())
    }

    @Test fun evenWithAnEarlierPictureNoCameraMeansOnlyTheUsualPhotoOptions() {
        seed(SubjectType.Plant)
        open("plant", device = false)
        menu()
        ui.onNodeWithText(label(R.string.photos_choose)).assertIsEnabled()
        ui.onNodeWithText(label(R.string.profile_angle_title)).assertDoesNotExist()
        assertTrue(captures.isEmpty())
    }

    @Test @Config(qualifiers = "da-w412dp-h907dp")
    fun helperCanTryAgainOrCancelTheNormalPickerOnACuttingButViewerCannotStartIt() {
        seed(SubjectType.Propagation)
        open("propagation", role = CollectionRole.Helper, doubleText = true)
        aim()
        val retry = label(R.string.round_camera_retry)
        waitFor(retry)
        assertEquals(1, asks)
        ui.onNodeWithText(retry).performScrollTo().performClick()
        ui.onNodeWithText(label(R.string.round_camera_picker)).performScrollTo().performClick()
        waitFor(label(R.string.photos_add_one))
        assertEquals(2, asks)
        assertEquals(1, picks)
        ui.onNodeWithText(label(R.string.photos_note)).assertDoesNotExist()
        assertTrue(rows("timeline").isEmpty())
        assertEquals(3, rows("photos").size)
        ui.runOnIdle {
            val state = app.testStatus()
            state.value = state.value.copy(active = state.value.active!!.copy(role = CollectionRole.Viewer))
        }
        waitUntilReady { ui.onAllNodesWithText(label(R.string.photos_add_one)).fetchSemanticsNodes().isEmpty() }
        assertTrue(captures.isEmpty())
    }

    @Test fun failedRetakeReadAllowsExplicitDiscardAfterCancellingTheFirstConfirmation() {
        seed(SubjectType.Plant)
        open("plant", role = CollectionRole.Editor, granted = true)
        aim()
        val shutter = label(R.string.round_camera_shutter)
        waitUntilReady { ui.onAllNodes(hasContentDescription(shutter) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription(shutter).performScrollTo().performClick()
        waitFor(app.resources.getQuantityString(R.plurals.photos_add, 1, 1))
        ui.onNodeWithText(label(R.string.profile_angle_retake)).performScrollTo().performClick()
        waitUntilReady { ui.onAllNodes(hasContentDescription(shutter) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        val state = ReflectionHelpers.getField<MutableStateFlow<PhotosState>>(app.photos, "current")
        ui.runOnIdle { state.value = state.value.copy(readFailed = true, waiting = null) }
        waitFor(label(R.string.photos_read_failed))
        ui.pressBackInSheet()
        ui.onNodeWithText(label(R.string.photos_discard_taken)).assertIsDisplayed()
        ui.onNodeWithText(label(R.string.viewer_cancel)).performClick()
        waitFor(label(R.string.photos_read_failed))
        ui.pressBackInSheet()
        ui.onNodeWithText(label(R.string.photos_discard)).performClick()
        waitUntilReady { ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        assertTrue(rows("timeline").isEmpty())
    }

    @Test fun plantShotNoteAndReadingSurviveRestartAndCancelledRetakeAndAreAddedOnlyOnce() {
        seed(SubjectType.Plant)
        open("plant", role = CollectionRole.Editor, granted = true)
        aim()
        val shutter = label(R.string.round_camera_shutter)
        waitUntilReady { ui.onAllNodes(hasContentDescription(shutter) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription(shutter).performScrollTo().performClick()
        val add = app.resources.getQuantityString(R.plurals.photos_add, 1, 1)
        waitFor(add)
        ui.onNodeWithText(label(R.string.photos_note)).performTextInput("After watering")
        ui.onNodeWithText(label(R.string.measure_toggle)).performScrollTo().performClick()
        val height = hasSetTextAction() and hasText("Height (cm)")
        ui.onNode(height).performScrollTo().performTextInput("7,5")
        val kept = app.photos.state.value.waiting!!.single()
        assertEquals(captures.single().id, kept.draft)
        assertTrue(captures.single().draft && kept.taken)
        assertEquals(id(1), rows("plants").single().key.id)
        assertEquals(3, rows("photos").size)
        assertTrue(rows("timeline").isEmpty())
        restart.now()
        waitFor("After watering")
        ui.onNodeWithText(label(R.string.profile_angle_retake)).performScrollTo().performClick()
        val close = label(R.string.round_camera_close)
        waitUntilReady { ui.onAllNodesWithContentDescription(close).fetchSemanticsNodes().isNotEmpty() }
        // Hold the real inbox read even though the previous screen already loaded the original.
        restart.stop()
        val turn = ReflectionHelpers.getField<Mutex>(app.photos, "turn")
        runBlocking { turn.lock() }
        try {
            restart.start()
            val loading = hasText(label(R.string.photos_loading)) and hasAnyAncestor(isDialog())
            waitUntilReady { ui.onAllNodes(loading).fetchSemanticsNodes().isNotEmpty() }
            ui.pressBackInSheet()
            ui.onNode(loading).assertIsDisplayed()
            ui.onNodeWithContentDescription(shutter).assertDoesNotExist()
        } finally {
            turn.unlock()
        }
        waitUntilReady { ui.onAllNodesWithContentDescription(close).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription(close).performClick()
        waitFor("After watering")
        assertEquals(kept.id, app.photos.state.value.waiting!!.single().id)
        ui.onNode(height).assertTextContains("7,5")
        val editor = app.testStatus().value.active!!
        ui.runOnIdle {
            val state = app.testStatus()
            state.value = state.value.copy(active = editor.copy(role = CollectionRole.Helper))
        }
        ui.onNodeWithText(add).assertIsNotEnabled()
        ui.onNodeWithText(label(R.string.measure_toggle)).assertDoesNotExist()
        ui.runOnIdle { app.testStatus().value = app.testStatus().value.copy(active = editor) }
        ui.onNode(height).assertTextContains("7,5")
        // Use the very same action twice without waiting for a recomposition to hide the sheet.
        val save = ui.onNodeWithText(add).assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        ui.runOnUiThread { save(); save() }
        waitFor(app.resources.getQuantityString(R.plurals.photos_added_here, 1, 1))
        val added = rows("photos").single { it.key.id == kept.id }
        assertEquals(id(1), added.data["subjectId"]!!.jsonPrimitive.content)
        assertEquals("Plant", added.data["subjectType"]!!.jsonPrimitive.content)
        assertEquals("After watering", rows("timeline").single().data["text"]!!.jsonPrimitive.content)
        val reading = rows("measurements").single()
        assertEquals(7.5, reading.data.getValue("value").jsonPrimitive.content.toDouble(), 0.0)
        assertEquals(rows("timeline").single().key.id, reading.data.getValue("entryId").jsonPrimitive.content)
        assertEquals(4, rows("photos").size)
        assertEquals(0, asks)
    }

    @Test fun closingARotatedFirstShotIgnoresAndCleansUpItsLateJpeg() = lateAfterClose(withOriginal = false)
    @Test fun closingARotatedRetakeKeepsTheOriginalShotAndNoteNotTheLateJpeg() = lateAfterClose(withOriginal = true)

    private fun lateAfterClose(withOriginal: Boolean) {
        seed(if (withOriginal) SubjectType.Propagation else SubjectType.Plant)
        open(if (withOriginal) "propagation" else "plant", granted = true)
        val shutter = label(R.string.round_camera_shutter)
        val close = label(R.string.round_camera_close)
        val add = app.resources.getQuantityString(R.plurals.photos_add, 1, 1)
        fun shoot() {
            waitUntilReady { ui.onAllNodes(hasContentDescription(shutter) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithContentDescription(shutter).performScrollTo().performClick()
        }
        aim()
        val previous = if (withOriginal) {
            shoot()
            waitFor(add)
            ui.onNodeWithText(label(R.string.photos_note)).performTextInput("Keep this note")
            ui.onNodeWithText(label(R.string.profile_angle_retake)).performScrollTo().performClick()
            app.photos.state.value.waiting!!.single().id
        } else null
        ui.runOnIdle { delayNext = true }
        shoot()
        val pending = captures.last()
        assertTrue(pending in app.photos.state.value.busy)
        restart.turn()
        waitUntilReady { ui.onAllNodesWithContentDescription(close).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription(close).performClick()
        waitUntilReady { ui.onAllNodesWithContentDescription(close).fetchSemanticsNodes().isEmpty() }
        // Only now does the *old* camera deliver its JPEG and its stale callback.
        val job = ui.runOnIdle { checkNotNull(finishDelayed)() }
        val service = app.photos
        runBlocking { job.join(); service.load().join() }
        assertFalse(checkNotNull(lastCameraFile).exists())
        assertEquals(listOfNotNull(previous), service.state.value.waiting.orEmpty().map { it.id })
        assertEquals(3, rows("photos").size)
        assertTrue(rows("timeline").isEmpty())
        if (previous != null) {
            waitFor("Keep this note")
            ui.onNodeWithText(add).assertIsEnabled()
        } else ui.onNodeWithText(label(R.string.photos_note)).assertDoesNotExist()
    }

    @Test fun helperAddsACuttingShotAsANoteWithoutMeasurements() {
        seed(SubjectType.Propagation)
        open("propagation", role = CollectionRole.Helper, granted = true)
        aim()
        val shutter = label(R.string.round_camera_shutter)
        waitUntilReady { ui.onAllNodes(hasContentDescription(shutter) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription(shutter).performScrollTo().performClick()
        val add = app.resources.getQuantityString(R.plurals.photos_add, 1, 1)
        waitFor(add)
        ui.onNodeWithText(label(R.string.measure_toggle)).assertDoesNotExist()
        ui.onNodeWithText(label(R.string.photos_note)).performTextInput("Roots")
        ui.onNodeWithText(add).performClick()
        waitFor(app.resources.getQuantityString(R.plurals.photos_added_here, 1, 1))
        val entry = rows("timeline").single().data
        assertEquals("Roots", entry.getValue("text").jsonPrimitive.content)
        assertEquals("Propagation", entry.getValue("subjectType").jsonPrimitive.content)
        assertEquals(id(90), entry.getValue("createdBy").jsonPrimitive.content)
        assertTrue(rows("measurements").isEmpty())
    }

    @Test fun aSecondPhotoOfTheSamePlantOpensAnEmptyFormAndIsSavedToo() {
        seed(SubjectType.Plant)
        open("plant", granted = true)
        val before = rows("photos").size
        val shutter = label(R.string.round_camera_shutter)
        val add = app.resources.getQuantityString(R.plurals.photos_add, 1, 1)
        for ((n, note) in listOf("First shot", "Second shot").withIndex()) {
            aim()
            waitUntilReady { ui.onAllNodes(hasContentDescription(shutter) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithContentDescription(shutter).performScrollTo().performClick()
            waitFor(add)
            // The saved note is in the diary behind the form, so look only in the fields
            ui.onNode(hasSetTextAction() and hasText("First shot")).assertDoesNotExist()
            ui.onNodeWithText(label(R.string.photos_note)).performTextInput(note)
            ui.onNodeWithText(add).performClick()
            waitUntilReady { rows("photos").size == before + n + 1 && ui.onAllNodesWithText(add).fetchSemanticsNodes().isEmpty() }
        }
        assertEquals(2, captures.size)
        assertTrue(app.photos.state.value.waiting.orEmpty().isEmpty())
        val notes = rows("timeline").map { it.data.getValue("text").jsonPrimitive.content }
        assertEquals(setOf("First shot", "Second shot"), notes.toSet())
        assertEquals(2, notes.size)
    }

    @Test fun partialGalleryRetakeStillShowsTheSkippedFileAfterTheOriginalIsDropped() {
        seed(SubjectType.Plant)
        open("plant", granted = true)
        aim()
        val shutter = label(R.string.round_camera_shutter)
        waitUntilReady { ui.onAllNodes(hasContentDescription(shutter) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription(shutter).performScrollTo().performClick()
        val retake = label(R.string.profile_angle_retake)
        waitFor(retake)
        val original = app.photos.state.value.waiting!!.single().id
        val good = Uri.parse("content://gallery.test/photo")
        val bad = Uri.parse("content://gallery.test/unsupported")
        val bytes = TestPhotos.jpeg(32, 16)
        shadowOf(app.contentResolver).registerInputStreamSupplier(good) { ByteArrayInputStream(bytes) }
        shadowOf(app.contentResolver).registerInputStreamSupplier(bad) { ByteArrayInputStream(byteArrayOf(1, 2)) }
        picked = listOf(good, bad)
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
        ui.onNodeWithText(retake).performScrollTo().performClick()
        val picker = label(R.string.round_camera_picker)
        waitFor(picker)
        ui.onNodeWithText(picker).performScrollTo().performClick()
        waitUntilReady {
            val state = app.photos.state.value
            state.busy.isEmpty() && state.waiting?.singleOrNull()?.let { it.id != original } == true
        }
        val warning = app.resources.getQuantityString(R.plurals.photos_unsupported, 1, 1)
        waitFor(warning)
        ui.onNodeWithText(warning).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(app.resources.getQuantityString(R.plurals.photos_add, 1, 1)).assertIsEnabled()
        assertTrue(rows("timeline").isEmpty())
    }

    @Test fun deniedCuttingCameraCanStageAGalleryPhotoThenDiscardWithoutChangingHistory() {
        seed(SubjectType.Propagation)
        val uri = Uri.parse("content://gallery.test/sprig")
        val bytes = TestPhotos.jpeg(32, 16)
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(bytes) }
        picked = listOf(uri)
        open("propagation")
        aim()
        val normal = label(R.string.round_camera_picker)
        waitFor(normal)
        ui.onNodeWithText(normal).performScrollTo().performClick()
        waitFor(app.resources.getQuantityString(R.plurals.photos_add, 1, 1))
        assertEquals(SubjectType.Propagation, app.photos.state.value.waiting!!.single().draftType)
        ui.onNodeWithText(label(R.string.viewer_cancel)).performClick()
        ui.onNodeWithText(label(R.string.photos_discard)).performClick()
        waitUntilReady { app.photos.state.value.waiting?.isEmpty() == true }
        assertEquals(3, rows("photos").size)
        assertTrue(rows("timeline").isEmpty())
    }
}
