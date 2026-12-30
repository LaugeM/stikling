package app.stikling.receiving

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import java.net.HttpURLConnection
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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
        val link = "https://stikling.app/received/abcdef0123456789ABC-_Q"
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
        ui.onNodeWithText("Add to my collection").performScrollTo().performClick()
        ui.waitUntil(20_000) {
            ui.onAllNodes(isRoot()).fetchSemanticsNodes()
            opened.isNotEmpty()
        }
        assertEquals("plant:85b62361-9b0a-5f6b-86d4-cd2a21cd4c22", opened)
        assertEquals(2, requests)
    }
}
