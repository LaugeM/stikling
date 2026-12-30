package app.stikling.guides

import android.app.Application
import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import app.stikling.GuidePage
import app.stikling.R
import app.stikling.WeekPage
import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.appPage
import app.stikling.core.sync.CollectionRole
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppTextsTest {
    private val assets = ApplicationProvider.getApplicationContext<Application>().assets
    private val texts = AppTexts(assets::open)
    private fun <T : Any> read(text: AppText<T>, language: String) = runBlocking { checkNotNull(texts.get(text, language)) }

    private fun blocks(all: List<GuideBlock>): List<GuideBlock> = all.flatMap {
        listOf(it) + when (it) {
            is GuideBlock.Section -> blocks(it.blocks)
            is GuideBlock.Methods -> it.methods.flatMap { method -> blocks(method.blocks) }
            else -> emptyList()
        }
    }

    @Test fun everyLinkLeadsToAPageOfTheApp() {
        for (language in listOf("en", "da")) {
            val shelf = read(AppText.Guides, language)
            val help = read(AppText.Help, language)
            val addresses = help.topics.flatMap { it.entries }.flatMap { it.opens }.map { it.page } +
                read(AppText.WhatsNew, language).months.flatMap { it.lines }.mapNotNull { it.page }
            assertTrue(addresses.size > 30)
            for (address in addresses) {
                val entry = appPage(address)
                assertNotNull("The app has no page for $address. Add it to AppLinks.kt or to the pages it doesn't have.", entry)
                val page = entry?.page?.invoke()
                // Pests and problems opens over the tabs, so it is the only one with no page
                if (page == null) assertEquals(address, R.string.problems_pests_title, entry?.title)
                if (page is GuidePage) assertNotNull(address, shelf.guide(page.id))
            }
            val entries = help.topics.flatMap { it.entries }
            for (entry in entries) {
                for (id in entry.related) assertNotNull("${entry.id}: $id", help.entry(id))
                for (id in entry.guides) assertNotNull("${entry.id}: $id", shelf.guide(id))
                // Any other link in an answer opens the browser
                for (link in Regex("href=\"([^\"]+)\"").findAll(entry.answer.joinToString())) {
                    assertTrue("${entry.id}: ${link.value}", link.groupValues[1].startsWith("https://"))
                }
            }
            for (guide in shelf.groups.flatMap { it.guides }) for (block in blocks(guide.blocks)) {
                if (block is GuideBlock.Links) for (row in block.rows) assertNotNull("${guide.id}: ${row.guide}", shelf.guide(row.guide))
            }
        }
    }

    @Test fun everyPhotoInAGuideComesWithTheApp() {
        val photos = read(AppText.Guides, "en").groups.flatMap { it.guides }.flatMap { blocks(it.blocks) }
            .filterIsInstance<GuideBlock.Photos>().flatMap { it.photos }
        assertTrue(photos.size >= 15)
        for (photo in photos) {
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            assets.open("guide-photos/${photo.file}").use { BitmapFactory.decodeStream(it, null, size) }
            assertEquals(photo.file, photo.width to photo.height, size.outWidth to size.outHeight)
        }
    }

    @Test fun theAnswersTheAppOpensItselfAreThere() {
        for (language in listOf("en", "da")) {
            assertNotNull(read(AppText.Help, language).topic("care")?.entries?.find { it.id == "flowering" })
            assertNotNull(read(AppText.Guides, language).guide("wick-watering"))
        }
    }

    @Test fun aPageForEditorsIsNotForAHelperOrAViewer() {
        val pots = checkNotNull(appPage("pots"))
        val week = checkNotNull(appPage("week"))
        fun someone(role: CollectionRole) = ActiveRecords(login = Login("Synthetic"), role = role)
        assertTrue(pots.isFor(someone(CollectionRole.Editor)))
        assertFalse(pots.isFor(someone(CollectionRole.Helper)))
        assertTrue(week.isFor(someone(CollectionRole.Helper)))
        assertFalse(week.isFor(someone(CollectionRole.Viewer)))
        assertFalse(pots.isFor(null))
        assertTrue(checkNotNull(appPage("guides/mixing-soil")).isFor(null))
        // With no collection open, a link only leads to what can be read without one
        for (address in listOf("wishlist", "pests", "backup", "map")) {
            assertFalse(address, checkNotNull(appPage(address)).canOpen(null))
            assertTrue(address, checkNotNull(appPage(address)).canOpen(someone(CollectionRole.Viewer)))
        }
        for (address in listOf("guides", "help", "settings")) assertTrue(address, checkNotNull(appPage(address)).canOpen(null))
        assertTrue(week.page?.invoke() is WeekPage)
        assertNull(appPage("somewhere-else"))
    }

    @Test fun aSearchPutsTheQuestionBeforeTheAnswerAndNeedsEveryWord() {
        val help = read(AppText.Help, "en")
        val hits = help.search("wishlist")
        val asked = hits.takeWhile { "wishlist" in it.entry.question.lowercase() }
        assertTrue(asked.isNotEmpty())
        assertTrue(hits.drop(asked.size).none { "wishlist" in it.entry.question.lowercase() })
        assertTrue(hits.any { it.entry.id == "wishlist" })
        assertTrue(help.search("Wish").any { it.entry.id == "wishlist" })
        assertTrue(help.search("backup phone").all { hit ->
            val all = (hit.entry.question + hit.topic.title + hit.entry.answer.joinToString()).lowercase()
            "phone" in all && ("backup" in all || "back up" in all)
        })
        assertEquals(emptyList<HelpHit>(), help.search("wishlist xyzzy"))
        assertEquals(emptyList<HelpHit>(), help.search("  "))
        assertEquals(emptyList<HelpHit>(), help.search("?!"))
        // The markup isn't text
        assertEquals(emptyList<HelpHit>(), help.search("href"))
    }

    @Test fun aSearchFindsDanishLettersWrittenWithoutThem() {
        val help = read(AppText.Help, "da")
        assertTrue(help.search("ønskeliste").any { it.entry.id == "wishlist" })
        assertEquals(help.search("ønskeliste"), help.search("onskeliste"))
    }

    @Test fun aFileThatCanNotBeReadIsTriedAgain() = runBlocking {
        var broken = true
        val some = AppTexts { if (broken) throw IOException("synthetic") else assets.open(it) }
        assertNull(some.get(AppText.Help, "en"))
        broken = false
        val help = some.get(AppText.Help, "en")
        assertNotNull(help)
        assertSame(help, some.cached(AppText.Help, "en"))
        some.clear()
        assertNull(some.cached(AppText.Help, "en"))
    }

    @Test fun aMonthIsWrittenOut() {
        assertEquals("December 2026", monthTitle("2026-12", Locale.ENGLISH))
        assertEquals("Oktober 2026", monthTitle("2026-10", Locale.forLanguageTag("da")))
    }
}
