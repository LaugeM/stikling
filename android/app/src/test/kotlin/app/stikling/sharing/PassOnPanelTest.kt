package app.stikling.sharing

import android.content.Intent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.Restart
import app.stikling.StiklingTheme
import app.stikling.account.SignIn
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The offer to send whoever got a plant or cutting its history. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PassOnPanelTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private val subjectId = "00000000-0000-4000-8000-000000000001"
    private val linkId = "00000000-0000-4000-8000-000000000099"
    private val url = "https://share.stikling.app/example"
    private val link = ShareLink(linkId, subjectId, 0, url, true, null, null, emptyList())

    /** A share link server: [existing] is what is on already, and [made] is what a new request answers. */
    private class FakeLinks(var existing: ShareLink? = null, var made: ShareLink? = null) : PassOnLinks {
        override val about = "test"
        var failure: Exception? = null
        val created = mutableListOf<Boolean>()
        override suspend fun read(): ShareLink? {
            failure?.let { throw it }
            return existing
        }
        override suspend fun create(showNotes: Boolean): ShareLink {
            failure?.let { throw it }
            created += showNotes
            existing = checkNotNull(made)
            return checkNotNull(made)
        }
    }

    @Before fun forgetEarlierNotes() = notesOnTheirWay.clear()

    private fun text(res: Int, vararg args: Any) = ui.activity.getString(res, *args)

    private fun button(label: String) = ui.onNode(hasText(label) and hasClickAction())

    private fun switch(label: String) = ui.onNode(hasText(label) and isToggleable())

    private fun open(
        signedIn: Boolean = true, carriedNote: String? = null, links: PassOnLinks,
        sync: suspend () -> Boolean = { true }, addNote: suspend (String) -> Boolean = { true },
        close: () -> Unit = {}, onChangePage: () -> Unit = {}, signIn: SignIn? = null,
    ): Restart {
        val restart = Restart(ui)
        restart.show {
            CompositionLocalProvider(LocalPassOnSignIn provides signIn) {
                StiklingTheme {
                    PassOnPanel(signedIn, carriedNote, links, sync, addNote, close, onChangePage)
                }
            }
        }
        return restart
    }

    private fun shared(): Intent {
        val chooser = shadowOf(ui.activity).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val payload = chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals(Intent.ACTION_SEND, payload.action)
        assertEquals("text/plain", payload.type)
        assertEquals(url, payload.getStringExtra(Intent.EXTRA_TEXT))
        return chooser
    }

    @Test
    fun signedOutItSaysItNeedsAnAccountAndOffersSignIn() {
        var started = 0
        var closed = 0
        open(signedIn = false, links = FakeLinks(), close = { closed++ }, signIn = SignIn(false, false) { started++ })
        ui.onNodeWithText(text(R.string.pass_on_needs_account)).assertExists()
        button(text(R.string.sign_in)).performClick()
        ui.waitForIdle()
        assertEquals(1, started)
        assertEquals(1, closed)
    }

    @Test
    fun notNowClosesIt() {
        var closed = 0
        open(links = FakeLinks(), close = { closed++ })
        button(text(R.string.pass_on_not_now)).performClick()
        ui.waitForIdle()
        assertEquals(1, closed)
    }

    @Test
    fun sendingWithTheNotesSwitchOffMakesTheLinkWithoutNotes() {
        val links = FakeLinks(made = link.copy(showNotes = false))
        var synced = 0
        var closed = 0
        open(links = links, sync = { synced++; true }, close = { closed++ })
        switch(text(R.string.pass_on_show_notes)).assertIsOn().performClick()
        switch(text(R.string.pass_on_show_notes)).assertIsOff()
        button(text(R.string.pass_on_send)).performClick()
        ui.waitUntil(10_000) { links.created.isNotEmpty() }
        ui.waitForIdle()
        assertEquals(listOf(false), links.created)
        // The sync comes before the link is asked for
        assertEquals(1, synced)
        shared()
        assertEquals(1, closed)
    }

    @Test
    fun aFailedLinkSaysSoAndCanBeTriedAgainWithoutWritingTheNote() {
        val links = FakeLinks(made = link)
        links.failure = IOException("offline")
        val notes = mutableListOf<String>()
        open(links = links, carriedNote = "Sumatra 12", addNote = { notes.add(it) })
        switch(text(R.string.plant_actions_add_note, "Sumatra 12")).assertIsOff().performClick()
        button(text(R.string.pass_on_send)).performClick()
        ui.waitUntil(10_000) {
            ui.onAllNodes(hasText(text(R.string.pass_on_offline))).fetchSemanticsNodes().isNotEmpty()
        }
        // Nothing was written and no share menu opened
        assertTrue(notes.isEmpty())
        assertNull(shadowOf(ui.activity).nextStartedActivity)

        links.failure = null
        button(text(R.string.pass_on_send)).performClick()
        ui.waitUntil(10_000) { links.created.isNotEmpty() }
        ui.waitForIdle()
        // The note is written only once the link was made
        assertEquals(listOf("Sumatra 12"), notes)
        shared()
    }

    @Test
    fun theCarriedNoteIsWrittenOnlyAfterTheLinkExists() {
        val links = FakeLinks(made = link)
        val notes = mutableListOf<String>()
        var closed = 0
        open(links = links, carriedNote = "Sumatra 12", addNote = { notes.add(it) }, close = { closed++ })
        assertTrue(notes.isEmpty())
        switch(text(R.string.plant_actions_add_note, "Sumatra 12")).assertIsOff().performClick()
        button(text(R.string.pass_on_send)).performClick()
        ui.waitUntil(10_000) { closed == 1 }
        // The notes switch was left on, so the link shows them
        assertEquals(listOf(true), links.created)
        assertEquals(listOf("Sumatra 12"), notes)
        shared()
    }

    @Test
    fun aLinkThatAlreadyExistsIsUsedAndCanBeChanged() {
        val links = FakeLinks(existing = link)
        var changed = 0
        var closed = 0
        open(links = links, close = { closed++ }, onChangePage = { changed++ })
        ui.waitUntil(10_000) {
            ui.onAllNodes(hasText(text(R.string.pass_on_change))).fetchSemanticsNodes().isNotEmpty()
        }
        // The switches are for making a link, so they are gone once there is one
        switch(text(R.string.pass_on_show_notes)).assertDoesNotExist()
        button(text(R.string.pass_on_change)).performClick()
        ui.waitForIdle()
        assertEquals(1, changed)
        // Sending uses the link that is there without making another
        button(text(R.string.pass_on_send)).performClick()
        ui.waitForIdle()
        assertTrue(links.created.isEmpty())
        shared()
        assertEquals(1, closed)
    }

    @Test
    fun aLinkThatWasOnWithNotesIsNotSentUnseenWhenTheyWereTurnedOff() {
        // The first reading found no link, and the server answers the one another phone made
        val links = FakeLinks(made = link)
        open(links = links)
        switch(text(R.string.pass_on_show_notes)).performClick()
        button(text(R.string.pass_on_send)).performClick()
        ui.waitUntil(10_000) {
            ui.onAllNodes(hasText(text(R.string.pass_on_notes_are_on))).fetchSemanticsNodes().isNotEmpty()
        }
        assertNull(shadowOf(ui.activity).nextStartedActivity)
        button(text(R.string.pass_on_change)).assertExists()
        // Having been told, the person can send it as it is
        button(text(R.string.pass_on_send)).performClick()
        ui.waitForIdle()
        shared()
    }

    @Test
    fun noLinkIsMadeWhileChangesAreOnlyOnThePhone() {
        val links = FakeLinks(made = link)
        open(links = links, sync = { false })
        button(text(R.string.pass_on_send)).performClick()
        ui.waitUntil(10_000) {
            ui.onAllNodes(hasText(text(R.string.publish_sync))).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(links.created.isEmpty())
        assertNull(shadowOf(ui.activity).nextStartedActivity)
    }

    @Test
    fun turningThePhoneWhileTheNoteIsWrittenLetsItFinish() {
        val started = CompletableDeferred<Unit>()
        val go = CompletableDeferred<Unit>()
        val notes = mutableListOf<String>()
        val restart = open(links = FakeLinks(made = link), carriedNote = "Sumatra 12",
            addNote = { started.complete(Unit); go.await(); notes.add(it) })
        switch(text(R.string.plant_actions_add_note, "Sumatra 12")).performClick()
        button(text(R.string.pass_on_send)).performClick()
        ui.waitForIdle()
        assertTrue(started.isCompleted)
        restart.turn()
        ui.waitForIdle()
        go.complete(Unit)
        ui.waitForIdle()
        assertEquals(listOf("Sumatra 12"), notes)
        // The sheet that asked is gone, so no share menu opens by itself
        assertNull(shadowOf(ui.activity).nextStartedActivity)
    }

    @Test
    fun closingItWhileTheLinkIsMadeOpensNoShareMenu() {
        val go = CompletableDeferred<Unit>()
        var asked = false
        val slow = object : PassOnLinks {
            override val about = "test"
            override suspend fun read(): ShareLink? = null
            override suspend fun create(showNotes: Boolean): ShareLink { asked = true; go.await(); return link }
        }
        var shown by mutableStateOf(true)
        Restart(ui).show {
            StiklingTheme { if (shown) PassOnPanel(true, null, slow, { true }, { true }, { shown = false }, {}) }
        }
        button(text(R.string.pass_on_send)).performClick()
        ui.waitForIdle()
        assertTrue(asked)
        button(text(R.string.pass_on_not_now)).performClick()
        ui.waitForIdle()
        go.complete(Unit)
        ui.waitForIdle()
        assertNull(shadowOf(ui.activity).nextStartedActivity)
    }

    @Test
    fun aNoteThatWasNotSavedIsSaidBeforeTheLinkIsSent() {
        open(links = FakeLinks(made = link), carriedNote = "Sumatra 12", addNote = { false })
        switch(text(R.string.plant_actions_add_note, "Sumatra 12")).performClick()
        button(text(R.string.pass_on_send)).performClick()
        ui.waitUntil(10_000) {
            ui.onAllNodes(hasText(text(R.string.pass_on_note_failed))).fetchSemanticsNodes().isNotEmpty()
        }
        assertNull(shadowOf(ui.activity).nextStartedActivity)
        button(text(R.string.pass_on_send)).performClick()
        ui.waitForIdle()
        shared()
    }

    @Test
    fun aNoteThatIsNotOnTheServerYetIsSaidBeforeTheLinkIsSent() {
        var syncs = 0
        // The first sync goes well, and the connection is gone when the note should go up
        open(links = FakeLinks(made = link), carriedNote = "Sumatra 12", sync = { ++syncs == 1 })
        switch(text(R.string.plant_actions_add_note, "Sumatra 12")).performClick()
        button(text(R.string.pass_on_send)).performClick()
        ui.waitUntil(10_000) {
            ui.onAllNodes(hasText(text(R.string.pass_on_note_waiting))).fetchSemanticsNodes().isNotEmpty()
        }
        assertNull(shadowOf(ui.activity).nextStartedActivity)
        button(text(R.string.pass_on_send)).performClick()
        ui.waitForIdle()
        shared()
    }

    @Test
    fun aNoteThatWasNotSavedWhileThePhoneWasTurnedIsStillSaid() {
        val go = CompletableDeferred<Unit>()
        val restart = open(links = FakeLinks(made = link), carriedNote = "Sumatra 12", addNote = { go.await(); false })
        switch(text(R.string.plant_actions_add_note, "Sumatra 12")).performClick()
        button(text(R.string.pass_on_send)).performClick()
        ui.waitForIdle()
        restart.turn()
        ui.waitForIdle()
        // Sent again before the note is saved: nothing leaves until it is known how that went
        button(text(R.string.pass_on_send)).performClick()
        ui.waitForIdle()
        assertNull(shadowOf(ui.activity).nextStartedActivity)
        go.complete(Unit)
        ui.waitForIdle()
        ui.onNodeWithText(text(R.string.pass_on_note_failed)).assertExists()
        assertNull(shadowOf(ui.activity).nextStartedActivity)
        button(text(R.string.pass_on_send)).performClick()
        ui.waitForIdle()
        shared()
    }

    @Test
    fun aLinkFoundBeforeItsNoteIsSavedWaitsForTheNote() {
        val go = CompletableDeferred<Unit>()
        var onServer: ShareLink? = null
        // The server has made the link, and the answer is still on its way when the phone is turned
        val slow = object : PassOnLinks {
            override val about = "test"
            override suspend fun read(): ShareLink? = onServer
            override suspend fun create(showNotes: Boolean): ShareLink { onServer = link; go.await(); return link }
        }
        val restart = open(links = slow, carriedNote = "Sumatra 12", addNote = { false })
        switch(text(R.string.plant_actions_add_note, "Sumatra 12")).performClick()
        button(text(R.string.pass_on_send)).performClick()
        ui.waitForIdle()
        restart.turn()
        ui.waitForIdle()
        button(text(R.string.pass_on_send)).performClick()
        ui.waitForIdle()
        assertNull(shadowOf(ui.activity).nextStartedActivity)
        go.complete(Unit)
        ui.waitForIdle()
        ui.onNodeWithText(text(R.string.pass_on_note_failed)).assertExists()
        assertNull(shadowOf(ui.activity).nextStartedActivity)
    }

    @Test
    fun aLinkWhoseAnswerWasLostIsNotSentWithoutSayingTheNoteIsMissing() {
        val go = CompletableDeferred<Unit>()
        var onServer: ShareLink? = null
        val lost = object : PassOnLinks {
            override val about = "test"
            override suspend fun read(): ShareLink? = onServer
            override suspend fun create(showNotes: Boolean): ShareLink { onServer = link; go.await(); throw java.io.IOException() }
        }
        val restart = open(links = lost, carriedNote = "Sumatra 12")
        switch(text(R.string.plant_actions_add_note, "Sumatra 12")).performClick()
        button(text(R.string.pass_on_send)).performClick()
        ui.waitForIdle()
        restart.turn()
        ui.waitForIdle()
        button(text(R.string.pass_on_send)).performClick()
        ui.waitForIdle()
        go.complete(Unit)
        ui.waitForIdle()
        ui.onNodeWithText(text(R.string.pass_on_note_failed)).assertExists()
        assertNull(shadowOf(ui.activity).nextStartedActivity)
        button(text(R.string.pass_on_send)).performClick()
        ui.waitForIdle()
        shared()
    }

    @Test
    fun theSwitchesStayWhileThePanelIsTurned() {
        val restart = open(links = FakeLinks(), carriedNote = "Sumatra 12")
        switch(text(R.string.pass_on_show_notes)).assertIsOn().performClick()
        switch(text(R.string.pass_on_show_notes)).assertIsOff()
        switch(text(R.string.plant_actions_add_note, "Sumatra 12")).assertIsOff().performClick()
        restart.turn()
        ui.waitForIdle()
        switch(text(R.string.pass_on_show_notes)).assertIsOff()
        switch(text(R.string.plant_actions_add_note, "Sumatra 12")).assertIsOn()
        // Nothing was made or sent by turning the phone
        ui.onNodeWithText(text(R.string.pass_on_send)).assertExists()
    }

    @Test
    fun aCollectionWithTooManyPagesIsToldHowManyThereCanBe() {
        val links = FakeLinks().apply { failure = SharingFailure(409, Conflict.TooManyPages) }
        open(links = links)
        button(text(R.string.pass_on_send)).performClick()
        ui.waitUntil(10_000) { ui.onAllNodes(hasText(text(R.string.publish_full, MAX_SHARED_PAGES))).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun aLinkTheServerRefusedLeavesNoMessageAboutItsNoteForALaterLink() {
        val links = FakeLinks(made = link).apply { failure = SharingFailure(409, Conflict.TooManyPages) }
        open(carriedNote = "Flores", links = links)
        switch(text(R.string.plant_actions_add_note, "Flores")).performClick()
        button(text(R.string.pass_on_send)).performClick()
        ui.waitUntil(10_000) { ui.onAllNodes(hasText(text(R.string.publish_full, MAX_SHARED_PAGES))).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(notesOnTheirWay.isEmpty())
        links.failure = null
        switch(text(R.string.plant_actions_add_note, "Flores")).performClick()
        button(text(R.string.pass_on_send)).performClick()
        ui.waitUntil(10_000) { shadowOf(ui.activity).peekNextStartedActivity() != null }
        shared()
    }

    @Test
    fun anOldAnswerAboutTheLinkDoesNotHideTheOneThatWasJustMade() {
        val answer = CompletableDeferred<ShareLink?>()
        var answered = false
        val links = object : PassOnLinks {
            override val about = "slow"
            override suspend fun read(): ShareLink? = answer.await().also { answered = true }
            override suspend fun create(showNotes: Boolean): ShareLink = link
        }
        open(links = links, carriedNote = "Sumatra 12", addNote = { false })
        switch(text(R.string.plant_actions_add_note, "Sumatra 12")).performClick()
        button(text(R.string.pass_on_send)).performClick()
        ui.waitUntil(10_000) { ui.onAllNodes(hasText(text(R.string.pass_on_change))).fetchSemanticsNodes().isNotEmpty() }
        answer.complete(null)
        ui.waitUntil(10_000) { answered }
        ui.waitForIdle()
        button(text(R.string.pass_on_change)).assertExists()
    }

    @Test
    fun anEarlierTryDoesNotTakeTheMessageOfALaterOne() {
        val go = CompletableDeferred<Unit>()
        var asked = false
        val links = object : PassOnLinks {
            override val about = "twice"
            override suspend fun read(): ShareLink? = null
            override suspend fun create(showNotes: Boolean): ShareLink {
                asked = true
                go.await()
                throw SharingFailure(409)
            }
        }
        open(links = links, carriedNote = "Sumatra 12")
        switch(text(R.string.plant_actions_add_note, "Sumatra 12")).performClick()
        button(text(R.string.pass_on_send)).performClick()
        ui.waitUntil(10_000) { asked }
        // What another panel for the same plant has put there meanwhile
        val later = CompletableDeferred(R.string.pass_on_note_failed)
        notesOnTheirWay["twice"] = later
        go.complete(Unit)
        ui.waitUntil(10_000) { ui.onAllNodes(hasText(text(R.string.pass_on_send))).fetchSemanticsNodes().isNotEmpty() }
        ui.waitForIdle()
        assertSame(later, notesOnTheirWay["twice"])
    }
}
