package app.stikling.photos

import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import app.stikling.MainActivity
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.plants.PlantPicture
import app.stikling.core.storage.MainSpaces
import app.stikling.plants.PagePhotos
import app.stikling.storage.contract.MemoryMediaStore
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.now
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
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GhostCameraTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication

    @After fun close() = runBlocking { app.records.close() }

    private val photos = PagePhotos(MemoryMediaStore { now }, MainSpaces.collection) { false }
    private val target = PhotoTarget(MainSpaces.collection, SubjectType.Plant, id(1))
    private val choices = listOf(
        PlantPicture(id(2), now, "First photo"),
        PlantPicture(id(3), now, "Second photo"),
    )

    @Test
    fun deniedShowsRetryAndPickerAndPickerClosesThenPicks() {
        val application = app
        shadowOf(application.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
        shadowOf(application).denyPermissions(android.Manifest.permission.CAMERA)
        var requests = 0
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?,
                ) {
                    assertEquals(android.Manifest.permission.CAMERA, input)
                    requests++
                    dispatchResult(requestCode, false)
                }
            }
        }
        var closed = 0
        var picked = 0
        val events = mutableListOf<String>()
        Restart(ui).show {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                GhostCamera(
                    photos = photos,
                    choices = choices,
                    target = target,
                    name = "Monstera",
                    opacity = 35,
                    saveOpacity = {},
                    pick = { picked++; events += "pick" },
                    close = { closed++; events += "close" },
                )
            }
        }
        // The denial is answered, and the message and both fallbacks are shown
        ui.waitUntil(10_000) { requests > 0 }
        ui.waitUntil(10_000) {
            ui.onAllNodes(hasText("Camera access is off", substring = true) and hasAnyAncestor(isDialog()))
                .fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(hasText("Camera access is off", substring = true) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        ui.onNode(hasText("Try again") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        ui.onNode(hasText("Use the normal picker") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        assertEquals(1, requests)

        // The picker fallback closes the camera first, then opens the phone's own choice
        ui.onNode(hasText("Use the normal picker") and hasAnyAncestor(isDialog())).performClick()
        assertEquals(1, closed)
        assertEquals(1, picked)
        assertEquals(listOf("close", "pick"), events)
    }

    @Test
    fun tryAgainAsksForPermissionOnceMore() {
        val application = app
        shadowOf(application.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
        shadowOf(application).denyPermissions(android.Manifest.permission.CAMERA)
        var requests = 0
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?,
                ) {
                    assertEquals(android.Manifest.permission.CAMERA, input)
                    requests++
                    dispatchResult(requestCode, false)
                }
            }
        }
        Restart(ui).show {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                GhostCamera(
                    photos = photos,
                    choices = choices,
                    target = target,
                    name = "Monstera",
                    opacity = 35,
                    saveOpacity = {},
                    pick = {},
                    close = {},
                )
            }
        }
        ui.waitUntil(10_000) { requests > 0 }
        ui.waitUntil(10_000) {
            ui.onAllNodes(hasText("Camera access is off", substring = true) and hasAnyAncestor(isDialog()))
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(1, requests)
        ui.onNode(hasText("Try again") and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(10_000) { requests > 1 }
        assertEquals(2, requests)
        // Still denied, so the message and fallbacks are still there
        ui.onNode(hasText("Camera access is off", substring = true) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        ui.onNode(hasText("Use the normal picker") and hasAnyAncestor(isDialog())).assertIsDisplayed()
    }
}
