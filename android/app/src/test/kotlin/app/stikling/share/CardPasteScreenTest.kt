package app.stikling.share

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import app.stikling.*
import app.stikling.R
import app.stikling.account.Login
import app.stikling.core.storage.MainSpaces
import app.stikling.core.sync.CollectionRole
import app.stikling.numbers.YearMediaAccess
import app.stikling.core.sync.PhotoSize
import app.stikling.photos.TestPhotos
import app.stikling.problems.Page
import app.stikling.sharing.ShareSheet
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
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
@Config(sdk = [34], qualifiers = "en-rGB-w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardPasteScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val clipboard get() = checkNotNull(ui.activity.getSystemService(ClipboardManager::class.java))
    @After fun closeStore() = runBlocking { app.records.close() }

    private fun currentClip() = clipboard.primaryClip?.getItemAt(0)?.text?.toString()
    private fun waitFor(m: SemanticsMatcher) = ui.waitUntil(20_000) { ui.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }
    private fun tap(text: String) {
        val button = hasText(text) and hasClickAction()
        waitFor(button)
        ui.onNode(button).performScrollTo().performClick()
    }
    private fun field(label: Int) = ui.onNode(hasText(ui.activity.getString(label)) and hasSetTextAction())

    private fun openPropagation(photos: Int): Restart {
        val p = id(381)
        val entry = id(382)
        val started = java.time.LocalDate.now().minusDays(19)
        val rows = listOf(
            record("propagations", """{"id":"$p","nickname":"Pothos","type":"Cutting","startedOn":"$started",
                "medium":"Leca","parentPlantId":"${id(383)}","notes":"private notes","salePrice":81}"""),
            record("plants", """{"id":"${id(383)}","nickname":"Private parent"}"""),
            record("timeline", """{"id":"$entry","subjectId":"$p","subjectType":"Propagation","kind":"Note",
                "occurredAt":"2026-03-19T13:00:00Z","text":"private diary"}"""),
            record("measurements", """{"id":"${id(384)}","subjectId":"$p","subjectType":"Propagation",
                "entryId":"$entry","kind":"RootLength","measuredAt":"2026-03-19T13:00:00Z","value":4.5}"""),
        ) + (1..photos).map { n ->
            record("photos", """{"id":"${id(390 + n)}","subjectId":"$p","subjectType":"Propagation",
                "takenAt":"2026-03-0${n}T12:00:00Z","description":"private photo"}""")
        }
        runBlocking {
            app.records.open().saveLocal(rows)
            for (n in 1..photos) app.media.putFetchedPhoto(MainSpaces.collection, id(390 + n), PhotoSize.Thumbnail,
                TestPhotos.jpeg(4, 4))
        }
        val restart = Restart(ui)
        restart.show(app, listOf("propagation:$p"))
        val share = hasText(ui.activity.getString(R.string.publish_share)) and hasClickAction()
        waitFor(share)
        ui.onNode(share).performClick()
        return restart
    }

    @Test fun noPhotoOpensAnEditableEnglishLineAndOnlyAnExplicitCopyWritesPlainText() {
        clipboard.setPrimaryClip(ClipData.newPlainText(null, "prior clip"))
        val restart = openPropagation(0)
        tap("Copy as text")
        assertEquals("prior clip", currentClip())
        val original = "Pothos cutting, day 19: roots 4.5 cm, LECA. stikling.app"
        field(R.string.card_paste_label).assertTextContains(original)
        field(R.string.share_card_name).performScrollTo().performTextReplacement("Green")
        field(R.string.card_paste_label).assertTextContains(original.replace("Pothos", "Green"))
        field(R.string.share_card_name).performScrollTo().performTextReplacement("   ")
        field(R.string.card_paste_label).assertTextContains(original)
        field(R.string.card_paste_label).performScrollTo().performTextReplacement("  Words I chose  ")
        restart.now()
        waitFor(hasText("  Words I chose  ") and hasSetTextAction())
        tap("Copy")
        assertEquals("Words I chose", currentClip())
        val clip = checkNotNull(clipboard.primaryClip)
        assertEquals(1, clip.itemCount)
        assertTrue(checkNotNull(clip.description.extras).getBoolean("android.content.extra.IS_SENSITIVE"))
        assertTrue(clip.description.hasMimeType("text/plain"))
        assertNull(clip.getItemAt(0).uri)
        field(R.string.card_paste_label).performScrollTo().performTextReplacement("  ")
        tap("Copy")
        assertEquals("", currentClip())
        tap("Use the app's words again")
        tap("Copy")
        assertEquals(original, currentClip())
        ui.onNodeWithText("Copied.").assertExists()
        assertNull(shadowOf(ui.activity).nextStartedActivity)
    }

    @Test @Config(qualifiers = "da-rDK-w360dp-h800dp", fontScale = 2.0f)
    fun pairCopiesInDanishAtLargeTextAndTimeLapseCannotCopy() {
        openPropagation(3)
        tap(ui.activity.getString(R.string.share_card_pair))
        tap("Kopiér som tekst")
        val expected = "Stikling af Pothos, dag 19: rødder 4,5 cm, LECA. stikling.app"
        field(R.string.card_paste_label).assertTextContains(expected)
        tap("Kopiér")
        assertEquals(expected, currentClip())
        ui.onNodeWithText("Kopieret.").performScrollTo().assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText("Kopiér", useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        val text = layouts.single()
        assertFalse(text.didOverflowHeight)
        assertTrue(text.lineCount > 0)
        for (i in 0 until text.lineCount) {
            assertFalse(text.isLineEllipsized(i))
            assertTrue(text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
        }
        tap(ui.activity.getString(R.string.share_card_video))
        ui.onNodeWithText("Kopiér som tekst").assertDoesNotExist()
        field(R.string.card_paste_label).assertDoesNotExist()
        tap(ui.activity.getString(R.string.share_card_picture))
        tap("2:3")
        field(R.string.card_paste_label).assertTextContains(expected)
        assertNull(shadowOf(ui.activity).nextStartedActivity)
    }

    @Test fun everyReadRoleCanUseItsOwnOfflineSource(): Unit = runBlocking {
        // Owners and editors both use Editor in ActiveRecords. No account is signed in or switched here.
        val subject = id(386)
        val people = listOf("Owner" to CollectionRole.Editor, "Editor" to CollectionRole.Editor,
            "Helper" to CollectionRole.Helper, "Viewer" to CollectionRole.Viewer)
        for ((i, pair) in people.withIndex()) {
            val (name, role) = pair
            val active = ActiveRecords(Login(id(400 + i)), id(400 + i), id(395), role)
            val access = YearMediaAccess(app, active) { active }
            app.records.open().saveLocal(listOf(record("propagations",
                """{"id":"$subject","nickname":"$name","type":"Cutting","medium":"Other"}""", active.space)))
            val source = readCard(ui.activity, access, active, subject, true)
            assertEquals("$name cutting. stikling.app", checkNotNull(source.paste).line(source.name, ui.activity.cardText()))
        }
    }

    @Test fun aPlantCardHasNoCuttingTextAction() {
        val p = id(385)
        runBlocking { app.records.open().saveLocal(listOf(record("plants", """{"id":"$p","nickname":"Sage"}"""))) }
        ui.activityRule.scenario.onActivity { it.setContent { StiklingTheme { ShareSheet(ActiveRecords(), p, false) {} } } }
        waitFor(hasText("Make picture"))
        ui.onNodeWithText("Copy as text").assertDoesNotExist()
    }

    @Test fun aFailedOwnerCheckLeavesTheClipboardAloneAndOffersManualCopy() {
        clipboard.setPrimaryClip(ClipData.newPlainText(null, "keep"))
        ui.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { Page {
                CardPasteEditor(CardPaste(id(380), "Cutting", null, null, null), "Mint", "scope",
                    visible = true, checkOwner = { error("different collection") })
            } } }
        }
        tap("Copy as text")
        val draft = field(R.string.card_paste_label)
        draft.performScrollTo().performTextReplacement("x".repeat(300))
        draft.assertTextContains("x".repeat(280))
        tap("Copy")
        assertEquals("keep", currentClip())
        ui.onNodeWithText(ui.activity.getString(R.string.card_paste_failed)).assertExists()
        assertNull(shadowOf(ui.activity).nextStartedActivity)
    }
}
