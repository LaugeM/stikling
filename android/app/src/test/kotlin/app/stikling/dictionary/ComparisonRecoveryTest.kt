package app.stikling.dictionary

import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.R
import app.stikling.compare.CompareDrafts
import app.stikling.compare.CompareScreen
import app.stikling.core.storage.MainSpaces
import app.stikling.core.sync.CollectionRole
import app.stikling.moving.Words
import app.stikling.plantform.FormPlace
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
class ComparisonRecoveryTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule val scratch = TemporaryFolder()
    private val app get() = ui.activity.application as StiklingApplication
    @After fun close() = runBlocking { app.records.close() }

    @Test fun lastEditRecoversAfterProcessDeathButAStartWithNoVisitCannotKeepIt() = runBlocking {
        val root = scratch.newFolder()
        val before = CompareDrafts(root)
        val session = before.start(null)
        val key = UUID.randomUUID().toString()
        val visit = session.visit(key, ActiveRecords(), FormPlace.More)
        val release = CountDownLatch(1)
        before.later { release.await(5, TimeUnit.SECONDS) }
        // Both setters return without waiting for the worker, with only the latest input to flush.
        repeat(25) { visit.input.set("Synthetic list " + it) }
        visit.answer.set("Synthetic edited answer")
        assertTrue(root.walk().none { it.isFile })
        release.countDown()
        val state = session.saved()
        assertTrue(root.walk().any { it.isFile })
        // New stores share only the disk path: no in-memory references cross this boundary.
        val after = CompareDrafts(root)
        val recovered = after.start(state).visit(key, ActiveRecords(), FormPlace.More)
        assertEquals("Synthetic list 24", recovered.input.load())
        assertEquals("Synthetic edited answer", recovered.answer.load())
        val fresh = CompareDrafts(root)
        fresh.start(null)
        fresh.checkpoint()
        assertTrue("Abandoned session survived", root.walk().none { it.isFile })
    }

    @Test fun forgettingThePersonAndClosingTheRouteRemovePendingDataToo() = runBlocking {
        val root = scratch.newFolder()
        val disk = CompareDrafts(root)
        val session = disk.start(null)
        fun open() = session.visit(UUID.randomUUID().toString(), ActiveRecords(), FormPlace.Plants)
        val first = open()
        first.input.set("Synthetic discarded list")
        first.forget()
        first.input.set("Late callback ignored")
        disk.checkpoint()
        assertTrue(root.walk().none { it.isFile })
        open().answer.set("Synthetic discarded reply")
        disk.forget(MainSpaces.person)
        disk.checkpoint()
        assertTrue(root.walk().none { it.isFile })
    }

    @Test fun aRestoredCoveredRouteAndALateEditorCallbackCannotOutliveTheChangedRole() = runBlocking {
        val root = scratch.newFolder()
        val prior = CompareDrafts(root).start(null)
        val here = UUID.randomUUID().toString()
        val covered = UUID.randomUUID().toString()
        val editor = ActiveRecords(role = CollectionRole.Editor)
        prior.visit(here, editor, FormPlace.More).input.set("Synthetic editor text")
        prior.visit(covered, editor, FormPlace.Search).answer.set("Synthetic covered reply")
        val saved = prior.saved()
        val disk = CompareDrafts(root)
        val current = disk.start(saved)
        val old = current.visit(here, editor, FormPlace.More)
        val viewer = editor.copy(role = CollectionRole.Viewer)
        val fresh = current.visit(here, viewer, FormPlace.More)
        assertEquals("", fresh.input.load())
        fresh.input.set("Synthetic viewer text")
        old.forget()
        old.input.set("Ignored synthetic late write")
        assertEquals(setOf(here), current.saved().getBundle("visits")!!.keySet())
        assertFalse(root.walk().any { it.name == covered })
        assertEquals("Synthetic viewer text", fresh.input.load())
        current.closeRoute(here)
        assertEquals(0, current.saved().getBundle("visits")!!.size())
        assertTrue(root.walk().none { it.isFile })
    }

    @Test fun aLocalFailureCanRetryOfflineAndAnOlderSnapshotCannotMasqueradeAsCurrent() {
        val fail = AtomicBoolean(true)
        var revision by mutableLongStateOf(1)
        val w = Words(app.resources)
        ui.activityRule.scenario.onActivity { a ->
            a.setContent {
                StiklingTheme {
                    CompareScreen(CollectionView(MainSpaces.collection, revision), {}, {},
                        lookup = { error("Plain pasted fixture must not use the network") },
                        readMine = { s -> if (fail.getAndSet(false)) throw IOException("Synthetic read failure") else s.comparing() })
                }
            }
        }
        fun wait(label: String) = ui.waitUntil(30000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        fun tap(label: String) { wait(label); ui.onNode(hasText(label) and hasClickAction()).performScrollTo().performClick() }
        ui.waitUntil(30000) { ui.onAllNodes(hasSetTextAction() and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).performTextReplacement("Synthetic north shelf")
        tap(w.get("Compare.Go")); tap(w.get("Compare.PlainHave"))
        wait(w.get("Compare.Failed"))
        tap(app.getString(R.string.plants_retry))
        wait(w.get("Compare.NothingTitle"))
        ui.runOnIdle { fail.set(true); revision++ }
        wait(app.getString(R.string.collection_compare_old_results))
        ui.onNodeWithText(w.get("Compare.SendReply")).assertDoesNotExist()
        tap(w.get("Compare.Change"))
        wait("Synthetic north shelf")
    }
}
