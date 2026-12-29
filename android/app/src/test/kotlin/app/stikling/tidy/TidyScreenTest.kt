package app.stikling.tidy

import android.os.Looper
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.rooms.LinkButton
import app.stikling.core.sync.CollectionRole
import kotlin.time.Clock
import kotlinx.datetime.TimeZone
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.CollectionView
import app.stikling.Restart
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.tidy.*
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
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
class TidyScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    private val application get() = app.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    private val empty = TidyReport(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
    private val food = TidyChoice(TidyRemovalKind.Product, "abcdef00-1234-4567-89ab-000000000001", "Leaf food", "synthetic")
    private val snapshot = TidySnapshot(empty.copy(unusedProducts = listOf(TidyItem(food.item, food.label))),
        mapOf(food.removal to food), emptyMap())

    @After fun close() { application.sync.hidden(); runBlocking { application.records.close() } }

    private fun body(
        data: TidySnapshot, open: (String) -> Unit = {}, openRemoved: () -> Unit = {},
        remove: suspend (TidyChoice) -> TidyOutcome = { TidyOutcome.Removed },
    ) {
        app.activityRule.scenario.onActivity { activity -> activity.setContent {
            StiklingTheme { TidyBody(space.id, data, false, {}, {}, openRemoved, open, remove, { TidyOutcome.Dismissed }) }
        } }
    }

    private fun scroll(matcher: SemanticsMatcher) { app.onNode(hasScrollToNodeAction()).performScrollToNode(matcher) }
    private fun tap(text: String) {
        scroll(hasText(text))
        app.onNodeWithText(text).performClick()
    }
    private fun choose() {
        val label = hasContentDescription("Remove Leaf food")
        scroll(label); app.onNode(label).performClick()
    }
    /** Test the real standalone route; the concurrent More-menu work owns its Settings link. */
    private fun openTidy(): Restart {
        app.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            application.sync.state.value.active?.space == space
        }
        return Restart(app).also { restart -> restart.show {
            TidyScreen(CollectionView(space), onBack = {}) { shown, back ->
                // The separate approved restoration package owns the restore page, not this route.
                // Use the real local empty-state loader to check navigation and return without editing the host menu.
                assertEquals(space, shown.space)
                var page by remember { mutableStateOf<RemovedPage?>(null) }
                LaunchedEffect(shown) {
                    val store = application.records.open()
                    page = store.withPullLock {
                        RemovedPageLoader(store, application.media, shown.space).load(CollectionRole.Editor,
                            Clock.System.now(), TimeZone.UTC, RemovedPageLabels("plant", "cutting", "note", { it }))
                    }
                }
                LazyColumn(Modifier.fillMaxSize()) {
                    item { LinkButton(stringResource(R.string.tidy_up_title), back) }
                    if (page?.empty == true) item { Text(stringResource(R.string.recently_removed_removed_empty)) }
                }
            }
        } }
    }

    @Test fun backClosesTheTagQuestionWithoutRemovingItOrAskingToDiscardEdits() {
        val tag = TidyChoice(TidyRemovalKind.Tag, "Old", "Old", "synthetic")
        val calls = AtomicInteger()
        body(TidySnapshot(empty.copy(unusedTags = listOf(tag.item)), mapOf(tag.removal to tag), emptyMap()),
            remove = { calls.incrementAndGet(); TidyOutcome.Removed })
        val remove = hasContentDescription("Remove Old")
        for (systemBack in listOf(true, false)) {
            scroll(remove)
            app.onNode(remove).performClick()
            scroll(hasText("Yes, remove"))
            if (systemBack) app.runOnUiThread { app.activity.onBackPressedDispatcher.onBackPressed() }
            else tap("Settings")
            scroll(remove)
            app.onNode(remove).assertIsEnabled()
            app.onNodeWithText("Yes, remove").assertDoesNotExist()
            assertEquals(0, calls.get())
        }
    }

    @Test fun anEmptyReportStillLinksToTheListOfRemovedThings() {
        var opened = false
        body(TidySnapshot(empty, emptyMap(), emptyMap()), openRemoved = { opened = true })
        scroll(hasText("Nothing to tidy up."))
        tap("Recently removed")
        assertTrue(opened)
    }

    @Test fun aLongSectionShowsTwentyRowsUntilItIsExpanded() {
        var opened = ""
        val plants = List(21) { TidyItem("p$it", "Fern $it") }
        body(TidySnapshot(empty.copy(noGenus = plants), emptyMap(), emptyMap()), { opened = it })
        tap("Show all 21")
        tap("Fern 20")
        assertEquals("plant:p20", opened)
        tap("Show fewer")
        scroll(hasText("Show all 21"))
    }

    @Test fun aFailedRemovalKeepsTheSameConfirmationForRetry() {
        val calls = AtomicInteger()
        body(snapshot, remove = {
            assertEquals(food, it)
            if (calls.incrementAndGet() == 1) throw IOException("Synthetic failure")
            TidyOutcome.Removed
        })
        choose(); tap("Yes, remove")
        scroll(hasText("Couldn't save that. Try again."))
        tap("Yes, remove")
        scroll(hasText("Removed Leaf food."))
        assertEquals(2, calls.get())
    }

    @Test fun aDoubleTapWhileTheFirstRemovalIsRunningDoesNotSaveTwice() {
        val calls = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        body(snapshot, remove = { calls.incrementAndGet(); gate.await(); TidyOutcome.Removed })
        try {
            choose(); tap("Yes, remove")
            app.onNodeWithText("Yes, remove").assertIsNotEnabled().performTouchInput { click() }
            assertEquals(1, calls.get())
        } finally { gate.complete(Unit) }
        scroll(hasText("Removed Leaf food."))
    }

    @Test @Config(qualifiers = "da-rDK-w640dp-h320dp-land")
    fun theDanishConfirmationCanBeReadAndCancelledAtDoubleTextSize() {
        val calls = AtomicInteger()
        app.activityRule.scenario.onActivity { activity -> activity.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 2f)) {
                StiklingTheme { TidyBody(space.id, snapshot, false, {}, {}, {}, {},
                    { calls.incrementAndGet(); TidyOutcome.Removed }, { TidyOutcome.Dismissed }) }
            }
        } }
        val label = hasContentDescription(app.activity.getString(R.string.act_care_remove, food.label))
        scroll(label); app.onNode(label).performClick()
        val yes = app.activity.getString(R.string.tidy_up_confirm_yes)
        scroll(hasText(yes)); app.onNodeWithText(yes).assertIsDisplayed()
        tap(app.activity.getString(R.string.rooms_cancel)); assertEquals(0, calls.get())
    }

    @Test fun cancellingAfterTheFirstTapDoesNotRunARemoval() {
        val calls = AtomicInteger()
        body(snapshot, remove = { calls.incrementAndGet(); TidyOutcome.Removed })
        choose(); tap("Cancel")
        scroll(hasContentDescription("Remove Leaf food"))
        assertEquals(0, calls.get())
    }

    @Test fun returningFromRecentlyRemovedGoesBackToTheActualTidyPage() {
        openTidy()
        tap("Recently removed")
        // The real store reads on a background dispatcher after each route change.
        fun awaitEmptyPage(text: String) {
            app.waitUntil(10_000) { app.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
            scroll(hasText(text))
            app.onNodeWithText(text).assertIsDisplayed()
        }
        awaitEmptyPage("Nothing removed in the last 30 days.")
        app.runOnUiThread { app.activity.onBackPressedDispatcher.onBackPressed() }
        awaitEmptyPage("Nothing to tidy up.")
        app.onNodeWithText("Nothing removed in the last 30 days.").assertDoesNotExist()
    }

    @Test fun theRealTidyRouteRestoresAConfirmationWithoutSavingIt() {
        val p = RawRecord.read(space, "products", """{"id":"${food.item}","name":"Leaf food","createdAt":"2026-12-01T12:00:00Z","updatedAt":"2026-12-01T12:00:00Z"}""")
        runBlocking { application.records.open().saveLocal(listOf(p)) }
        application.collectionView.value = CollectionView(space, System.nanoTime())
        val restart = openTidy()
        app.waitUntil(10_000) { app.onAllNodesWithContentDescription("Remove Leaf food").fetchSemanticsNodes().isNotEmpty() }
        choose()
        restart.now()
        app.waitUntil(10_000) { app.onAllNodesWithText("Yes, remove").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(p, runBlocking { application.records.open().find(p.key) })
        tap("Yes, remove")
        app.waitUntil(10_000) { app.onAllNodesWithText("Removed Leaf food.").fetchSemanticsNodes().isNotEmpty() }
        assertNotNull(runBlocking { application.records.open().find(p.key) }!!.data["deletedAt"])
    }

    @Test fun confirmingAProductAfterACanWasMixedKeepsTheActualProduct() = checkLateCan(hasOldDeletion = false)

    @Test fun confirmingAnOldChoiceKeepsTheProductWhenSyncStillSeesTheCan() = checkLateCan(hasOldDeletion = true)

    private fun checkLateCan(hasOldDeletion: Boolean) {
        val product = RawRecord.read(space, "products", """{"id":"${food.item}","name":"Leaf food","notes":"Keep me"}""")
        val store = runBlocking { application.records.open() }
        runBlocking { store.saveLocal(listOf(product)) }
        application.collectionView.value = CollectionView(space, System.nanoTime())
        openTidy()
        app.waitUntil(10_000) { app.onAllNodesWithContentDescription("Remove Leaf food").fetchSemanticsNodes().isNotEmpty() }
        choose()
        val storedDeletion = if (hasOldDeletion) """"DeletedAt":"2026-12-28T11:00:00Z",""" else ""
        val can = RawRecord.read(space, "feedMixings", """{"id":"abcdef00-1234-4567-89ab-000000000033","litres":2,
            "updatedAt":"2026-12-29T10:00:00Z",${storedDeletion}"doses":[{"productId":"${food.item}","name":"Leaf food"}]}""")
        runBlocking { store.saveLocal(listOf(can)) }
        tap("Yes, remove")
        val kept = app.activity.getString(R.string.tidy_screen_no_longer_unused, food.label)
        app.waitUntil(10_000) { app.onAllNodesWithText(kept).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(product, runBlocking { store.find(product.key) })
        assertEquals(can, runBlocking { store.find(can.key) })
        app.waitUntil(10_000) { app.onAllNodesWithContentDescription("Remove Leaf food").fetchSemanticsNodes().isEmpty() }
        app.onNodeWithContentDescription("Remove Leaf food").assertDoesNotExist()
    }

}
