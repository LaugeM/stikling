package app.stikling.wishes

import android.net.Uri
import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.care.SubjectType
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.photos.PhotoInbox
import app.stikling.photos.PhotoRound
import app.stikling.photos.PhotoTarget
import app.stikling.photos.Photos
import app.stikling.photos.RoundPhoto
import app.stikling.photos.TestPhotos
import app.stikling.plantform.FormPlace
import app.stikling.plantform.LocalFormPlace
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.plantform.UnsavedFormsDialog
import app.stikling.plantform.rememberUnsavedForms
import app.stikling.plants.OpenPages
import app.stikling.today.TodayRecords.id
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The form of a wish whose only photo couldn't come yet, and is tried again when the app starts the next time. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WishFormLatePhotoTest {
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication
    private val target = PhotoTarget(MainSpaces.collection, SubjectType.Wish, id(2), draft = true)
    private val address = Uri.parse("content://gallery.test/late")
    private val round = PhotoRound("round", target, System.currentTimeMillis(), listOf(RoundPhoto(id(5), address)))

    /** A round from before the app started. It can't be ended, since a file is where its result should go. */
    @get:Rule(order = 0) val before = object : ExternalResource() {
        override fun before() {
            shadowOf(app.contentResolver).registerInputStreamSupplier(address) { throw FileNotFoundException() }
            PhotoInbox(app).rounds.start(round)
            File(app.filesDir, "photo-inbox/missing").writeText("")
        }
    }
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun storeWish() = runBlocking {
        app.records.open().saveLocal(listOf(RawRecord.read(MainSpaces.collection, "wishes",
            """{"id":"${id(1)}","genus":"Monstera","createdAt":"2024-01-01T00:00:00Z"}""")))
    }

    private fun awaitThePhoto() {
        ui.waitUntil(10_000) { ui.onAllNodes(hasSetTextAction() and hasText("Genus")).fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(10_000) { target in app.photos.state.value.later }
        ui.waitForIdle()
    }

    /** The photo is told about just before the form stops being busy with it, and until then Save does nothing. */
    private fun tapSave() {
        val save = hasText("Save") and hasClickAction() and isEnabled()
        ui.waitUntil(10_000) { ui.onAllNodes(save).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(save).performClick()
    }

    @Test
    fun savingAStoredWishSendsThePhotoToTheWish() {
        storeWish()
        var pages by mutableStateOf(listOf("wish-edit:${id(1)}|${id(2)}"))
        ui.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { OpenPages(app, CollectionView(), pages, R.string.plants_back) { next -> pages = next } } }
        }
        awaitThePhoto()

        tapSave()
        // The save ends on the main thread, which has to be let run
        ui.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            pages.isEmpty()
        }
        assertEquals(id(1), PhotoInbox(app).rounds.savedAs(round))

        // The next start, when the photo can be read
        File(app.filesDir, "photo-inbox/missing").delete()
        shadowOf(app.contentResolver).registerInputStreamSupplier(address) { ByteArrayInputStream(TestPhotos.jpeg()) }
        val next = Photos(CoroutineScope(Dispatchers.Default), PhotoInbox(app), { app.records.open() }, { app.media },
            { ActiveRecords() }, { })
        runBlocking { next.load().join() }
        val photo = runBlocking { app.records.open().list(MainSpaces.collection, "photos") }.single()
        assertEquals("\"${id(1)}\"", photo.data["subjectId"].toString())
    }

    @Test
    fun leavingAFormThatIsSavedDropsNothing() {
        storeWish()
        var left = false
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    // It stays open after the save, as a form does until it has been closed
                    WishFormRoute(app, WishFormSubject(id(1), isNew = false), id(2), ActiveRecords(), 1, R.string.back,
                        leave = { left = true }, saved = {})
                }
            }
        }
        awaitThePhoto()

        tapSave()
        ui.waitUntil(10_000) { ui.onAllNodes(hasText("Save") and isNotEnabled()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription(app.getString(R.string.back)).performClick()

        ui.waitUntil(10_000) { left }
        assertFalse(PhotoInbox(app).rounds.isLeft(round))
        assertTrue(target in app.photos.state.value.later)
    }

    /** The bar at the bottom asks through [UnsavedForms] before it closes what is under More, as this button does. */
    @Test
    fun leavingThroughTheBarAsksAboutThePhotoAndThenDropsIt() {
        var elsewhere = false
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    val forms = rememberUnsavedForms()
                    UnsavedFormsDialog(forms)
                    CompositionLocalProvider(LocalUnsavedForms provides forms, LocalFormPlace provides FormPlace.More) {
                        Column {
                            Button({ forms.ask({ form, _ -> form.place == FormPlace.More }) { elsewhere = true } }) { Text("Another tab") }
                            OpenPages(app, CollectionView(), listOf("wish-new:|${id(2)}"), R.string.plants_back) {}
                        }
                    }
                }
            }
        }
        awaitThePhoto()

        ui.onNodeWithText("Another tab").performClick()
        ui.onNodeWithText("The photos you added here are removed too.", substring = true).assertExists()
        ui.onNodeWithText("Leave").performClick()

        ui.waitUntil(10_000) { app.photos.state.value.later.isEmpty() }
        assertTrue(elsewhere)
        assertTrue(PhotoInbox(app).rounds.isLeft(round))
    }

    @Test
    fun bothWaysOutAskAndThenDropThePhoto() {
        var pages by mutableStateOf(listOf("wish-new:|${id(2)}"))
        ui.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { OpenPages(app, CollectionView(), pages, R.string.plants_back) { next -> pages = next } } }
        }
        ui.waitUntil(10_000) { ui.onAllNodes(hasSetTextAction() and hasText("Genus")).fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(10_000) { target in app.photos.state.value.later }
        ui.waitForIdle()

        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("The photos you added here are removed too.", substring = true).assertExists()
        ui.onNodeWithText("Keep editing").performClick()
        ui.onNodeWithContentDescription(app.getString(R.string.plants_back)).performClick()
        ui.onNodeWithText("The photos you added here are removed too.", substring = true).assertExists()
        ui.onNodeWithText("Leave").performClick()

        ui.waitUntil(10_000) { app.photos.state.value.later.isEmpty() }
        assertEquals(emptyList<String>(), pages)
        assertTrue(PhotoInbox(app).rounds.isLeft(round))
    }
}
