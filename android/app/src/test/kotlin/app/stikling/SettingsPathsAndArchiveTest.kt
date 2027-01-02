package app.stikling

import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.account.Login
import app.stikling.core.backup.ArchivePhotoList
import app.stikling.core.backup.BackupExport
import app.stikling.core.backup.BackupLists
import java.io.File
import java.util.zip.ZipFile
import kotlin.time.Clock
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import app.stikling.core.sync.CollectionRole
import app.stikling.guides.AppText
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsPathsAndArchiveTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private fun t(id: Int) = ui.activity.getString(id)

    private fun ready() {
        ui.waitUntil(15_000) {
            ui.onAllNodesWithText(t(R.string.more)).fetchSemanticsNodes().isNotEmpty() &&
                app.sync.state.value.active != null && app.sync.state.value.localLoaded
        }
    }
    private fun appears(label: String) {
        ui.waitUntil(15_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun menu(dest: Int) {
        ready()
        ui.onNodeWithText(t(R.string.more)).performClick()
        appears(t(dest))
        ui.onNode(hasClickAction() and hasText(t(dest))).performScrollTo().performClick()
    }
    private fun emptyLabels(list: Int, expected: Int) {
        menu(R.string.labels_title)
        appears(t(R.string.labels_empty))
        ui.onNode(hasText(t(list)) and hasClickAction() and hasAnyAncestor(hasScrollAction())).performScrollTo().performClick()
        appears(t(expected)) // The actual list's empty content, not merely a tab label.
        ui.onNodeWithText(t(R.string.labels_empty)).assertDoesNotExist()
    }
    @org.junit.After fun closeRecords() = runBlocking { app.records.close() }

    @Test fun dataSectionShowsOnlyCurrentRoomAndLiveFieldsAndKeepsTheFieldLink() {
        ready()
        runBlocking {
            val store = app.records.open()
            store.put("places",
                """{"id":"${id(11)}","name":"Example room"}""",
                """{"id":"${id(12)}","name":"Example shelf","roomId":"${id(11)}"}""",
                """{"id":"${id(13)}","name":"Former","leftOn":"2026-01-01"}""")
            store.put("ownFields",
                """{"id":"${id(14)}","name":"Example"}""",
                """{"id":"${id(15)}","name":"Old","deletedAt":"2026-01-01T10:00:00Z"}""")
        }
        menu(R.string.settings)
        appears(ui.activity.getString(R.string.settings_count_room_one, 1))
        ui.onNodeWithText(t(R.string.settings_part_nav)).performScrollTo().performClick()
        ui.onNode(hasText(t(R.string.settings_part_plants)) and hasClickAction() and
            hasAnyAncestor(isPopup())).performClick()
        appears(ui.activity.getString(R.string.settings_count_field_one, 1))
        ui.onNode(hasText(t(R.string.plant_form_fields)) and hasClickAction() and
            hasText(ui.activity.getString(R.string.settings_count_field_one, 1))).assertExists()
    }

    @Test fun emptyLabelSheetCanOpenTheRealPlantList() =
        emptyLabels(R.string.labels_go_plants, R.string.plants_title)

    @Test fun emptyLabelSheetCanOpenTheRealPropagationList() =
        emptyLabels(R.string.labels_go_propagations, R.string.propagate_title)

    @Test fun emptyArchiveDisablesAllThreeControlsButNotBackupOrCsv() {
        menu(R.string.backup_title)
        appears(t(R.string.archive_empty_photos))
        ui.onNodeWithText(t(R.string.backup_download)).performScrollTo().assertIsNotEnabled()
        ui.onNodeWithText(t(R.string.backup_gone)).assertIsNotEnabled()
        ui.onNodeWithText(t(R.string.backup_references)).assertIsNotEnabled()
        ui.onNodeWithText(t(R.string.backup_make)).assertIsEnabled()
        ui.onNodeWithText(t(R.string.backup_plants_csv)).assertIsEnabled()
    }
    @Test fun oneMalformedPhotoDisablesTheWholeArchiveWithoutPretendingItIsEmpty() {
        ready()
        runBlocking {
            val store = app.records.open()
            store.put("photos", """{"id":"${id(51)}","description":"Example"}""")
            store.put("photos", """{"id":"${id(52)}","TakenAt":"not a date"}""")
        }
        menu(R.string.backup_title)
        appears(t(R.string.archive_unreadable_photos))
        ui.onNodeWithText(t(R.string.archive_empty_photos)).assertDoesNotExist()
        ui.onNodeWithText(t(R.string.backup_download)).assertIsNotEnabled()
    }
    @Test fun aValidDeletedSyncPhotoIsNeitherCountedNorWrittenIntoTheRealPhotoZip() {
        ready()
        runBlocking {
            val store = app.records.open()
            val active = app.sync.active()
            val live = """{"id":"${id(53)}","subjectId":"${id(55)}","subjectType":"Plant","updatedAt":"2026-01-03T00:00:00Z","takenAt":"2026-01-03T00:00:00Z"}"""
            val gone = """{"id":"${id(54)}","subjectId":"${id(55)}","subjectType":"Plant","updatedAt":"2026-01-03T00:00:00Z","takenAt":"2026-01-01T00:00:00Z","deletedAt":"2026-01-02T00:00:00Z","DeletedAt":null}"""
            store.put("plants", """{"id":"${id(55)}","nickname":"Archive fern","updatedAt":"2026-01-03T00:00:00Z"}""")
            store.put("photos", live, gone)
            val liveBytes = "RIFF\u0004\u0000\u0000\u0000WEBPkeep".encodeToByteArray()
            val goneBytes = "RIFF\u0004\u0000\u0000\u0000WEBPgone".encodeToByteArray()
            app.media.putPhoto(active.space, id(53), liveBytes, liveBytes, queue = false)
            app.media.putPhoto(active.space, id(54), goneBytes, goneBytes, queue = false)
            assertEquals(1, ArchivePhotoList(TimeZone.UTC).count(store, active.space))
            val folder = File(app.cacheDir, "archive-deletion-proof").apply { mkdirs() }
            val (names, outcome) = app.prepareExport(active, folder, Export.Photos, true, true)
            assertEquals(BackupOutcome(R.string.backup_archive_saved, added = 1), outcome)
            ZipFile(File(folder, names.single())).use { zip ->
                val entries = zip.entries().asSequence().toList()
                assertEquals(1, entries.size)
                assertTrue(entries.single().name.startsWith("Plants/Archive fern/"))
                assertArrayEquals(liveBytes, zip.getInputStream(entries.single()).use { it.readBytes() })
            }
            // The raw tombstone with both field spellings still belongs in a normal backup.
            val both = BackupExport.export(store, active.space, active.person, Clock.System.now())
            assertEquals(listOf(live, gone).map { Json.parseToJsonElement(it).jsonObject }.toSet(),
                both.records(BackupLists.photos).toSet())
        }
    }

    @Test fun quotedPhotoNumbersBlockOnlyThePhotoArchive() {
        ready()
        val bad = """{"id":"${id(57)}","subjectId":"${id(58)}","subjectType":"Plant","updatedAt":"2026-01-03T00:00:00Z","width":"12","frame":{"x":"0.5","y":0.5,"zoom":1}}"""
        runBlocking {
            val store = app.records.open()
            store.put("plants", """{"id":"${id(58)}","nickname":"Archive fern","updatedAt":"2026-01-03T00:00:00Z"}""")
            store.put("photos",
                """{"id":"${id(59)}","subjectId":"${id(58)}","subjectType":"Plant","updatedAt":"2026-01-03T00:00:00Z","width":12,"frame":{"x":0.5,"y":0.5,"zoom":1}}""",
                bad)
        }
        menu(R.string.backup_title)
        appears(t(R.string.archive_unreadable_photos))
        ui.onNodeWithText(t(R.string.archive_empty_photos)).assertDoesNotExist()
        ui.onNodeWithText(t(R.string.backup_download)).assertIsNotEnabled()
        ui.onNodeWithText(t(R.string.backup_gone)).assertIsNotEnabled()
        ui.onNodeWithText(t(R.string.backup_references)).assertIsNotEnabled()
        ui.onNodeWithText(t(R.string.backup_make)).assertIsEnabled()
        ui.onNodeWithText(t(R.string.backup_plants_csv)).assertIsEnabled()
        runBlocking {
            val active = app.sync.active()
            val folder = File(app.cacheDir, "archive-numbers-proof").apply { mkdirs() }
            val (noNames, archive) = app.prepareExport(active, folder, Export.Photos, true, true)
            assertTrue(noNames.isEmpty())
            assertEquals(BackupOutcome(R.string.archive_unreadable_photos), archive)
            val (names, csv) = app.prepareExport(active, folder, Export.Plants, true, true)
            assertEquals(BackupOutcome(R.string.backup_csv_saved), csv)
            assertTrue(File(folder, names.single()).readText().contains("Archive fern"))
            val snapshot = BackupExport.export(app.records.open(), active.space, active.person, Clock.System.now())
            assertTrue(Json.parseToJsonElement(bad).jsonObject in snapshot.records(BackupLists.photos))
        }
    }

    @Test fun theCareMenuRespectsEachRoleInsteadOfOfferingToolsThatCannotWrite() {
        val viewer = ActiveRecords(Login("example"), "example", "collection", CollectionRole.Viewer)
        val helper = viewer.copy(role = CollectionRole.Helper)
        val editor = viewer.copy(role = CollectionRole.Editor)
        for (person in listOf(ActiveRecords(), editor, helper, viewer)) {
            for (title in listOf(R.string.wp_water_title, R.string.round_one, R.string.round_going_round))
                assertEquals(person.canLog, moreEntries.single { it.title == title }.isFor(person))
            for (title in listOf(R.string.ci_title, R.string.away_title))
                assertEquals(person.canEdit, moreEntries.single { it.title == title }.isFor(person))
            for (title in listOf(R.string.labels_title, R.string.all_photos_title, R.string.backup_title))
                assertTrue(moreEntries.single { it.title == title }.canOpen(person))
        }
    }
    @Test fun theHelpGuideShortcutOpensTheGuideAndTheSameHelpPageComesBack() {
        val shelf = runBlocking { requireNotNull(app.texts.get(AppText.Guides, "en")) }
        val guide = requireNotNull(shelf.guide("mixing-soil"))
        menu(R.string.guides_help_help)
        appears(guide.title)
        ui.onNode(hasClickAction() and hasText(guide.title)).performScrollTo().performClick()
        appears(guide.lead)
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        appears(t(R.string.guides_help_search))
    }
    @Test fun helpContactKeepsOnlyThePrintedQuestionAndEscapesItAsOneParameter() {
        val draft = FeedbackQuestion("  A & B?  ")
        assertEquals("A & B?", draft.subject)
        val bug = Uri.parse(draft.bug("test version"))
        assertEquals("A & B?", bug.getQueryParameter("title"))
        assertEquals("About \"A & B?\": ", bug.getQueryParameter("what"))
        assertEquals("test version", bug.getQueryParameter("device"))
        assertNull(Uri.parse(FeedbackQuestion(" ").idea("test")).getQueryParameter("title"))
    }
}
