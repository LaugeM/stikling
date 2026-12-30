package app.stikling.account

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import app.stikling.MainActivity
import app.stikling.StiklingTheme
import app.stikling.Waiting
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HttpSyncServer
import app.stikling.core.sync.SyncHttpException
import app.stikling.problems.Page
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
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

    private val other = "550e8400-e29b-41d4-a716-446655440009"
    private val annas = """{"id":"$id","name":"My plants","members":[{"personId":"$person","role":"viewer","managesPeople":false,"isOwner":false},
        {"personId":"$other","name":"Anna","role":"editor","managesPeople":true,"isOwner":true}]}"""

    private fun panel(client: HttpClient) {
        val api = HttpSyncServer(client, "https://example.test") { "signed-in" }.people
        show { PeoplePanel(api, id, person, {}, { Waiting() }, { null }) }
    }

    @Test
    fun aDefaultNameIsReadAsWhoseItIsInTheHeadingAndTheLeaveQuestion() {
        val client = HttpClient(MockEngine { respond(annas) })
        panel(client)
        waitFor("Anna's plants")
        app.onNodeWithText("Leave collection").performScrollTo().performClick()
        waitUntilShown("Leave Anna's plants?")
        app.onNodeWithText("My plants", substring = true).assertDoesNotExist()
        client.close()
    }

    @Test
    fun renamingStartsFromTheNameItself() {
        val client = HttpClient(MockEngine { request ->
            if (request.url.encodedPath.endsWith("/invites")) respond("[]")
            else respond("""{"id":"$id","name":"My plants","members":[{"personId":"$person","name":"Sam","role":"editor","managesPeople":true,"isOwner":true}]}""")
        })
        panel(client)
        waitFor("Your plants")
        app.onNodeWithText("Rename collection").performScrollTo().performClick()
        app.onNodeWithText("My plants").assertExists()
        client.close()
    }

    @Test
    fun aSlowAnswerIsSaidToBeMissingAndIsStillShownWhenItComes() {
        val answer = CompletableDeferred<Unit>()
        val client = HttpClient(MockEngine {
            answer.await()
            respond(annas)
        })
        panel(client)
        app.onNodeWithText("Waiting for a reply", substring = true).assertExists()
        app.onNodeWithText("No answer yet", substring = true).assertDoesNotExist()
        app.mainClock.advanceTimeBy(PEOPLE_PATIENCE_MS + 500)
        waitUntilShown("No answer yet")
        app.onNodeWithText("Waiting for a reply", substring = true).assertDoesNotExist()
        answer.complete(Unit)
        waitFor("Anna's plants")
        app.onNodeWithText("No answer yet", substring = true).assertDoesNotExist()
        client.close()
    }

    @Test
    fun withNoNetworkItSaysSoAtOnceAndAsksNothing() {
        shadowOf(app.activity.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        var calls = 0
        val client = HttpClient(MockEngine {
            calls++
            respond(annas)
        })
        panel(client)
        waitUntilShown("Could not get an answer")
        app.onNodeWithText("Refresh").assertIsEnabled()
        assertEquals(0, calls)
        client.close()
    }

    @Test
    fun anInvitationReadsADefaultNameAsTheOwners() {
        val client = HttpClient(MockEngine {
            respond("""{"collectionName":"My plants","ownerName":"Anna","invitedByName":null,"role":"viewer","managesPeople":false,"plants":0,"cuttings":0}""")
        })
        show { JoinPreview(token, { true }, {}) { previewInvite(client, it) } }
        waitFor("Anna's plants")
        client.close()
    }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        app.activityRule.scenario.onActivity { it.setContent { StiklingTheme { Page { content() } } } }
        app.waitForIdle()
    }

    private fun waitFor(text: String) =
        app.waitUntil(5_000) { app.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun aLinkIsFoundInsideAMessage() {
        for (text in listOf("$JOIN_BASE$token", "Come and join: $JOIN_BASE$token. See you!", "Garden\n$JOIN_BASE$token\nBo",
            "(${JOIN_BASE}$token)", "\u201c$JOIN_BASE$token\u201d", "\u00bb$JOIN_BASE$token\u00ab", "$JOIN_BASE$token\u2026", "See https://example.com/a and $JOIN_BASE$token")) assertEquals(text, token, findInvite(text))
        for (text in listOf(null, "", "Hello", token, "$JOIN_BASE${token.drop(1)}", "https://example.com/?to=$JOIN_BASE$token")) {
            assertNull(text, findInvite(text))
        }
    }

    @Test
    fun pastingWithoutALinkSaysSoAndNotThatAnInvitationIsDead() {
        val clipboard = app.activity.getSystemService(ClipboardManager::class.java)
        clipboard.clearPrimaryClip()
        show { PasteInvitation() }
        app.onNodeWithText("Paste invitation link").performClick()
        app.onNodeWithText("There is no complete invitation link", substring = true).assertExists()
        clipboard.setPrimaryClip(ClipData.newPlainText("", "Water the fern"))
        app.onNodeWithText("Paste invitation link").performClick()
        app.onNodeWithText("There is no complete invitation link", substring = true).assertExists()
        app.onNodeWithText("This invitation is invalid", substring = true).assertDoesNotExist()
    }

    @Test
    fun aPreviewThatWasAskedForTooOftenCanBeTriedAgain() {
        var calls = 0
        show {
            JoinPreview(token, { true }, {}) {
                if (calls++ == 0) throw SyncHttpException(429)
                Preview("Garden", "Bo", CollectionRole.Helper, false, 1, 0)
            }
        }
        app.onNodeWithText("Too many requests right now", substring = true).assertExists()
        app.onNodeWithText("ten open invitations", substring = true).assertDoesNotExist()
        app.onNodeWithText("Refresh").performClick()
        waitFor("Garden")
        assertEquals(2, calls)
    }

    @Test
    fun aNewProcessReadsTheInvitationFromTheIntentAgain() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("$JOIN_BASE$token"))
        // Saved state but a new ViewModel, as when Android starts the process again.
        val activity = Robolectric.buildActivity(JoinActivity::class.java, intent).create(Bundle()).get()
        assertEquals(token, ViewModelProvider(activity)[IncomingInvite::class.java].token)
    }

    @Test
    fun cancellingAnInvitationDiscardsItsRoleAndPrivateNote() {
        val sent = CompletableDeferred<String>()
        val client = HttpClient(MockEngine { request ->
            when {
                request.method == HttpMethod.Post -> {
                    sent.complete(request.body.toByteArray().decodeToString())
                    respond("""{"id":"$id","role":"viewer","managesPeople":false,"expiresAt":"2027-01-05T10:00:00Z","token":"$token"}""", HttpStatusCode.Created)
                }
                request.url.encodedPath.endsWith("/invites") -> respond("[]")
                else -> respond("""{"id":"$id","name":"Garden","members":[{"personId":"$person","name":"Sam","role":"editor","managesPeople":true,"isOwner":true}]}""")
            }
        })
        try {
            panel(client)
            waitFor("Invite someone")
            fun invite() = app.onNodeWithText("Invite someone").performScrollTo().performClick()
            invite()
            app.onNodeWithContentDescription("What can they do?").performScrollTo().performClick()
            app.onNode(hasText("Can edit and add people") and hasAnyAncestor(isPopup())).performClick()
            app.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("For Bo")
            app.onNodeWithText("Cancel").performScrollTo().performClick()
            invite()
            app.onNodeWithContentDescription("What can they do?")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Can view"))
            app.onNodeWithText("For Bo").assertDoesNotExist()
            app.onNodeWithText("Make invitation link").performScrollTo().performClick()
            app.waitUntil(5_000) { sent.isCompleted }
            assertEquals("""{"role":"viewer","managesPeople":false}""", runBlocking { sent.await() })
        } finally {
            client.close()
        }
    }

    @Test
    fun theRolePickerAndEachInvitationHaveTheirOwnNamesAndOnlyInvitingHasTheInvitationLimit() {
        var busy = false
        val client = HttpClient(MockEngine { request ->
            when {
                busy || request.method == HttpMethod.Post -> respond("", HttpStatusCode.TooManyRequests)
                request.url.encodedPath.endsWith("/invites") -> respond("""[
                    {"id":"${id.dropLast(1)}2","token":"$token","role":"viewer","managesPeople":false,"forName":"Bo","createdByName":"Sam","expiresAt":"2027-01-05T10:00:00Z"},
                    {"id":"${id.dropLast(1)}3","token":"$token","role":"viewer","managesPeople":false,"forName":null,"createdByName":"Sam","expiresAt":"2027-01-06T10:00:00Z"}]""")
                else -> respond("""{"id":"$id","name":"Garden","members":[{"personId":"$person","name":"Sam","role":"editor","managesPeople":true,"isOwner":true}]}""")
            }
        })
        val api = HttpSyncServer(client, "https://example.test") { "signed-in" }.people
        show { PeoplePanel(api, id, person, {}, { Waiting() }, { null }) }
        waitFor("Withdraw invitation")
        for (action in listOf("Copy invitation link", "Share invitation link", "Withdraw invitation")) {
            app.onNodeWithContentDescription("$action: Bo, Can view, Invited by Sam, Expires", substring = true).assertExists()
            app.onNodeWithContentDescription("$action: Can view, Invited by Sam, Expires", substring = true).assertExists()
        }
        app.onNodeWithText("Invite someone").performScrollTo().performClick()
        app.onNodeWithContentDescription("What can they do?")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Can view"))
        app.onNodeWithText("Make invitation link").performScrollTo().performClick()
        waitUntilShown("There can be ten open invitations")
        busy = true
        app.onNodeWithText("Refresh").performScrollTo().performClick()
        waitUntilShown("Too many requests right now")
        client.close()
    }

    private fun waitUntilShown(start: String) =
        app.waitUntil(5_000) { app.onAllNodesWithText(start, substring = true).fetchSemanticsNodes().isNotEmpty() }
}
