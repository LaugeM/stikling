package app.stikling.receiving

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.core.receiving.ShareCopy
import app.stikling.core.storage.RawRecord
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReceiveScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    @After fun close() { runBlocking { app.records.close() } }

    @Test fun pastingAndRetryingKeepsTheLinkAndOpensTheLocalCopy() {
        val active = runBlocking { app.sync.active() }
        val link = "https://stikling.app/received/$token"
        val payload = """{"version":1,"subjectType":"Plant","subjectId":"abcdef00-1234-4567-89ab-000000000050",
            "name":"Mona","items":[{"kind":"Milestone","text":"First root","day":"2025-01-01","photos":[]}]}"""
        var requests = 0
        val fake = SharedCopies { url ->
            object : HttpURLConnection(url) {
                override fun connect() {}
                override fun disconnect() {}
                override fun usingProxy() = false
                override fun getResponseCode() = if (++requests == 1) 503 else 200
                override fun getInputStream() = payload.byteInputStream()
            }
        }
        var opened = ""
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme { ReceiveScreen(app, active, null, {}, fake) { opened = it } }
            }
        }
        fun waitFor(text: String) = ui.waitUntil(20_000) {
            ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(hasSetTextAction()).performTextInput(link)
        ui.onNodeWithText("Show preview").performClick()
        waitFor("Check your connection")
        ui.onNodeWithText(link).assertExists()
        ui.onNodeWithText("Show preview").performClick()
        waitFor("First root")
        ui.onNodeWithText("Make it yours").assertExists()
        ui.onNodeWithText("Leave it empty to call it by its name.").assertExists()
        ui.onNodeWithText("Kept with it. Never shown on a share link.").assertExists()
        ui.onNodeWithText("Add to my collection").performScrollTo().performClick()
        ui.waitUntil(20_000) {
            ui.onAllNodes(isRoot()).fetchSemanticsNodes()
            opened.isNotEmpty()
        }
        assertEquals("plant:85b62361-9b0a-5f6b-86d4-cd2a21cd4c22", opened)
        assertEquals(2, requests)
    }

    private val token = "a".repeat(20) + "-_"
    private val photoId = "abcdef00-1234-4567-89ab-000000000051"
    private val withPhoto = """{"version":1,"subjectType":"Plant","subjectId":"abcdef00-1234-4567-89ab-000000000050",
        "name":"Mona","items":[{"kind":"Photos","day":"2025-01-01","photos":[
        {"id":"$photoId","takenAt":"2025-01-01T12:00:00+00:00","width":1,"height":1}]}]}"""

    private fun waitFor(text: String) = ui.waitUntil(20_000) {
        ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun plants() = runBlocking { app.records.open().list(app.sync.active().space, "plants") }

    /** Photos fail at once until [hold] is set. Then they wait for it, or for the connection to be closed. */
    @Volatile private var hold: CountDownLatch? = null
    private val api = SharedCopies { url ->
        object : HttpURLConnection(url) {
            @Volatile private var closed = false
            override fun connect() {}
            override fun disconnect() { closed = true }
            override fun usingProxy() = false
            override fun getResponseCode(): Int {
                if (url.path.endsWith("/copy")) return 200
                // Closing one connection must not let the others go on. A preview image can wait here beside the save.
                hold?.let {
                    val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
                    while (!closed && System.nanoTime() < end && !it.await(20, TimeUnit.MILLISECONDS)) Unit
                    if (closed) throw IOException("closed")
                }
                return 503
            }
            override fun getInputStream() = withPhoto.byteInputStream()
        }
    }
    private var visible by mutableStateOf(true)

    private fun startSaving(location: String? = null) {
        val active = runBlocking { app.sync.active() }
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                // Leaving and coming back keeps what turning the phone keeps: saved state and view models.
                val pages = rememberSaveableStateHolder()
                StiklingTheme {
                    if (visible) pages.SaveableStateProvider("receive") { ReceiveScreen(app, active, token, {}, api) {} }
                }
            }
        }
        waitFor("Add to my collection")
        if (location != null) ui.onNodeWithText("Room or spot").performScrollTo().performTextInput(location)
        hold = CountDownLatch(1)
        ui.onNodeWithText("Add to my collection").performScrollTo().performClick()
        waitFor("Saving photos, 0 of 1")
    }

    @Test fun aRoomRenamedDuringTheDownloadIsNotCreatedAgainFromTheTypedName() {
        val space = runBlocking { app.sync.active().space }
        fun room(name: String) = RawRecord.read(space, "places",
            """{"id":"abcdef00-1234-4567-89ab-000000000001","name":"$name"}""")
        runBlocking { app.records.open().saveLocal(listOf(room("Hall"))) }
        startSaving(location = " hall ")
        try {
            runBlocking { app.records.open().saveLocal(listOf(room("Kitchen"))) }
        } finally {
            checkNotNull(hold).countDown()
        }
        waitFor("The collection changed")
        assertTrue(plants().isEmpty())
        assertEquals(listOf(room("Kitchen")), runBlocking { app.records.open().list(space, "places") })
    }

    @Test fun aSaveGoesOnWhenThePhoneIsTurned() {
        startSaving()
        visible = false
        ui.waitForIdle()
        assertTrue(plants().isEmpty())
        visible = true
        waitFor("Saving photos, 0 of 1")
        checkNotNull(hold).countDown()
        waitFor("0 of 1 photos copied. 1 couldn't be fetched.")
        ui.onNodeWithText("Open it anyway").assertExists()
        ui.onNodeWithText("Already in your collection").assertExists()
        ui.onNodeWithText("Get missing photos").assertExists()
        assertEquals(1, plants().size)
    }

    /** Deleted by a sync or another page. Nothing tells the open page. */
    private fun deletePlant() = runBlocking {
        val plant = plants().single()
        val at = "\"2099-01-01T00:00:00Z\""
        val json = JsonObject(Json.parseToJsonElement(plant.json).jsonObject +
            mapOf("deletedAt" to Json.parseToJsonElement(at), "updatedAt" to Json.parseToJsonElement(at)))
        app.records.open().saveLocal(listOf(RawRecord.read(plant.key.space, plant.key.kind, json.toString())))
    }

    private fun isDeleted() = "2099-01-01" in Json.parseToJsonElement(plants().single().json).jsonObject["deletedAt"].toString()

    /** Puts the copy in the collection without its photo, as a save that could not fetch it leaves it. */
    private fun saveWithoutThePhoto(active: ActiveRecords) = runBlocking {
        // The session asks from the database's own thread, where the activity can't be read
        val app = app
        val session = ReceiveSession(app.records.open(), app.media, active, { app.sync.state.value.active }) {}
        val copy = ShareCopy.read(withPhoto)
        session.commit(copy, session.checkCopy(copy), ReceiveForm("Mona", "", "", 1), File("."), emptySet())
    }

    @Test fun gettingMissingPhotosDoesNotBringBackADeletedPlant() {
        // The page opens on a copy that is already here with a photo missing, so nothing is being saved while the
        // plant is deleted. A page that has just saved checks the collection again, and that check can see the
        // deletion, which would take the button away before it is tapped.
        val active = runBlocking { app.sync.active() }
        saveWithoutThePhoto(active)
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { ReceiveScreen(app, active, token, {}, api) {} } }
        }
        waitFor("Get missing photos")
        deletePlant()
        ui.onNodeWithText("Get missing photos").performScrollTo().performClick()
        waitFor("The collection changed")
        ui.onNodeWithText("Bring back").assertExists()
        assertTrue(isDeleted())
    }

    @Test fun comingBackToThePageShowsThatThePlantWasDeleted() {
        startSaving()
        checkNotNull(hold).countDown()
        waitFor("Get missing photos")
        visible = false
        ui.waitForIdle()
        deletePlant()
        visible = true
        waitFor("You deleted this copy earlier")
        ui.onNodeWithText("Bring back").assertExists()
        ui.onNodeWithText("Get missing photos").assertDoesNotExist()
        assertTrue(isDeleted())
    }

    @Test fun aSaveCanBeCancelledAndLeavesNothing() {
        startSaving()
        ui.onNodeWithText("Cancel").performScrollTo().performClick()
        waitFor("Add to my collection")
        assertTrue(plants().isEmpty())
    }

    @Test fun aLinkIsHandedToTheOpenAppAndOneThatCannotBeReadSaysSo() {
        for (link in listOf("https://stikling.app/received/$token?fbclid=1", "https://stikling.app/received/short")) {
            val tapped = Robolectric.buildActivity(ReceiveActivity::class.java, Intent(Intent.ACTION_VIEW, Uri.parse(link))).create().get()
            val open = shadowOf(tapped).nextStartedActivity
            assertTrue(tapped.isFinishing)
            assertEquals(MainActivity::class.java.name, open.component?.className)
            assertEquals(link, open.getStringExtra(ReceiveActivity.EXTRA_LINK))
            // Without these a second one would open on top, and nothing would ask about unsaved changes.
            val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            assertEquals(flags, open.flags and flags)
        }
        ui.activityRule.scenario.onActivity {
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(
                it, Intent(it.intent).putExtra(ReceiveActivity.EXTRA_LINK, "https://stikling.app/received/short"))
        }
        waitFor("Use a link that starts with")
        ui.onNodeWithText("https://stikling.app/received/short").assertExists()
    }
}
