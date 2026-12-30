package app.stikling.round

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.core.app.ActivityOptionsCompat
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.model.Photo
import app.stikling.photos.PhotoTarget
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w393dp-h852dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoundCameraScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication

    @After fun close() = runBlocking { app.records.close() }

    @Test
    fun denyOnTheActualRoundThenReturnToTheSamePlantAndFinishWithoutTheCamera() {
        val application = app
        shadowOf(application.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
        shadowOf(application).denyPermissions(Manifest.permission.CAMERA)
        val active = ActiveRecords()
        val request = RoundRequest.Room(id(7))
        val visit = RoundVisit(active.space.id, request)
        runBlocking {
            val store = application.records.open()
            store.put("places", """{"id":"${id(7)}","name":"Hall"}""")
            store.put("plants", """{"id":"${id(1)}","nickname":"Pip","placeId":"${id(7)}"}""")
            store.put("photos", """{"id":"${id(2)}","subjectId":"${id(1)}","takenAt":"2026-03-01T10:00:00Z"}""")
        }
        var asked = 0
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I,
                    options: ActivityOptionsCompat?) {
                    assertEquals(Manifest.permission.CAMERA, input)
                    asked++
                    dispatchResult(requestCode, false)
                }
            }
        }
        val restart = Restart(ui)
        restart.show {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                RoundRoute(visit, request, active, {}, {})
            }
        }
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Same angle").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, asked)
        ui.onNodeWithText("Same angle").performScrollTo().performClick()
        ui.onNodeWithText("Use the normal picker").assertIsEnabled()
        restart.now()
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Try again").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, asked)
        ui.onNodeWithContentDescription("Close").performClick()
        ui.onNodeWithText("Photo").performScrollTo().assertIsEnabled()
        ui.onNodeWithText("Skip").performScrollTo().performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Hall done").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, runBlocking { application.records.open().list(active.space, "photos").size })
    }

    @Test
    @Config(qualifiers = "da-w760dp-h360dp")
    fun earlierChoiceAndHiddenGhostSurviveRecreationAtDoubleText() {
        val application = app
        shadowOf(application).grantPermissions(Manifest.permission.CAMERA)
        val target = PhotoTarget(ActiveRecords().space, SubjectType.Propagation, id(3))
        val choices = listOf(Photo(id(5)), Photo(id(4)))
        val restart = Restart(ui)
        restart.show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                GhostCamera(target, choices, 35, {}, application.photos, false, { it.id },
                    image = { _, m, _ -> Box(m) }, picker = {}, close = {}, preview = { m, _, _ -> Box(m) })
            }
        }
        ui.onNodeWithContentDescription(id(5)).assertIsSelected()
        ui.onNodeWithContentDescription(id(4)).performClick()
        ui.onNodeWithText("Spøgelse").performScrollTo().performClick()
        restart.now()
        ui.onNodeWithContentDescription(id(4)).assertIsSelected()
        ui.onNodeWithContentDescription("Hvor tydeligt spøgelset er").performScrollTo().assertIsNotEnabled()
        ui.onNodeWithContentDescription("Tag billede").performScrollTo().assertIsDisplayed()
    }
}
