package app.stikling.removed

import androidx.activity.compose.setContent
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.sync.CollectionRole
import app.stikling.core.tidy.*
import kotlin.time.Instant
import kotlin.time.Clock
import app.stikling.CollectionView
import app.stikling.StiklingApplication
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import kotlinx.coroutines.runBlocking
import org.robolectric.RuntimeEnvironment
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RemovedScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val row = RemovedPageRow(RemovedItem(RemovedKind.Plant, "abc", Instant.parse("2026-01-15T10:00:00Z"),
        "Fern", null, null, null), "Fern", null, 1)
    private val empty = RemovedPage(emptyList(), 0)
    private val full = RemovedPage(listOf(RemovedSection(RemovedKind.Plant, listOf(row))), 2)

    private fun show(content: @Composable () -> Unit) {
        ui.activityRule.scenario.onActivity { it.setContent { StiklingTheme { content() } } }
    }

    @Test fun moreReopensRecentlyRemovedAfterRotation() {
        ui.onNodeWithText("More").performClick()
        ui.onNodeWithText("Recently removed").performScrollTo().performClick()
        fun waitForEmptyPage() = ui.waitUntil(10_000) {
            ui.onAllNodesWithText("Nothing removed in the last 30 days.").fetchSemanticsNodes().isNotEmpty()
        }
        waitForEmptyPage()
        ui.activityRule.scenario.recreate()
        waitForEmptyPage()
        ui.onNode(hasText("More") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
        ui.onNodeWithText("Recently removed").assertExists()
    }

    @Test fun aBusyPhotoQueueLeavesBackAndRetryAvailable() {
        show { RemovedContent(true, full, false, RemovedNotice.PhotoBusy, false, {}, {}, {}, {}) }
        ui.onNodeWithText("The photo is still removed.", substring = true).assertExists()
        ui.onNodeWithText("More").assertIsEnabled()
        ui.onNodeWithContentDescription("Put back Fern").assertIsEnabled()
    }

    @Test fun listShowsAgeCountAndTheDeviceNote() {
        show { RemovedContent(true, full, false, null, false, {}, {}, {}, {}) }
        ui.onNodeWithText("Plants (1)").assertExists()
        ui.onNodeWithText("Fern").assertExists()
        ui.onNodeWithText("Removed yesterday").assertExists()
        ui.onNodeWithContentDescription("Put back Fern").assertIsEnabled()
        ui.onNodeWithText("2 things removed on another device can only be put back on that device.").assertExists()
    }

    @Test fun oneTapFailureRetryAndOpenOnlyAfterSuccess() {
        var count = 0
        var opened = ""
        show {
            var notice by remember { mutableStateOf<RemovedNotice?>(null) }
            var restored by remember { mutableStateOf(false) }
            RemovedContent(true, if (restored) empty else full, false, notice, false, {}, {}, {
                count++
                if (count == 1) notice = RemovedNotice.Failed
                else { restored = true; notice = RemovedNotice.Done(it) }
            }, { opened = it.openLink })
        }
        ui.onNodeWithContentDescription("Put back Fern").performClick()
        ui.onNodeWithText("Something went wrong. Try again.", substring = true).assertExists()
        ui.onNodeWithText("Open").assertDoesNotExist()
        ui.onNodeWithContentDescription("Put back Fern").performClick()
        ui.onNodeWithText("Nothing removed in the last 30 days.").assertExists()
        ui.onNodeWithText("Fern is back.").assertExists()
        ui.onNodeWithText("Open").performClick()
        assertEquals(2, count); assertEquals("plants/abc", opened)
    }

    @Test fun aSeenNoticeLeavesTheListWhereItWasWhenThePageComesBack() {
        val many = RemovedPage(listOf(RemovedSection(RemovedKind.Plant, (1..40).map {
            row.copy(item = row.item.copy(id = "plant$it"), title = "Fern $it")
        })), 0)
        val list = LazyListState()
        var notice by mutableStateOf<RemovedNotice?>(null)
        var covered by mutableStateOf(false)
        show {
            val pages = rememberSaveableStateHolder()
            if (!covered) pages.SaveableStateProvider("removed") {
                RemovedContent(true, many, false, notice, false, {}, {}, {}, {}, list = list)
            }
        }
        fun scrollFar() {
            ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Fern 30"))
            ui.waitForIdle()
            assertTrue(list.firstVisibleItemIndex > 10)
        }
        scrollFar()
        ui.runOnIdle { notice = RemovedNotice.Failed }
        ui.waitForIdle()
        assertEquals(0, list.firstVisibleItemIndex)

        scrollFar()
        val place = list.firstVisibleItemIndex
        ui.runOnIdle { covered = true }
        ui.waitForIdle()
        ui.runOnIdle { covered = false }
        ui.waitForIdle()
        assertEquals(place, list.firstVisibleItemIndex)

        // The next result is brought into view again
        ui.runOnIdle { notice = RemovedNotice.Done(row) }
        ui.waitForIdle()
        assertEquals(0, list.firstVisibleItemIndex)
    }

    @Test fun helpersAndViewersNeverSeeTheCachedPage() {
        val role = mutableStateOf(CollectionRole.Helper)
        show { RemovedContent(ActiveRecords(Login("synthetic"), role = role.value).canEdit, full, true,
            RemovedNotice.Done(row), false, {}, {}, {}, {}) }
        for (r in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            ui.runOnIdle { role.value = r }
            ui.onNodeWithText("Fern").assertDoesNotExist()
            ui.onNodeWithText("Open").assertDoesNotExist()
            ui.onNodeWithText("More").assertIsDisplayed()
        }
    }

    @Test fun loadFailureCanRetryWithoutAnEditableDraft() {
        var retried = 0
        show { var error by remember { mutableStateOf(true) }
            RemovedContent(true, if (error) null else empty, error, null, false, {}, { retried++; error = false }, {}, {}) }
        ui.onNodeWithText("Try again").performClick()
        ui.onNodeWithText("Nothing removed in the last 30 days.").assertExists()
        assertEquals(1, retried)
    }

    @Test fun hiddenOwnerIsNamedBeforePuttingBackItsNote() {
        val app = ui.activity.application as StiklingApplication
        val now = Clock.System.now().toString()
        val ownerId = "abcdef00-1234-4567-89ab-000000000033"
        val owner = RawRecord.read(MainSpaces.collection, "plants",
            """{"id":"$ownerId","nickname":"Hidden fern","updatedAt":"$now","deletedAt":"$now","DeletedAt":null}""")
        val note = RawRecord.read(MainSpaces.collection, "timeline",
            """{"id":"abcdef00-1234-4567-89ab-000000000034","subjectType":"Plant","subjectId":"$ownerId","kind":"Note","text":"First frond","updatedAt":"$now","deletedAt":"$now"}""")
        runBlocking { app.records.open().saveLocal(listOf(owner, note)) }
        ui.waitUntil(10_000) { app.sync.state.value.active != null }
        show { RemovedScreen(CollectionView(MainSpaces.collection)) {} }
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Hidden fern").fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasScrollAction()).performScrollToNode(hasText("Also puts back Hidden fern"))
        ui.onNodeWithText("Also puts back Hidden fern").assertIsDisplayed()
        runBlocking { assertEquals(owner, app.records.open().find(owner.key)) }
        ui.onNodeWithContentDescription("Put back First frond. Also puts back Hidden fern").performScrollTo().performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithText("The note on Hidden fern is back.").fetchSemanticsNodes().isNotEmpty() }
        runBlocking {
            val store = app.records.open()
            assertEquals(kotlinx.serialization.json.JsonNull, store.find(owner.key)!!.data["deletedAt"])
            assertEquals(kotlinx.serialization.json.JsonNull, store.find(owner.key)!!.data["DeletedAt"])
            assertEquals(kotlinx.serialization.json.JsonNull, store.find(note.key)!!.data["deletedAt"])
            app.records.close()
        }
    }

    @Test fun restoredRowStaysGoneWhenActivityIsRecreated() {
        val app = ui.activity.application as StiklingApplication
        val now = Clock.System.now().toString()
        val p = RawRecord.read(MainSpaces.collection, "plants",
            """{"id":"abcdef00-1234-4567-89ab-000000000022","nickname":"Rotation fern","updatedAt":"$now","deletedAt":"$now"}""")
        runBlocking { app.records.open().saveLocal(listOf(p)) }
        ui.waitUntil(10_000) { app.sync.state.value.active != null }
        fun draw() = show { RemovedScreen(CollectionView(MainSpaces.collection)) {} }
        draw()
        ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription("Put back Rotation fern").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("Put back Rotation fern").performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Rotation fern is back.").fetchSemanticsNodes().isNotEmpty() }
        ui.activityRule.scenario.recreate()
        draw()
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Nothing removed in the last 30 days.").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("Put back Rotation fern").assertDoesNotExist()
        runBlocking { app.records.close() }
    }

    @Test fun restoreRemainsReachableInLandscapeAtDoubleTextSize() {
        RuntimeEnvironment.setQualifiers("+w907dp-h412dp-land")
        RuntimeEnvironment.setFontScale(2f)
        try {
            show { RemovedContent(true, full, false, null, false, {}, {}, {}, {}) }
            ui.onNode(hasScrollAction()).performScrollToNode(hasContentDescription("Put back Fern"))
            ui.onNodeWithContentDescription("Put back Fern").assertHeightIsAtLeast(48.dp).assertIsDisplayed()
        } finally { RuntimeEnvironment.setFontScale(1f) }
    }

    @Test fun savedPhotoWithPendingUploadIsShownAsSavedButAnEarlierFailureIsNot() {
        val notice = mutableStateOf<RemovedNotice>(RemovedNotice.Done(row, mediaPending = true))
        show { RemovedContent(true, empty, false, notice.value, false, {}, {}, {}, {}) }
        ui.onNodeWithText("Fern is back.").assertExists()
        ui.onNodeWithText("Reopen Stikling to finish preparing the photo upload.").assertExists()
        ui.onNodeWithText("Open").assertExists()
        ui.onNodeWithText("Try again", substring = true).assertDoesNotExist()
        ui.runOnIdle { notice.value = RemovedNotice.EarlierUnfinished }
        ui.onNodeWithText("An earlier restore still has photos or files to save.", substring = true).assertExists()
        ui.onNodeWithText("Nothing was put back this time.", substring = true).assertExists()
        ui.onNodeWithText("Open").assertDoesNotExist()
        ui.onNodeWithText("Fern is back.").assertDoesNotExist()
    }

    @Test fun savingDisablesBackAndRepeatedClicks() {
        show { RemovedContent(true, full, false, null, true, {}, {}, { fail("unexpected restore") }, {}) }
        ui.onNodeWithContentDescription("Put back Fern").assertIsNotEnabled()
        ui.onNodeWithText("More").assertIsNotEnabled()
    }
}
