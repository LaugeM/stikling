package app.stikling.swap

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.guides.AppText
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.ServerCopy
import app.stikling.reminders.reminderScope
import app.stikling.today.CombinedTodayApp
import app.stikling.today.TodayHelper
import app.stikling.today.TodayOwner
import app.stikling.today.TodayViewer
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Open a reservation from More and return to the swap list. All four cached memberships are offline. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w360dp-h800dp", application = CombinedTodayApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReservedSubjectEntryTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as CombinedTodayApp

    @After fun close() = runBlocking {
        app.sync.hidden()
        app.account.signOut()
        withTimeout(10_000) { reminderScope.coroutineContext[Job]!!.children.toList().forEach { it.join() } }
        app.records.close()
    }

    private fun waitFor(matcher: SemanticsMatcher) = ui.waitUntil(20_000) {
        ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    }

    private fun openReservations(includePlant: Boolean = false) {
        val application = app
        ui.waitUntil("Wait for the signed-in collection's local records", 20_000) {
            ui.onAllNodes(isRoot()).fetchSemanticsNodes()
            val sync = application.sync.state.value
            sync.active?.space == application.space && sync.localLoaded
        }
        try {
            ui.waitUntil("Wait for the initial collection sync to finish", 20_000) {
                !application.sync.state.value.running
            }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("Sync state after loading local records: ${application.sync.state.value}", timeout)
        }
        val active = requireNotNull(app.sync.state.value.active)
        assertEquals(app.memberRole, active.role)
        assertEquals(app.owns, app.sync.state.value.memberships.single { it.id == app.first }.isOwner)
        fun id(n: Int) = "ce190000-0000-4000-8000-" + n.toString().padStart(12, '0')
        fun record(kind: String, n: Int, fields: String) = RawRecord.read(active.space, kind, """{"id":"${id(n)}",$fields}""")
        fun batch(n: Int) = record("propagations", n,
            """"genus":"Aloe","type":"Seed","stage":"Rooted","startedOn":"2026-03-01","initialCount":1,"spareCount":1""")
        fun held(n: Int, recipient: String, note: String) = record("promises", n + 10,
            """"of":"Propagation","subjectId":"${id(n)}","to":"$recipient","state":"Reserved","madeOn":"2026-03-15","note":"$note"""")
        val recipient = "Robin from the north greenhouse"
        val chosenNote = "Envelope B"
        val records = buildList {
            add(batch(1))
            add(batch(2))
            add(held(1, "Kai", "Envelope A"))
            add(held(2, recipient, chosenNote))
            if (includePlant) {
                // A plant can have the same id as the batch. The row must open the right profile.
                add(record("plants", 2, """"nickname":"Mother aloe","spare":"UpForSwap""""))
                add(record("promises", 13,
                    """"of":"Plant","subjectId":"${id(2)}","to":"Lee","state":"Reserved","madeOn":"2026-03-15","note":"Pot C""""))
            }
        }
        runBlocking { app.records.open().saveFromServer(records.map { ServerCopy(it, null) }) }
        // The links to guides on a profile are read once. Read them first, so the profile doesn't settle while it is checked.
        runBlocking { assertNotNull(app.texts.get(AppText.Guides, app.getString(R.string.today_language))) }

        val more = app.getString(R.string.more)
        val swap = app.getString(R.string.offer_swaptitle)
        ui.onNodeWithText(more).performClick()
        ui.onNodeWithText(swap).performScrollTo().performClick()
        val name = app.getString(R.string.today_list_of_seed, "Aloe")
        val reserved = app.getString(R.string.offer_swapreservedfor, recipient)
        val all = app.getString(R.string.offer_swapallreserved)
        val stage = app.getString(R.string.prop_stage_sprouted)
        val link = hasClickAction() and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val row = link and hasText(name) and hasText(all) and hasText(stage) and hasText(reserved)
        waitFor(row)
        ui.onAllNodes(link and hasText(name)).assertCountEquals(2)
        ui.onNode(row).performScrollTo().assertHeightIsAtLeast(48.dp)
        // The entire recipient is readable at 200%; none of it is hidden behind an ellipsis.
        val measured = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(reserved, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(measured) }
        val text = measured.single()
        assertTrue(text.lineCount > 0)
        assertFalse(text.didOverflowHeight)
        for (i in 0 until text.lineCount) {
            assertFalse(text.isLineEllipsized(i))
            assertTrue(text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
        }
        ui.onNode(row).performClick()

        fun showPromise(note: String) {
            // A part above that is read later can push the promises out of view again, so scroll until the note is there.
            ui.waitUntil("Shows $note", 20_000) {
                runCatching { ui.onNode(hasScrollToIndexAction()).performScrollToKey("promises") }.isSuccess &&
                    ui.onAllNodesWithText(note).fetchSemanticsNodes().isNotEmpty()
            }
        }
        showPromise(chosenNote)
        ui.onNodeWithText(recipient).assertExists()
        ui.onNodeWithText("Envelope A").assertDoesNotExist()
        val handOver = ui.onNodeWithText(app.getString(R.string.promises_sellers_promises_hand_over))
        if (active.canEdit) handOver.assertHasClickAction() else handOver.assertDoesNotExist()
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor(row)
        if (includePlant) {
            val plant = link and hasText("Mother aloe") and hasText(app.getString(R.string.offer_swapreservedfor, "Lee"))
            ui.onNode(plant).performScrollTo().performClick()
            showPromise("Pot C")
            ui.onNodeWithText(chosenNote).assertDoesNotExist()
            ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            waitFor(plant)
        }
        runBlocking {
            val store = app.records.open()
            records.forEach { assertEquals(it.json, store.find(it.key)?.json) }
        }
    }

    @Test @Config(application = TodayOwner::class)
    fun ownerOpensTheReservation() = openReservations()

    @Test fun editorOpensBothProfilesWithTheSameId() = openReservations(includePlant = true)

    @Test @Config(application = TodayHelper::class)
    fun helperReadsTheReservation() = openReservations()

    @Test @Config(application = TodayViewer::class, qualifiers = "da-rDK-w320dp-h720dp", fontScale = 2f)
    fun viewerReadsTheWholeDanishReservationAtDoubleTextSize() = openReservations()
}
