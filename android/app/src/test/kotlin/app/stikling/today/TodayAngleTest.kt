package app.stikling.today

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.account.Login
import app.stikling.core.care.SubjectType
import app.stikling.core.sync.CollectionRole
import app.stikling.core.model.*
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.webField
import app.stikling.core.today.TodayData
import app.stikling.photos.PhotoTarget
import app.stikling.photos.TestPhotos
import app.stikling.round.GhostSurface
import app.stikling.round.LocalGhostSurface
import app.stikling.round.RoundLens
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TodayAngleTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    private val restart = Restart(ui)
    private val space = MainSpaces.collection
    private val earlier = Photo(id(3), SubjectType.Propagation, id(2), Instant.parse("2026-03-01T10:00:00Z"))
    private val data = TodayData(plants = listOf(Plant(id(1), nickname = "Paper")),
        propagations = listOf(Propagation(id(2), nickname = "Glass", startedOn = TodayRecords.day(-90))),
        settings = UserSettings(photoReminder = true), newestPhotos = mapOf(id(2) to earlier))
    @After fun close() = runBlocking { app.records.close() }

    @Test fun onlyEarlierPhotosOfThisSubjectOfferTheOverlay() {
        fun offers(photo: Photo) = data.copy(newestPhotos = mapOf(id(2) to photo)).ready().buttons!!.photos
            .filter { it.hasEarlierPhoto }.map { it.row.key }
        assertEquals(listOf(id(2)), offers(earlier))
        assertTrue(offers(earlier.copy(isReference = true)).isEmpty())
        assertTrue(offers(earlier.copy(deletedAt = TodayRecords.now)).isEmpty())
        assertTrue(offers(earlier.copy(subjectType = SubjectType.Plant)).isEmpty())
    }

    @Test fun onlyPeopleWhoCanLogGetSameAngleOnPhonesWithACamera() {
        val activity = ui.activity
        val owner = ActiveRecords()
        val editor = ActiveRecords(Login("synthetic"), id(90), id(91), CollectionRole.Editor)
        var active by mutableStateOf(owner)
        var device by mutableStateOf(true)
        var offered = false
        restart.show {
            key(device) {
                val actions = rememberTodayButtons(app, active, activity.photoLaunchers) {}
                SideEffect { offered = actions?.sameAngle != null }
            }
        }
        fun checkOffer(who: ActiveRecords, camera: Boolean, expected: Boolean) {
            ui.runOnIdle {
                shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, camera)
                device = camera
                active = who
            }
            ui.runOnIdle { assertEquals(expected, offered) }
        }
        checkOffer(owner, false, false)
        checkOffer(owner, true, true)
        checkOffer(editor, true, true)
        checkOffer(editor.copy(role = CollectionRole.Helper), true, true)
        checkOffer(editor.copy(role = CollectionRole.Viewer), true, false)
    }

    @Test fun aCuttingShotGoesStraightToItsHistoryOnceAcrossRotation() {
        val jpeg = TestPhotos.jpeg(48, 24)
        val store = runBlocking {
            app.records.open().also {
                it.put("plants", """{"id":"${id(1)}","nickname":"Paper"}""")
                it.put("propagations", """{"id":"${id(2)}","nickname":"Glass","startedOn":"2026-03-01"}""")
                it.put("photos", """{"id":"${earlier.id}","subjectId":"${id(2)}","subjectType":"Propagation","takenAt":"${earlier.takenAt}"}""")
                app.media.putPhoto(space, earlier.id, jpeg, jpeg)
            }
        }
        ui.waitUntil(15_000) { app.sync.state.value.active == ActiveRecords() }
        ui.runOnIdle {
            shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
            shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        }
        val captures = mutableListOf<PhotoTarget>()
        lateinit var finish: () -> Unit
        val lens = RoundLens { _, photos, target, saved, _ ->
            captures += target
            val (receipt, file) = photos.prepareRoundShot(target)
            finish = {
                file.writeBytes(jpeg)
                photos.finishRoundShot(receipt, true)
                saved()
            }
        }
        val surface: GhostSurface = { modifier, ready, _ ->
            Box(modifier)
            LaunchedEffect(lens) { ready(lens) }
        }
        val board = data.ready()
        val activity = ui.activity
        restart.show {
            CompositionLocalProvider(LocalGhostSurface provides surface,
                LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                val actions = rememberTodayButtons(app, ActiveRecords(), activity.photoLaunchers) {}
                CompositionLocalProvider(LocalTodayButtons provides actions) {
                    TodayScreen(board, null, collection = space.id)
                }
            }
        }
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToKey("photoRound:start")
        ui.onNodeWithText(app.getString(R.string.td_button_water_start)).performScrollTo().performClick()
        val aim = app.getString(R.string.today_same_angle_of, "Glass")
        list.performScrollToNode(hasContentDescription(aim))
        ui.onNodeWithContentDescription(aim).performScrollTo().assertHasClickAction().performClick()
        val shutter = hasContentDescription(app.getString(R.string.round_camera_shutter))
        fun ready() = ui.waitUntil(15_000) { ui.onAllNodes(shutter and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        ready()
        restart.turn()
        ready()
        ui.onNode(shutter).performScrollTo().performClick()
        restart.turn()
        ui.runOnIdle { finish() }
        ui.waitUntil(15_000) { app.photos.state.value.button?.added == 1 }
        restart.now()
        ui.onNode(shutter).assertDoesNotExist()
        assertEquals(listOf(PhotoTarget(space, SubjectType.Propagation, id(2))), captures)
        val added = runBlocking { store.list(space, "photos") }.single { it.key.id != earlier.id }
        assertEquals(JsonPrimitive(id(2)), added.data.webField("subjectId"))
        assertEquals(JsonPrimitive("Propagation"), added.data.webField("subjectType"))
    }
}
