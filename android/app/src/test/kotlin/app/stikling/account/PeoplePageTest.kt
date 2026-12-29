package app.stikling.account

import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.stikling.MainActivity
import app.stikling.StiklingTheme
import app.stikling.Waiting
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HttpSyncServer
import app.stikling.problems.Page
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w393dp-h852dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PeoplePageTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    private val id = "550e8400-e29b-41d4-a716-446655440000"
    private val person = "550e8400-e29b-41d4-a716-446655440001"
    private val token = "a".repeat(20) + "_-"

    @Test
    fun onlyACompleteStiklingLinkCanOpenAnAnonymousPreview() = runBlocking {
        assertEquals(token, inviteToken("$JOIN_BASE$token"))
        assertEquals(token, inviteToken("HTTPS://STIKLING.APP/join/$token/?from=message"))
        for (link in listOf("https://stikling.app.example/join/$token", "$JOIN_BASE$token/extra",
            "https://evil@stikling.app/join/$token", "$JOIN_BASE/../me", token, "$JOIN_BASE${token.drop(1)}")) {
            assertNull(inviteToken(link))
        }
        var gone = false
        val client = HttpClient(MockEngine { request ->
            assertNull(request.headers[HttpHeaders.Authorization])
            assertNotNull(request.headers["X-Stikling-Android"])
            assertEquals("/invites/$token", request.url.encodedPath)
            if (gone) respond("", HttpStatusCode.Gone)
            else respond("""{"collectionName":"Garden","invitedByName":null,"role":"helper","managesPeople":false,"plants":2,"cuttings":3}""")
        })
        val result = checkNotNull(previewInvite(client, token))
        assertEquals(CollectionRole.Helper, result.role)
        assertNull(result.by)
        assertFalse(result.toString().contains(token))
        gone = true
        assertNull(previewInvite(client, token))
        client.close()
    }

    @Test
    fun aViewerCanLeaveOnlyAfterSeeingTheWarningAndCannotInviteOrRename() {
        var left = false
        val client = HttpClient(MockEngine {
            respond("""{"id":"$id","name":"Garden","members":[{"personId":"$person","role":"viewer","managesPeople":false,"isOwner":false}]}""")
        })
        val api = HttpSyncServer(client, "https://example.test") { "signed-in" }.people
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    Page {
                        PeoplePanel(api, id, person, {}, { Waiting(changes = 1) }, { left = true; null })
                    }
                }
            }
        }
        app.waitUntil(5_000) { app.onAllNodesWithText("Leave collection").fetchSemanticsNodes().isNotEmpty() }
        app.onNodeWithText("Rename collection").assertDoesNotExist()
        app.onNodeWithText("Invite someone").assertDoesNotExist()
        app.onNodeWithText("Leave collection").performScrollTo().performClick()
        app.onNodeWithText("Some changes may only be on this phone", substring = true).assertExists()
        assertFalse(left)
        app.onNodeWithText("Leave collection").performScrollTo().performClick()
        app.waitForIdle()
        assertTrue(left)
        client.close()
    }
}
