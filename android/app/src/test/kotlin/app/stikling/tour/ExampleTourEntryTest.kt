package app.stikling.tour

import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.R
import app.stikling.account.Login
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.PhotoRules
import app.stikling.core.sync.PhotoSize
import app.stikling.core.tour.ColeusFamily
import app.stikling.core.tour.TourClockException
import app.stikling.core.tour.TourRoute
import app.stikling.today.TodayUi
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Drive the real Today, plant and cutting profiles, Water plants, Backup and Settings. No accounts or external actions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExampleTourEntryTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private fun word(id: Int) = ui.activity.getString(id)
    private fun visible(text: String) = ui.waitUntil(20_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun click(id: Int, onCard: Boolean = false) {
        val text = word(id)
        visible(text)
        var button = hasText(text) and hasClickAction()
        if (onCard) button = button and hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, word(R.string.tour_region)))
        ui.onNode(button).performScrollTo().performClick()
    }
    private fun wraps(id: Int) {
        val layout = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(word(id), useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
        val text = layout.single()
        assertFalse(text.didOverflowHeight)
        assertTrue(text.lineCount > 0)
        for (i in 0 until text.lineCount) {
            assertFalse(text.isLineEllipsized(i))
            assertTrue(text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
        }
    }
    private fun count(n: Int, total: Int = 5) = visible(ui.activity.getString(R.string.tour_count, n, total))
    private fun restartTour(total: Int = 5) {
        ui.openSettings(word(R.string.more), word(R.string.settings))
        visible(word(R.string.tour_detail))
        ui.onNodeWithText(word(R.string.tour_collection_notice)).assertDoesNotExist()
        click(R.string.tour_show)
        count(1, total)
    }
    private fun snapshot() = runBlocking {
        val store = app.records.open()
        listOf("plants", "propagations", "timeline", "photos").flatMap { store.list(MainSpaces.collection, it) }
    }
    @After fun close() = runBlocking { app.records.close() }

    @Test fun skipKeepsRealExampleAndSettingsReplaysFiveStopsWithoutReplacingMine() {
        visible(word(R.string.tour_show))
        ui.onNodeWithText(word(R.string.tour_collection_notice)).assertDoesNotExist()
        click(R.string.tour_show)
        count(1)
        click(R.string.tour_skip, true)
        val rows = snapshot()
        assertEquals(22, rows.size)
        runBlocking {
            for (shot in ColeusFamily.photos) for (size in PhotoSize.entries) {
                assertTrue(PhotoRules.reads(checkNotNull(app.media.photo(MainSpaces.collection, shot.id, size))))
            }
            val own = RawRecord.read(MainSpaces.collection, "plants",
                """{"id":"7bacb214-1749-4cec-9f4d-6a50ce08c385","nickname":"Pilea T","futureKey":true}""")
            val derived = RawRecord.read(MainSpaces.collection, "plants",
                """{"id":"a6908bcd-b4f8-441d-a57b-f80a5438c94b","nickname":"Pilea U","parentPlantId":"${ColeusFamily.mother}","fromPropagationId":"${ColeusFamily.current}"}""")
            app.records.open().saveLocal(listOf(own, derived))
            app.sync.localWrite(ActiveRecords())
        }
        val before = snapshot()
        restartTour()
        click(R.string.tour_next, true); count(2); visible(word(R.string.tour_mother_nickname))
        click(R.string.tour_next, true); count(3); visible(word(R.string.tour_current_cutting_nickname))
        ui.activityRule.scenario.recreate()
        count(3)
        click(R.string.back, true); count(2)
        click(R.string.tour_next, true); click(R.string.tour_next, true); count(4); visible(word(R.string.wp_water_title))
        click(R.string.tour_next, true); count(5); visible(word(R.string.backup_spreadsheets))
        click(R.string.tour_next, true); visible(word(R.string.tour_keep))
        click(R.string.tour_done, true)
        ui.onNodeWithText(word(R.string.tour_keep)).assertDoesNotExist()
        assertEquals(before, snapshot())
    }

    @Test fun todayAsksBeforeRemovingAndShowMeAroundAddsTheExampleAgain() {
        click(R.string.tour_show)
        count(1)
        click(R.string.tour_skip, true)
        click(R.string.tour_remove)
        visible(word(R.string.tour_remove_confirm))
        ui.onNodeWithText(word(R.string.cancel)).performClick()
        assertTrue(snapshot().all { it.isLiveForLinks() })
        click(R.string.tour_remove)
        visible(word(R.string.tour_remove_confirm))
        ui.onNode(hasText(word(R.string.tour_remove)) and hasAnyAncestor(isDialog())).performClick()
        visible(word(R.string.tour_show))
        assertTrue(snapshot().all { it.isDeleted() })
        click(R.string.tour_show)
        count(1)
        assertEquals(22, snapshot().count { it.isLiveForLinks() })
        repeat(5) { click(R.string.tour_next, true) }
        click(R.string.tour_remove_it, true)
        visible(word(R.string.tour_remove_confirm))
        ui.onNode(hasText(word(R.string.tour_remove)) and hasAnyAncestor(isDialog())).performClick()
        visible(word(R.string.tour_show))
        assertTrue(snapshot().all { it.isDeleted() })
    }

    @Test fun aSlowClockExplainsWhyBothActionsStopped() {
        Restart(ui).show {
            StiklingTheme {
                val owner = ActiveRecords()
                val tour = rememberTour(owner, true) { throw TourClockException() }
                val ask = rememberExampleRemoval(owner, { throw TourClockException() }) {}
                androidx.compose.foundation.layout.Column {
                    StartTour(tour, { tour.load!! {} })
                    androidx.compose.material3.Button(onClick = checkNotNull(ask)) {
                        androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(R.string.tour_remove_it))
                    }
                }
            }
        }
        ui.onNodeWithText(word(R.string.tour_show)).performClick()
        visible(word(R.string.tour_clock))
        ui.onNodeWithText(word(R.string.tour_remove_it)).performClick()
        ui.onNodeWithText(word(R.string.tour_remove)).performClick()
        ui.onNode(hasText(word(R.string.tour_clock)) and hasAnyAncestor(isDialog())).assertExists()
    }

    @Test fun failedRemovalCanBeRetriedAndChangingAccessClosesTheQuestion() {
        val active = mutableStateOf(ActiveRecords())
        var tries = 0
        Restart(ui).show {
            StiklingTheme {
                val ask = rememberExampleRemoval(active.value, { if (++tries == 1) error("Write failed") }) {}
                if (ask != null) androidx.compose.material3.Button(onClick = ask) {
                    androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(R.string.tour_remove_it))
                }
            }
        }
        ui.onNodeWithText(word(R.string.tour_remove_it)).performClick()
        ui.onNodeWithText(word(R.string.tour_remove)).performClick()
        visible(word(R.string.tour_remove_failed))
        ui.onNodeWithText(word(R.string.tour_remove)).performClick()
        ui.onNodeWithText(word(R.string.tour_remove_confirm)).assertDoesNotExist()
        assertEquals(2, tries)
        ui.onNodeWithText(word(R.string.tour_remove_it)).performClick()
        visible(word(R.string.tour_remove_confirm))
        ui.runOnIdle { active.value = ActiveRecords(login = Login("Synthetic"), role = CollectionRole.Helper) }
        ui.onNodeWithText(word(R.string.tour_remove_confirm)).assertDoesNotExist()
        ui.onNodeWithText(word(R.string.tour_remove_it)).assertDoesNotExist()
    }

    @Test fun replaySkipsTheDeletedCuttingInBothDirectionsAfterRecreation() {
        click(R.string.tour_show)
        count(1)
        click(R.string.tour_skip, true)
        val cutting = snapshot().single { it.key.id == ColeusFamily.current }
        val removed = cutting.editToSave(listOf(JsonEdit.Set(listOf(JsonStep.Field("deletedAt")),
            kotlinx.serialization.json.JsonPrimitive("2026-03-30T12:00:00Z"))))
        runBlocking {
            app.records.open().saveLocal(listOf(removed))
            app.sync.localWrite(ActiveRecords())
        }
        val before = snapshot()
        restartTour(4)
        click(R.string.tour_next, true); count(2, 4); visible(word(R.string.tour_mother_nickname))
        click(R.string.tour_next, true); count(3, 4); visible(word(R.string.wp_water_title))
        ui.activityRule.scenario.recreate()
        count(3, 4)
        click(R.string.back, true); count(2, 4); visible(word(R.string.tour_mother_nickname))
        click(R.string.tour_skip, true)
        assertEquals(before, snapshot())
    }

    @Test @Config(qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2f)
    fun danishAtTwiceTheTypeSizeStillHasSkipAndTheExampleKeepsItsDanishNames() {
        click(R.string.tour_show)
        count(1)
        click(R.string.tour_next, true)
        count(2)
        wraps(R.string.tour_plant_text)
        wraps(R.string.tour_skip)
        click(R.string.tour_skip, true)
        assertTrue(snapshot().single { it.key.id == ColeusFamily.mother }.json.contains(word(R.string.tour_mother_nickname)))
        restartTour()
        click(R.string.tour_skip, true)
    }

    private fun showEditor(restart: Restart, onLoad: () -> Unit): androidx.compose.runtime.MutableState<ActiveRecords> {
        val login = Login("Synthetic")
        val owner = mutableStateOf(ActiveRecords(login, "b313600d-a484-4c36-a372-eed31438eba7",
            "655408e3-68e9-4d34-aeb6-62cc4fccd777", CollectionRole.Editor))
        restart.show {
            val active = owner.value
            StiklingTheme {
                StiklingApp(app.account, TodayUi.FirstRun("Test"), SyncStatus(signedIn = true, localLoaded = true, active = active),
                    {}, CollectionView(active.space), { _, _ -> }, {}, false, false, {}, loadTourExample = { onLoad(); OpenedTour(TourRoute.Full) })
            }
        }
        return owner
    }

    @Test @Config(qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2f)
    fun editorCanReadTheNoticeAndStartFromTodayAtTwiceTheTypeSize() {
        var loads = 0
        showEditor(Restart(ui)) { loads++ }
        visible(word(R.string.tour_collection_notice))
        wraps(R.string.tour_collection_notice)
        assertEquals(0, loads)
        click(R.string.tour_show)
        count(1)
        assertEquals(1, loads)
    }

    @Test fun rolesAndChangingCollectionGuardBothEntrancesAndAColdRestoredStep() {
        var loads = 0
        val restart = Restart(ui)
        val owner = showEditor(restart) { loads++ }
        visible(word(R.string.tour_collection_notice))
        assertEquals(0, loads)
        ui.openSettings(word(R.string.more), word(R.string.settings))
        visible(word(R.string.tour_collection_notice))
        assertEquals(0, loads)
        click(R.string.tour_show)
        count(1)
        restart.now()
        count(1)
        assertEquals(1, loads)
        ui.runOnIdle { owner.value = owner.value.copy(collectionId = "c05ceac6-64fb-402a-a4a6-540244b04c95") }
        ui.onNodeWithText(word(R.string.tour_skip)).assertDoesNotExist()
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            ui.runOnIdle { owner.value = owner.value.copy(role = role) }
            ui.onNodeWithText(word(R.string.tour_show)).assertDoesNotExist()
            ui.onNodeWithText(word(R.string.tour_collection_notice)).assertDoesNotExist()
            ui.openSettings(word(R.string.more), word(R.string.settings))
            ui.onNodeWithText(word(R.string.tour_show)).assertDoesNotExist()
            ui.onNodeWithText(word(R.string.tour_collection_notice)).assertDoesNotExist()
            // The navigation item, not the heading of the Today page.
            ui.onNode(hasText(word(R.string.today)) and hasClickAction()).performClick()
        }
        assertEquals(1, loads)
    }
}
