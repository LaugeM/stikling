package app.stikling.today

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.work.testing.WorkManagerTestInitHelper
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.account.AccountSession
import app.stikling.account.FakeAuthServer
import app.stikling.account.FakeTokenStore
import app.stikling.account.StoredAccount
import app.stikling.collectionSpace
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.*
import app.stikling.core.today.PutOffs
import app.stikling.pressBackInSheet
import app.stikling.photos.TestPhotos
import app.stikling.reminders.reminderScope
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** One phone, two synthetic cached collections, an expired sign-in and no server. */
internal open class CombinedTodayApp(
    val memberRole: CollectionRole = CollectionRole.Editor,
    val owns: Boolean = false,
    val easy: Boolean = false,
) : StiklingApplication() {
    val first = id(80)
    val other = id(81)
    val person = RecordSpace(RecordOwner.Person, id(82))
    val space = collectionSpace(person.id, first)
    override val todayClock = object : Clock { override fun now() = Instant.parse("2027-01-03T12:00:00Z") }
    override val account = AccountSession(
        FakeTokenStore(StoredAccount("access", 0, "refresh", null, null, person.id, first)),
        FakeAuthServer().apply { onRefresh = { throw IOException() } },
    )

    override fun onCreate() {
        WorkManagerTestInitHelper.initializeTestWorkManager(this)
        runBlocking {
            val store = records.open()
            store.saveDirectory(CollectionDirectory(person.id, listOf(Membership(first, "North", memberRole, isOwner = owns),
                Membership(other, "South", CollectionRole.Viewer))))
            store.saveSyncState(person, SyncState(2, ""))
            val easyDay = if (easy) ",\"easyDay\":\"2027-01-03\"" else ""
            val rows = mutableListOf(record("settings",
                """{"id":"$SETTINGS_ID","wateringReminder":true,"photoReminder":true,"dailyRound":true$easyDay}""", person))
            fun add(kind: String, raw: String) { rows += record(kind, raw, space) }
            add("places", """{"id":"${id(10)}","name":"Window"}""")
            add("places", """{"id":"${id(11)}","name":"Small room"}""")
            add("plants", """{"id":"${id(6)}","nickname":"Room plant","placeId":"${id(11)}"}""")
            add("plants", """{"id":"${id(1)}","nickname":"Fern","placeId":"${id(10)}","acquiredOn":"2024-12-29"}""")
            add("plants", """{"id":"${id(2)}","nickname":"Hoya","genus":"Hoya","acquiredOn":"2026-03-08","outerPotId":"${id(19)}"}""")
            val otherSpace = collectionSpace(person.id, other)
            rows += record("plants", """{"id":"${id(2)}","nickname":"Other Hoya","genus":"Hoya"}""", otherSpace)
            for (where in listOf(space, otherSpace)) {
                rows += record("floweringMarks", """{"id":"${id(70)}","plantId":"${id(2)}","stage":"Buds","on":"2026-12-30"}""", where)
                rows += record("pollen", """{"id":"${id(71)}","fromName":"Donor","genus":"Hoya","collectedOn":"2026-12-28"}""", where)
            }
            add("careLogs", """{"id":"${id(20)}","plantId":"${id(2)}","kind":"Watered","occurredOn":"2027-01-03","createdAt":"2027-01-03T06:00:00Z"}""")
            val day = LocalDate(2027, 1, 3)
            for (week in 0..8) add("careLogs",
                """{"id":"${id(30 + week)}","plantId":"${id(1)}","kind":"Watered","occurredOn":"${day.minus(20 + week * 7, DateTimeUnit.DAY)}"}""")
            add("propagations", """{"id":"${id(3)}","nickname":"Glass","medium":"Water","waterChangeDays":3,"startedOn":"2026-12-08"}""")
            add("timeline", """{"id":"${id(4)}","subjectType":"Plant","subjectId":"${id(1)}","kind":"Note","text":"Repot.","occurredAt":"2026-01-03T12:00:00Z","comesBackOn":"2027-01-03","createdBy":"${person.id}"}""")
            // The memory is the SECOND and last picture, not the editor's usual oldest and newest.
            for ((i, d) in listOf("2025-11-11", "2026-01-03", "2026-12-10").withIndex()) {
                val photo = id(50 + i)
                add("photos", """{"id":"$photo","subjectType":"Plant","subjectId":"${id(1)}","takenAt":"${d}T12:00:00Z"}""")
                media.putFetchedPhoto(space, photo, PhotoSize.Full, TestPhotos.jpeg())
            }
            rows += record("plants", """{"id":"${id(1)}","nickname":"Different fern"}""", collectionSpace(person.id, other))
            for (one in rows.groupBy { it.key.space }.values) store.saveFromServer(one.map { ServerCopy(it, null) })
        }
        super.onCreate()
    }
}
internal class TodayOwner : CombinedTodayApp(owns = true)
internal class TodayHelper : CombinedTodayApp(CollectionRole.Helper)
internal class TodayViewer : CombinedTodayApp(CollectionRole.Viewer)
internal class TodayEasy : CombinedTodayApp(easy = true)

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w360dp-h800dp", application = CombinedTodayApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CombinedTodayEntryTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as CombinedTodayApp
    private val list get() = ui.onNode(hasScrollToIndexAction())
    private fun text(id: Int) = app.getString(id)

    @After fun close() = runBlocking {
        app.sync.hidden()
        app.account.signOut()
        withTimeout(10_000) { reminderScope.coroutineContext[Job]!!.children.toList().forEach { it.join() } }
        app.records.close()
    }

    private fun reach(key: String) {
        ui.waitUntil("Today displays $key", 20_000) { runCatching { list.performScrollToKey(key) }.isSuccess }
    }
    private fun index(key: String) = list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey](key)
    private fun assertRolePage() {
        // The last section, so the page is whole also right after an easy day is opened up.
        reach("year")
        reach("changeWater:${id(3)}")
        val who = checkNotNull(app.sync.state.value.active)
        assertEquals(app.memberRole, who.role)
        assertEquals(app.owns, app.sync.state.value.memberships.single { it.id == app.first }.isOwner)
        // A loose photo is device-local. Only someone who can log gets Today's sorting shortcut.
        val uri = Uri.parse("content://gallery.test/today")
        shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(TestPhotos.jpeg()) }
        runBlocking { app.photos.add(listOf(uri), null)!!.join() }
        ui.waitForIdle()
        if (who.canLog) reach("waiting-photos")
        assertEquals(who.canLog, index("waiting-photos") >= 0)
        reach("changeWater:${id(3)}")
        val label = "Glass: " + text(R.string.td_button_today_water_changed)
        ui.onAllNodesWithContentDescription(label).assertCountEquals(if (who.canLog) 1 else 0)
        val order = listOf("outerPot:head", "water:head", "changeWater:head", "photoRound:start",
            "worthALook:head", "memory", "anniversaries", "coming-back:head", "year").map(::index)
        assertTrue("Today section order: $order", order.all { it >= 0 } && order.zipWithNext().all { (a, b) -> a < b })
        assertEquals(who.canLog, index("round:head") >= 0)
        reach("water:head")
        ui.onAllNodesWithText(text(R.string.round_start)).assertCountEquals(if (who.canLog) 1 else 0)
        reach("outerPot:${id(2)}")
        ui.onAllNodesWithContentDescription("Hoya: " + text(R.string.td_button_today_emptied)).assertCountEquals(if (who.canEdit) 1 else 0)
        reach("flowers:${id(2)}")
        ui.onAllNodesWithContentDescription("Hoya: " + text(R.string.td_button_today_row_put_off)).assertCountEquals(if (who.canEdit) 1 else 0)
        ui.onAllNodesWithText(text(R.string.td_button_skip_flowering)).assertCountEquals(0)
        reach("anniversaries")
        ui.onAllNodesWithText(text(R.string.memory_dismiss)).assertCountEquals(if (who.canEdit) 1 else 0)
        reach("year")
        ui.onAllNodesWithText(text(R.string.memory_see)).assertCountEquals(1)
        ui.onAllNodesWithText(text(R.string.memory_so_far)).assertCountEquals(0)

        // Reading the local card doesn't need edit or log access.
        openMemory()
        ui.onNodeWithText(text(R.string.share_card_make)).assertIsEnabled()
        ui.pressBackInSheet()
        ui.onNodeWithText(text(R.string.memory_before_after)).assertIsDisplayed()
    }

    @Test @Config(application = TodayOwner::class)
    fun ownerOnAFullDay() = assertRolePage()

    @Test @Config(qualifiers = "da-rDK-w360dp-h800dp", fontScale = 2.0f)
    fun editorOnAFullDayInDanishAtDoubleSize() = assertRolePage()

    @Test @Config(application = TodayViewer::class, fontScale = 2.0f)
    fun viewerOnAFullDayAtDoubleSize() = assertRolePage()

    @Test @Config(application = TodayHelper::class)
    fun helperCanGoFromTheMergedPageToAnActualCardWithoutGettingAnEditorsButtons() {
        assertRolePage()
        reach("water:head")
        ui.onNodeWithText(text(R.string.round_start)).performClick()
        fun choose(res: Int) {
            val value = text(res)
            val water = ui.onNodeWithTag("water-list")
            ui.waitUntil(20_000) { runCatching { water.performScrollToNode(hasText(value)) }.isSuccess }
            ui.onNodeWithText(value).performClick()
        }
        choose(R.string.wp_round_a_room)
        ui.onNodeWithTag("water-list").performScrollToNode(hasText("Small room"))
        ui.onNodeWithText("Small room").performClick()
        choose(R.string.wp_round_one_at_a_time)
        choose(R.string.wp_water_start)
        // The card exposes its name and details as one announcement for TalkBack.
        ui.waitUntilAtLeastOneExists(hasContentDescription("Room plant", substring = true), timeoutMillis = 20_000)
        ui.onNodeWithText(text(R.string.round_looked_over)).assertDoesNotExist()
        val water = text(R.string.round_done_watered)
        ui.onNodeWithText(water).performScrollTo().performClick()
        ui.waitUntil(20_000) {
            runBlocking { app.records.open().list(app.space, "careLogs").any { it.data.webField("createdBy") == JsonPrimitive(app.person.id) && it.data.webField("plantId") == JsonPrimitive(id(6)) } }
        }
        assertTrue(runBlocking { app.records.open().list(app.space, "putOffs").isEmpty() })
    }

    @Test @Config(application = TodayEasy::class)
    fun easyDayKeepsTheWaterChangeButDoesNotDuplicateOrBringBackTheOtherSections() {
        reach("easy-end")
        assertTrue(index("changeWater:head") >= 0)
        for (key in listOf("water:head", "outerPot:head", "photoRound:start", "flowers:head", "memory", "anniversaries", "coming-back:head", "year"))
            assertEquals(key, -1, index(key))
        ui.onNodeWithText(text(R.string.synced_settings_today_show_everything)).performClick()
        assertRolePage()
    }

    @Test @Config(qualifiers = "da-rDK-w360dp-h800dp", fontScale = 2.0f)
    fun putOffOpensNotThisFloweringAndOnlyThisCollectionsBloomDisappears() {
        val flower = "flowers:${id(2)}"
        reach(flower)
        val later = "Hoya: " + text(R.string.td_button_today_row_put_off)
        list.performScrollToNode(hasContentDescription(later))
        ui.onNodeWithContentDescription(later).performClick()
        val skip = text(R.string.td_button_skip_flowering)
        list.performScrollToNode(hasText(skip))
        ui.activityRule.scenario.recreate()
        reach(flower)
        list.performScrollToNode(hasText(skip))
        ui.onNodeWithText(skip).performClick()
        val key = PutOffs.pollen(id(2), LocalDate(2026, 12, 30))
        ui.waitUntil(20_000) { runBlocking { app.records.open().find(RecordKey(app.space, "putOffs", PutOffs.id(key))) != null } }
        val record = runBlocking { app.records.open().list(app.space, "putOffs").single() }
        assertEquals(JsonPrimitive("2028-01-03"), record.data.webField("until"))
        ui.waitUntil(20_000) { index(flower) == -1 }
        ui.activityRule.scenario.recreate()
        reach("worthALook:head")
        assertEquals(-1, index(flower))

        ui.activityRule.scenario.onActivity { app.sync.choose(checkNotNull(app.sync.state.value.active), app.other) }
        reach(flower)
        ui.onNode(hasContentDescription("Other Hoya", substring = true) and hasContentDescription("Donor", substring = true)).assertExists()
        ui.onAllNodesWithText(text(R.string.td_button_today_row_put_off)).assertCountEquals(0)
        assertTrue(runBlocking { app.records.open().list(collectionSpace(app.person.id, app.other), "putOffs").isEmpty() })
    }

    @Test fun latelyOpensBothKindsWithTheSameIdAndDropsTheOldPageWhenTheCollectionChanges() {
        reach("year")
        val other = collectionSpace(app.person.id, app.other)
        fun note(number: Int, type: String, words: String, space: RecordSpace) = record("timeline",
            """{"id":"${id(number)}","kind":"Note","subjectType":"$type","subjectId":"${id(1)}","text":"$words","occurredAt":"2027-01-03T11:00:00Z"}""", space)
        runBlocking {
            val store = app.records.open()
            store.saveFromServer(listOf(
                record("propagations", """{"id":"${id(1)}","nickname":"Glass twin","startedOn":"2027-01-03"}""", app.space),
                note(101, "Plant", "Plant note", app.space), note(102, "Propagation", "Cutting note", app.space),
            ).map { ServerCopy(it, null) })
            store.saveFromServer(listOf(ServerCopy(note(101, "Plant", "South note", other), null)))
        }
        app.collectionView.value = app.collectionView.value.let { it.copy(revision = it.revision + 1) }
        // The plant icon announces the caller; the propagation's back button shows the caller as text.
        val backToToday = text(R.string.round_back_today_button).let { hasContentDescription(it) or hasText(it) }
        fun tapNote(number: Int, name: String, words: String) {
            reach("lately:${id(number)}")
            val spoken = "$name, $words, " + text(R.string.today_days_ago_today)
            ui.onNodeWithContentDescription(spoken).performClick()
            ui.waitUntilAtLeastOneExists(backToToday, timeoutMillis = 20_000)
            ui.waitUntilAtLeastOneExists(hasText(name), timeoutMillis = 20_000)
        }
        tapNote(101, "Fern", "Plant note")
        ui.onNode(backToToday).performClick()
        tapNote(102, "Glass twin", "Cutting note")
        ui.activityRule.scenario.recreate()
        ui.waitUntilAtLeastOneExists(hasText("Glass twin"), timeoutMillis = 20_000)
        ui.activityRule.scenario.onActivity { app.sync.choose(checkNotNull(app.sync.state.value.active), app.other) }
        ui.waitUntil(20_000) { app.sync.state.value.active?.collectionId == app.other }
        tapNote(101, "Different fern", "South note")
        ui.onAllNodesWithText("Glass twin").assertCountEquals(0)
    }

    private fun openMemory() {
        reach("memory")
        val beforeAfter = text(R.string.memory_before_after)
        list.performScrollToNode(hasText(beforeAfter))
        ui.onNodeWithText(beforeAfter).assertIsEnabled().performClick()
        ui.waitUntil(20_000) { ui.onAllNodes(hasText("Fern") and hasSetTextAction()).fetchSemanticsNodes().size == 1 }
        ui.onNodeWithText(text(R.string.card_paste_open)).assertDoesNotExist()
        ui.onAllNodesWithText(text(R.string.publish_link)).assertCountEquals(0)
        ui.onAllNodes(hasText(text(R.string.publish_share)) and hasClickAction()).assertCountEquals(0)
    }

    private fun picture(number: Int) = ui.onNode(hasContentDescription(
        app.getString(R.string.share_card_pick, number, "").trimEnd(), substring = true))

    @Test @Config(application = TodayViewer::class)
    fun missingMemoryPhotoCannotBeFilledWithAnotherLocalPhotoOrOneFromAnotherCollection() {
        runBlocking {
            // Records and two other local photos remain. Only the matching year's image is absent.
            app.media.removePhoto(app.space, id(51))
            app.media.putFetchedPhoto(collectionSpace(app.person.id, app.other), id(51), PhotoSize.Full, TestPhotos.jpeg())
        }
        openMemory()
        ui.onNodeWithText(text(R.string.share_card_missing)).assertExists()
        picture(1).assertIsOff(); picture(2).assertIsOn()
        ui.onNodeWithText(text(R.string.share_card_make)).assertDoesNotExist()
        ui.pressBackInSheet()
        ui.onNodeWithText(text(R.string.memory_before_after)).assertIsDisplayed()
    }

    @Test fun backDiscardsTheCaptionWithoutMakingAFileWritingRecordsOrLaunchingAnotherApp() {
        reach("memory")
        val files = File(app.cacheDir, "year-cards")
        fun exports() = files.walk().filter { it.isFile }.toSet()
        fun pending() = runBlocking { app.records.open().pending(app.space, SyncKinds.collection.toSet(), Int.MAX_VALUE, null) }
        val originalFiles = exports()
        val originalPending = pending()
        openMemory()
        val line = hasText(text(R.string.memory_year) + ".") and hasSetTextAction()
        ui.onNode(line).performScrollTo().performTextReplacement("Draft only")
        ui.pressBackInSheet()
        ui.onNodeWithText(text(R.string.memory_before_after)).assertIsDisplayed()
        openMemory()
        ui.onNode(line).assertExists()
        ui.onNodeWithText("Draft only").assertDoesNotExist()
        ui.onNode(hasText(text(R.string.back)) and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        ui.onNodeWithText(text(R.string.memory_before_after)).assertIsDisplayed()
        assertEquals(originalFiles, exports())
        assertEquals(originalPending, pending())
        val external = setOf(Intent.ACTION_CHOOSER, Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE,
            Intent.ACTION_VIEW, Intent.ACTION_CREATE_DOCUMENT, Intent.ACTION_OPEN_DOCUMENT_TREE)
        assertFalse(generateSequence { shadowOf(app).nextStartedActivity }.any { it.action in external })
    }

    @Test fun beforeAfterOpensTheExistingEditorWithTheShownPairUntilACollectionSwitch() {
        openMemory()
        val line = text(R.string.memory_year) + "."
        ui.waitUntil(20_000) { ui.onAllNodes(hasText(line) and hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        picture(1).assertIsOff(); picture(2).assertIsOn(); picture(3).assertIsOn()
        ui.onNode(hasText(line) and hasSetTextAction()).performScrollTo().performTextReplacement("Keep my caption")
        ui.activityRule.scenario.recreate()
        ui.waitUntil(20_000) { ui.onAllNodes(hasText("Keep my caption") and hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        picture(1).assertIsOff(); picture(2).assertIsOn(); picture(3).assertIsOn()
        // The same subject id exists in the other collection. Replacing the active owner must close the old sheet.
        ui.activityRule.scenario.onActivity { app.sync.choose(checkNotNull(app.sync.state.value.active), app.other) }
        reach("worthALook:head")
        assertEquals(app.other, app.sync.state.value.active?.collectionId)
        assertEquals(-1, index("memory"))
        ui.onAllNodesWithText("Keep my caption").assertCountEquals(0)
    }
}
