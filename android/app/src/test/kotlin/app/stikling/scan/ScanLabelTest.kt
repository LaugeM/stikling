package app.stikling.scan

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.core.app.ActivityOptionsCompat
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.Restart
import app.stikling.StiklingApplication
import app.stikling.core.labels.LabelRoutes
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.labels.LabelMatrix
import app.stikling.today.TodayRecords.id
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScanLabelTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication

    @After fun close() = runBlocking { app.records.close() }

    @Test
    fun onlyUseCameraAsksAndDenialLeavesSettingsAndThePicker() {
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
        val restart = Restart(ui)
        restart.show {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                ScanLabel(application, CollectionView(), {}) { fail("Unexpected navigation") }
            }
        }
        ui.onNodeWithText("Use camera").assertExists()
        assertEquals(0, requests)
        ui.onNodeWithText("Use camera").performClick()
        ui.onNodeWithText("Open app settings").assertExists()
        restart.now()
        ui.onNodeWithText("Choose a photo of the label").assertIsEnabled()
        ui.onNodeWithText("Open app settings").assertExists()
        assertEquals(1, requests)

        shadowOf(application).grantPermissions(android.Manifest.permission.CAMERA)
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        ui.onNodeWithText("Open app settings").assertDoesNotExist()
        ui.onNodeWithText("Use camera").assertIsEnabled()
    }

    @Test
    fun aPhotoOpensTheLocalCuttingEvenWithoutACamera() {
        val application = app
        shadowOf(application.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, false)
        runBlocking {
            application.records.open().saveLocal(listOf(RawRecord.read(MainSpaces.collection, "propagations",
                """{"id":"${id(1)}"}""")))
        }
        var page: String? = null
        Restart(ui).show { ScanLabel(application, CollectionView(), {}) { page = it } }
        ui.onNodeWithText("Use camera").assertDoesNotExist()
        val started = shadowOf(ui.activity)
        while (started.nextStartedActivityForResult != null) Unit
        ui.onNodeWithText("Choose a photo of the label").performScrollTo().performClick()
        val uri = Uri.parse("content://gallery.test/label")
        val bytes = picture()
        shadowOf(application.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(bytes) }
        ui.activityRule.scenario.onActivity {
            val request = checkNotNull(started.nextStartedActivityForResult)
            assertTrue(it.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK, Intent().setData(uri)))
        }
        ui.waitUntil(10_000) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            ui.onAllNodesWithText("Reading the label…").fetchSemanticsNodes().isEmpty() || page != null
        }
        assertEquals(ui.onRoot().printToString(), "propagation:${id(1)}", page)
    }

    @Test
    fun aFoundLabelOpensOnceAndComingBackLeavesTheScannerIdle() {
        val application = app
        shadowOf(application.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, false)
        runBlocking {
            application.records.open().saveLocal(listOf(RawRecord.read(MainSpaces.collection, "propagations",
                """{"id":"${id(1)}"}""")))
        }
        val opened = mutableListOf<String>()
        val bytes = picture()
        val restart = Restart(ui)
        restart.show { ScanLabel(application, CollectionView(), {}) { opened += it } }
        val started = shadowOf(ui.activity)
        while (started.nextStartedActivityForResult != null) Unit
        ui.onNodeWithText("Choose a photo of the label").performScrollTo().performClick()
        val uri = Uri.parse("content://gallery.test/label")
        shadowOf(application.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(bytes) }
        ui.activityRule.scenario.onActivity {
            val request = checkNotNull(started.nextStartedActivityForResult)
            assertTrue(it.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK, Intent().setData(uri)))
        }
        ui.waitUntil(10_000) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            ui.onRoot().fetchSemanticsNode() // lets the page draw again while waiting
            opened.isNotEmpty()
        }
        assertEquals(listOf("propagation:${id(1)}"), opened)

        // Back from the opened page: the scanner is made again from what was saved with it.
        restart.turn()
        ui.waitForIdle()
        ui.onNodeWithText("Scan a label").assertExists()
        ui.onNodeWithText("Reading the label…").assertDoesNotExist()
        ui.onNodeWithText("Choose a photo of the label").assertIsEnabled()
        assertEquals(listOf("propagation:${id(1)}"), opened)
    }

    private fun picture(): ByteArray {
        val matrix = LabelMatrix.make(LabelRoutes.forId(id(1)))
        val width = (matrix.size + 8) * 6
        val pixels = IntArray(width * width) { i ->
            val dark = matrix.getOrNull(i / width / 6 - 4)?.getOrNull(i % width / 6 - 4)
            if (dark == true) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
        val bitmap = Bitmap.createBitmap(pixels, width, width, Bitmap.Config.ARGB_8888)
        return ByteArrayOutputStream().apply { bitmap.compress(Bitmap.CompressFormat.PNG, 100, this) }.toByteArray()
    }
}
