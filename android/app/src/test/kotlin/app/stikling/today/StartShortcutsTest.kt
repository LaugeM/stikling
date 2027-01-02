package app.stikling.today

import android.net.Uri
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.R
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.storage.RecordKey
import app.stikling.core.tour.ColeusFamily
import app.stikling.photos.TestPhotos
import app.stikling.reminders.reminderScope
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import java.io.ByteArrayInputStream
import kotlin.time.Clock
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Today offers the shortcut on the first; Plants reads the device's current month. */
internal val firstDay: Clock = object : Clock {
    override fun now() = TimeZone.currentSystemDefault().let { zone ->
        val day = Clock.System.now().toLocalDateTime(zone).date
        LocalDate(day.year, day.month, 1).atTime(12, 0).toInstant(zone, TransitionHandler.USE_OFFSET_BEFORE)
    }
}
internal class LocalStartApp : StiklingApplication() { override val todayClock: Clock get() = firstDay }
internal class CachedStartApp : CombinedTodayApp() { override val todayClock: Clock get() = firstDay }

/** The three shortcuts meet on the real main screen, with and without the signed-in refresh wrapper. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp", application = LocalStartApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StartShortcutsTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private fun word(id: Int) = app.getString(id)
    private fun tab(id: Int) = ui.onNode(hasText(word(id)) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
    private fun button(id: Int) = hasText(word(id)) and hasClickAction()
    private fun click(id: Int) {
        val target = if (id == R.string.tour_next) button(id) and hasAnyAncestor(
            SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, word(R.string.tour_region)),
        ) else button(id)
        ui.awaitNode(target)
        ui.onNode(target).performScrollTo().performClick()
    }
    private fun answerLeaveDialog(id: Int) {
        val target = button(id) and hasAnyAncestor(isDialog())
        ui.awaitNode(target)
        ui.onNode(target).performClick()
    }
    private fun back() = ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
    private fun step(n: Int) = ui.awaitNode(hasText(app.getString(R.string.tour_count, n, 5)))
    private fun reach(key: String) = ui.reachItem(key, 20_000)

    @After fun close() = runBlocking {
        if (app is CachedStartApp) {
            app.sync.hidden()
            app.account.signOut()
            withTimeout(10_000) { reminderScope.coroutineContext[Job]!!.children.toList().forEach { it.join() } }
        }
        app.records.close()
    }

    private fun monthAndPhotos(owner: ActiveRecords, withDraft: Boolean = false) {
        val now = firstDay.now()
        val month = now.toLocalDateTime(TimeZone.currentSystemDefault()).month.ordinal + 1
        runBlocking {
            val store = app.records.open()
            store.saveLocal(listOf(record("settings", """{"id":"$SETTINGS_ID","goodMonthsLine":true}""", owner.person)))
            store.saveLocal(listOf(
                record("plants", """{"id":"${id(901)}","nickname":"Month fern","goodMonths":{"Pruning":[$month]}}""", owner.space),
                record("plants", """{"id":"${id(902)}","nickname":"Window mint"}""", owner.space),
                record("timeline", """{"id":"${id(903)}","subjectType":"Plant","subjectId":"${id(901)}","kind":"Note","text":"New shoot","occurredAt":"$now"}""", owner.space),
            ))
        }
        app.collectionView.value = app.collectionView.value.let { it.copy(revision = it.revision + 1) }
        val uri = Uri.parse("content://gallery.test/month-fern")
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(TestPhotos.jpeg()) }
        runBlocking { app.photos.add(listOf(uri), null)!!.join() }

        // A still valid search that excludes the target must not survive the month shortcut.
        tab(R.string.plants).performClick()
        reach(id(902))
        val filter = hasSetTextAction() and hasText(word(R.string.plants_search))
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(filter)
        ui.onNode(filter).performTextReplacement("Window mint")
        reach(id(902))
        val index = SemanticsProperties.IndexForKey
        assertEquals(-1, ui.onNode(hasScrollToIndexAction()).fetchSemanticsNode().config[index](id(901)))
        fun coverDraftAndOpenToday() {
            ui.onNodeWithContentDescription(word(R.string.search_open)).performClick()
            ui.awaitNode(hasContentDescription(word(R.string.search_close)))
            tab(R.string.today).performClick()
        }
        val nickname = hasSetTextAction() and hasText(word(R.string.plant_form_nickname))
        if (withDraft) {
            ui.onNode(hasScrollToIndexAction()).performScrollToNode(button(R.string.plant_form_add))
            click(R.string.plant_form_add)
            ui.awaitNode(nickname)
            ui.onNode(nickname).performScrollTo().performTextReplacement("Keep until I leave")

            // A direct More result is a search visit, not a switch to More that abandons Plants.
            ui.onNodeWithContentDescription(word(R.string.search_open)).performClick()
            ui.awaitNode(hasContentDescription(word(R.string.search_close)))
            ui.awaitNode(hasSetTextAction())
            ui.onNode(hasSetTextAction()).performTextReplacement("løbet tør")
            val stock = button(R.string.supplies_stock_shopping_stock_link)
            ui.awaitNode(stock)
            ui.onNode(stock).performClick()
            ui.awaitNode(hasText(word(R.string.supplies_stock_stock_intro)))
            tab(R.string.plants).assertIsSelected()
            val backToSearch = button(R.string.search_back)
            ui.awaitNode(backToSearch)
            ui.onNode(backToSearch).performClick()
            ui.awaitNode(hasSetTextAction() and hasText("løbet tør"))
            ui.onNodeWithContentDescription(word(R.string.search_close)).performClick()
            ui.awaitNode(nickname)
            ui.onNode(nickname).assertTextContains("Keep until I leave")
            step(1)

            coverDraftAndOpenToday()
        } else tab(R.string.today).performClick()

        reach("waiting-photos")
        ui.onNode(button(R.string.today_sort)).performClick()
        ui.awaitNode(hasText(word(R.string.photos_title)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        back()
        reach("lately:${id(903)}")
        ui.onNode(hasContentDescription("New shoot", substring = true)).performClick()
        ui.awaitNode(hasContentDescription(word(R.string.plant_form_edit)))
        back()
        reach("goodMonths:head")
        val label = app.getString(R.string.today_good_month_for_kind, word(R.string.today_good_month_pruning).lowercase(),
            app.resources.getQuantityString(R.plurals.today_plants, 1, 1))
        val monthAction = hasText(label) and hasClickAction()
        ui.onNode(monthAction).performClick()
        if (withDraft) {
            answerLeaveDialog(R.string.plant_form_leave_no)
            tab(R.string.plants).performClick()
            ui.awaitNode(nickname)
            ui.onNode(nickname).assertTextContains("Keep until I leave")
            coverDraftAndOpenToday()
            reach("goodMonths:head")
            ui.onNode(monthAction).performClick()
            answerLeaveDialog(R.string.plant_form_leave_yes)
            assertFalse(runBlocking { app.records.open().list(owner.space, "plants").any { "Keep until I leave" in it.json } })
        }
        reach(id(901))
        val shown = ui.onNode(hasScrollToIndexAction()).fetchSemanticsNode().config[index]
        assertEquals(-1, shown(id(902)))
        tab(R.string.plants).assertIsSelected()
    }

    @Test fun signedOutMonthPhotosAndTourNextRespectThePlantDraft() {
        click(R.string.tour_show)
        step(1)
        val owner = checkNotNull(app.sync.state.value.active)
        monthAndPhotos(owner, withDraft = true)
        back()
        step(1)
        click(R.string.tour_next)
        step(2)
        val mother = RecordKey(owner.space, "plants", ColeusFamily.mother)
        val before = runBlocking { checkNotNull(app.records.open().find(mother)).json }
        val edit = hasContentDescription(word(R.string.plant_form_edit))
        ui.awaitNode(edit)
        ui.onNode(edit).performClick()
        val name = hasSetTextAction() and hasText(word(R.string.plant_form_nickname))
        ui.awaitNode(name)
        ui.onNode(name).performScrollTo().performTextReplacement("Not saved")
        click(R.string.tour_next)
        answerLeaveDialog(R.string.plant_form_leave_no)
        step(2)
        ui.onNode(name).assertTextContains("Not saved")
        click(R.string.tour_next)
        answerLeaveDialog(R.string.plant_form_leave_yes)
        step(3)
        ui.awaitNode(hasText(word(R.string.tour_current_cutting_nickname)))
        assertEquals(before, runBlocking { app.records.open().find(mother)?.json })
    }

    @Test @Config(application = CachedStartApp::class, qualifiers = "da-rDK-w412dp-h907dp")
    fun cachedEditorMonthAndPhotosReturnToThisCollectionOnly() {
        val cached = app as CachedStartApp
        ui.awaitUiSignal("First cached collection", 20_000) { app.sync.state.value.active?.collectionId == cached.first }
        val owner = checkNotNull(app.sync.state.value.active)
        ui.openSettings(word(R.string.more), word(R.string.settings))
        click(R.string.tour_show)
        step(1)
        monthAndPhotos(owner)
        ui.activityRule.scenario.onActivity { cached.sync.choose(owner, cached.other) }
        ui.awaitUiSignal("Other cached collection", 20_000) { app.sync.state.value.active?.collectionId == cached.other }
        reach(id(1))
        ui.onNodeWithText("Different fern").assertExists()
        ui.onNodeWithText("Month fern").assertDoesNotExist()
        ui.onNodeWithText(word(R.string.tour_skip)).assertDoesNotExist()
        val other = checkNotNull(cached.sync.state.value.active).space
        assertNull(runBlocking { cached.records.open().find(RecordKey(other, "plants", ColeusFamily.mother)) })
    }
}
