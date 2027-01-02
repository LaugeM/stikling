package app.stikling

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.stikling.core.storage.MainSpaces
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Membership
import app.stikling.core.sync.PhotoSize
import app.stikling.photos.TestPhotos
import app.stikling.storage.backup.BackupWriteResult
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.toInstant
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowActivity

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BackupSettingsTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    @get:Rule val output = TemporaryFolder()

    @Test
    fun settingsOpensBackupAndReturns() {
        app.openSettings()
        // The row is only there once the records have been opened in the background
        app.waitUntil(10_000) { app.onAllNodesWithText("Backup").fetchSemanticsNodes().isNotEmpty() }
        app.onNodeWithText("Backup").performClick()
        app.onNodeWithText("Make a backup").assertIsDisplayed()
        app.onNodeWithText("Restore a backup").assertIsDisplayed()
        app.onNodeWithText("Back").performClick()
        app.onNodeWithText("Backup").assertIsDisplayed()
    }

    // Three ordinary photos and three references taken at the same local minute, all with thumbnails.
    private fun openPhotoArchive(originals: Map<Int, ByteArray>) {
        val application = app.activity.application as StiklingApplication
        val taken = LocalDateTime(2026, 10, 15, 12, 5).toInstant(TimeZone.currentSystemDefault(), TransitionHandler.USE_OFFSET_BEFORE)
        val thumb = TestPhotos.jpeg(width = 2, height = 2)
        runBlocking {
            val store = application.records.open()
            store.put("plants", """{"id":"${id(1)}","nickname":"Fern","updatedAt":"$taken"}""")
            for (n in 2..7) {
                store.put("photos", """{"id":"${id(n)}","subjectType":"Plant","subjectId":"${id(1)}",
                    "takenAt":"$taken","createdAt":"$taken","updatedAt":"$taken","isReference":${n >= 5}}""")
                val bytes = originals[n]
                if (bytes == null) {
                    application.media.putFetchedPhoto(MainSpaces.collection, id(n), PhotoSize.Thumbnail, thumb)
                } else {
                    application.media.putPhoto(MainSpaces.collection, id(n), bytes, thumb, queue = false)
                }
            }
        }
        app.openSettings(app.activity.getString(R.string.more), app.activity.getString(R.string.settings))
        val backup = app.activity.getString(R.string.backup_title)
        app.waitUntil(10_000) { app.onAllNodesWithText(backup).fetchSemanticsNodes().isNotEmpty() }
        app.onNodeWithText(backup).performScrollTo().performClick()
    }

    private fun awaitPhotoMessage(message: String) {
        app.waitUntil(20_000) { app.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
        app.onNodeWithText(message).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theDownloadedPhotoZipKeepsCollidingOriginalsAndCountsOnlyTheIncludedMissingFiles() {
        val originals = listOf(2, 4, 5, 7).associateWith { TestPhotos.jpeg(width = 4 * it, height = 4) }
        openPhotoArchive(originals)
        val stem = "2026-10-15 12-05"
        val ordinary = mapOf("Plants/Fern/$stem.jpg" to 2, "Plants/Fern/$stem (3).jpg" to 4)
        val references = mapOf("Plants/Fern/Reference/$stem.jpg" to 5, "Plants/Fern/Reference/$stem (3).jpg" to 7)
        for (includeReferences in listOf(true, false)) {
            if (!includeReferences) {
                app.onNodeWithText("Include reference photos in a separate folder").performScrollTo().performClick()
            }
            app.onNodeWithText("Download photos").performScrollTo().performClick()

            var request: ShadowActivity.IntentForResult? = null
            app.waitUntil(20_000) {
                request = shadowOf(app.activity).nextStartedActivityForResult
                request != null
            }
            val picker = checkNotNull(request)
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.intent.action)
            assertEquals("application/zip", picker.intent.type)
            val target = output.newFile("photos-$includeReferences.zip")
            app.activityRule.scenario.onActivity {
                val result = Intent().setData(Uri.fromFile(target))
                it.activityResultRegistry.dispatchResult(picker.requestCode, Activity.RESULT_OK, result)
            }

            val expected = if (includeReferences) ordinary + references else ordinary
            val skipped = if (includeReferences) 2 else 1
            awaitPhotoMessage("Photos saved: ${expected.size}. Unavailable: $skipped.")
            ZipFile(target).use { zip ->
                assertEquals(expected.keys.sorted(), zip.entries().asSequence().map { it.name }.sorted().toList())
                for ((name, n) in expected) {
                    val bytes = zip.getInputStream(zip.getEntry(name)).use { it.readBytes() }
                    assertArrayEquals(name, originals.getValue(n), bytes)
                }
            }
        }
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun whenNoOriginalsAreAvailableTheDownloadReportsTheCountWithoutOpeningThePicker() {
        openPhotoArchive(emptyMap())
        app.onNodeWithText("Tag referencebilleder med i deres egen mappe").performScrollTo().performClick()
        app.onNodeWithText("Download billeder").performScrollTo().performClick()
        awaitPhotoMessage("Gemte billeder: 0. Ikke tilgængelige: 3.")
        app.onNodeWithText("Ingen billeder var tilgængelige i fuld størrelse", substring = true).assertExists()
        assertNull(shadowOf(app.activity).nextStartedActivityForResult)
    }

    @Test
    fun systemBackWhilePackingAFullBackupReturnsToSettingsAndAllowsAnotherBackup() {
        val application = app.activity.application as StiklingApplication
        app.openSettings()
        app.waitUntil(10_000) { app.onAllNodesWithText("Backup").fetchSemanticsNodes().isNotEmpty() }
        app.onNodeWithText("Backup").performClick()
        val active = runBlocking { application.sync.active() }
        fun packing() = application.cacheDir.listFiles().orEmpty().any { it.name.startsWith("backup-") }
        // Hold the collection lock so packing cannot finish and open the picker before Back.
        runBlocking {
            application.sync.commitReceived(active) {
                app.onNodeWithText("Make a backup").performClick()
                app.onNodeWithText(application.getString(R.string.backup_packing)).assertIsDisplayed()
                app.waitUntil(10_000) { packing() }
                app.runOnUiThread { app.activity.onBackPressedDispatcher.onBackPressed() }
                app.onNodeWithText("Settings").assertIsDisplayed()
                app.waitUntil(10_000) { !packing() }
            }
        }
        app.onNodeWithText("Backup").performClick()
        app.waitUntil(10_000) { app.onAllNodesWithText("Make a backup").fetchSemanticsNodes().isNotEmpty() }
        app.onNodeWithText("Make a backup").assertIsDisplayed()
        app.onNodeWithText(application.getString(R.string.backup_save_failed)).assertDoesNotExist()
        assertNull(application.backupDays.read(active.space))
    }

    @Test
    fun confirmationShowsTheDestinationDateAndCountsBeforeWriting() {
        var confirmed = 0
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    RestoreConfirmation(
                        BackupSummary(LocalDate(2026, 12, 1), 7, 2, 15, 3), "Home",
                        onConfirm = { confirmed++ }, onDismiss = {},
                    )
                }
            }
        }
        app.onNodeWithText("Restore into Home").assertIsDisplayed()
        app.onNodeWithText("2026", substring = true).assertIsDisplayed()
        app.onNodeWithText("Photos: 15", substring = true).assertIsDisplayed()
        app.onNodeWithText("Restoring adds", substring = true).assertExists()
        assertEquals(0, confirmed)
        app.onNodeWithText("Restore").performClick()
        assertEquals(1, confirmed)
    }

    @Test
    fun anIncompleteBackupIsSavedButIsNotTheLastOneAndSaysWhatIsMissing() {
        val missing = BackupWriteResult(listOf("a.zip"), missingPhotos = 1, missingFiles = 2)
        assertFalse(missing.complete)
        assertEquals(BackupOutcome(R.string.backup_partial, 1, 2), missing.outcome())
        // The web counts a photo once when its full size or its thumbnail is missing.
        val either = BackupWriteResult(listOf("a.zip"), missingPhotos = 1, missingFiles = 0, missingThumbnails = 1)
        assertEquals(BackupOutcome(R.string.backup_partial, 2, 0), either.outcome())
        assertEquals(BackupOutcome(R.string.backup_partial, 3, 0), BackupWriteResult(listOf("a.zip"), 0, 0, 3).outcome())
        assertTrue(BackupWriteResult(listOf("a.zip"), 0, 0).complete)
        assertEquals(BackupOutcome(R.string.backup_saved), BackupWriteResult(listOf("a.zip"), 0, 0).outcome())
        // A copy nobody could read back says so, also when something is missing
        assertEquals(BackupOutcome(R.string.backup_unchecked), BackupOutcome(R.string.backup_saved).notChecked())
        assertEquals(missing.outcome().copy(unchecked = true), missing.outcome().notChecked())
        app.activityRule.scenario.onActivity { it.setContent { StiklingTheme { Outcome(missing.outcome()) } } }
        app.onNodeWithText("isn't complete", substring = true).assertIsDisplayed()
        app.onNodeWithText("1 photo couldn't be found", substring = true).assertIsDisplayed()
        app.onNodeWithText("2 files couldn't be found", substring = true).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun theDanishBackupMessageUsesTheWebWording() {
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { Outcome(BackupOutcome(R.string.backup_partial, 2, 1)) } }
        }
        app.onNodeWithText("er ikke komplet", substring = true).assertIsDisplayed()
        app.onNodeWithText("2 billeder blev ikke fundet", substring = true).assertIsDisplayed()
        app.onNodeWithText("1 fil blev ikke fundet", substring = true).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "da-rDK-w900dp-h640dp-night")
    fun aWideDarkScreenShowsTheDanishRolesAndSwitchesCollections() {
        var picked = ""
        val members = listOf(
            Membership("one", "Hjemme", CollectionRole.Editor, isOwner = true),
            Membership("two", "Kontor", CollectionRole.Helper),
        )
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { CollectionSwitcher(members, "one") { id -> picked = id } } }
        }
        app.onNodeWithText("Hjemme").assertIsSelected()
        app.onNodeWithText("Ejer").assertIsDisplayed()
        app.onNodeWithText("Kan logge pleje").assertIsDisplayed()
        app.onNodeWithText("Kontor").performClick()
        assertEquals("two", picked)
    }

    private val defaults = listOf(
        Membership("one", "My plants", CollectionRole.Editor, isOwner = true),
        Membership("two", "My plants", CollectionRole.Helper, ownerName = "Anna"),
        Membership("three", "My plants", CollectionRole.Viewer, ownerName = "Jens"),
        Membership("four", "Greenhouse", CollectionRole.Viewer, ownerName = "Bo"),
    )

    private fun showDefaults(vararg names: String) {
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { androidx.compose.foundation.layout.Column { CollectionSwitcher(defaults, "one") {} } } }
        }
        for (name in names) app.onNodeWithText(name).assertIsDisplayed()
        app.onNodeWithText("My plants").assertDoesNotExist()
    }

    @Test
    fun theSwitcherCallsADefaultNameByWhoseItIs() =
        showDefaults("Your plants", "Anna's plants", "Jens's plants", "Greenhouse")

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun theSwitcherCallsADefaultNameByWhoseItIsInDanish() =
        showDefaults("Dine planter", "Annas planter", "Jens' planter", "Greenhouse")

    private val english = "This backup also holds things this version of the app doesn't know. They are left out. " +
        "Keep the file, and restore it again after you have updated the app."
    private val danish = "Sikkerhedskopien indeholder også noget som denne version af appen ikke kender. Det bliver " +
        "udeladt. Behold filen, og gendan den igen når du har opdateret appen."

    private fun showConfirm(unknown: Boolean) {
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    RestoreConfirmation(
                        BackupSummary(LocalDate(2026, 12, 1), 7, 2, 15, 3, unknown), "Home", onConfirm = {}, onDismiss = {},
                    )
                }
            }
        }
    }

    private fun showResult(unknown: Boolean) {
        app.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { Outcome(BackupOutcome(R.string.backup_restored, unknown = unknown)) } }
        }
    }

    @Test
    fun whatARestoreLeavesOutIsSaidBeforeAndAfter() {
        showConfirm(true)
        app.onNodeWithText(english).assertExists()
        showResult(true)
        app.onNodeWithText(english).assertExists()
        showConfirm(false)
        app.onNodeWithText(english).assertDoesNotExist()
        showResult(false)
        app.onNodeWithText(english).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun whatARestoreLeavesOutIsSaidInDanish() {
        showConfirm(true)
        app.onNodeWithText(danish).assertExists()
        showResult(true)
        app.onNodeWithText(danish).assertExists()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InterruptedExportTest {
    private val app = RuntimeEnvironment.getApplication() as StiklingApplication

    @get:Rule(order = 0) val interrupted = object : ExternalResource() {
        override fun before() {
            File.createTempFile("picked-copy-", ".pending", app.noBackupFilesDir)
        }
    }
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()

    @Test
    fun startupWarnsAboutAnIncompleteCopyUntilAcknowledged() {
        val warning = app.getString(R.string.backup_copy_interrupted)
        ui.onNodeWithText(warning).assertIsDisplayed()
        ui.onNodeWithText(app.getString(android.R.string.ok)).performClick()
        ui.onNodeWithText(warning).assertDoesNotExist()
        assertFalse(PickedCopies(app.noBackupFilesDir).interrupted)
        ui.activityRule.scenario.recreate()
        ui.onNodeWithText(warning).assertDoesNotExist()
    }
}
