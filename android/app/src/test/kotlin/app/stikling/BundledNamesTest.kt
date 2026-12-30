package app.stikling

import app.stikling.core.names.NameSuggester
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BundledNamesTest {
    private val scope = CoroutineScope(Dispatchers.Default)
    private val opened = mutableListOf<String>()
    private val missing = mutableSetOf<String>()
    private val names = BundledNames(scope) { file ->
        synchronized(opened) { opened += file }
        if (file in missing) throw IOException("missing")
        val text = if (file == "plant-names.json") """{"genera":[{"name":"Testus"}]}"""
            else if (file == "plant-regions.json") """{"genera":[{"name":"Testus","species":{"minor":"DEN"}}]}"""
            else """{"language":"${file.split('.')[1]}","plants":[]}"""
        text.byteInputStream()
    }

    @After
    fun stop() = scope.cancel()

    @Test
    fun theSearchIndexIsReadOnceForEachLanguage() = runBlocking {
        val english = names.searchIndex("en")
        assertSame(english, names.searchIndex("en"))
        assertNotSame(english, names.searchIndex("da"))
        assertEquals(1, opened.count { it == "plant-names.json" })
        assertEquals(2, opened.count { it == "everyday-names.en.json" })
    }

    @Test
    fun theEverydayNamesAreReadWithoutTheDictionary() = runBlocking {
        assertSame(names.everyday("da"), names.everyday("da"))
        assertEquals(listOf("everyday-names.da.json", "everyday-names.en.json"), opened)
    }

    @Test
    fun aFileThatCouldNotBeReadIsReadAgain() = runBlocking {
        for (file in listOf("plant-names.json", "everyday-names.da.json")) {
            names.clear()
            missing += file
            val without = names.searchIndex("en")
            missing -= file
            val with = names.searchIndex("en")
            assertNotSame(without, with)
            assertSame(with, names.searchIndex("en"))
        }
        val found = NameSuggester(names.dictionary(), emptyList(), names.searchIndex("en")).search("testus")
        assertEquals("Testus", found.single().genus)
    }

    @Test
    fun theDictionaryIsLaidOutOnceAndReadAgainAfterAFault() = runBlocking {
        missing += setOf("plant-names.json", "plant-regions.json")
        assertTrue(names.browser("en").isEmpty)
        assertTrue(names.regions().genus("Testus").of("minor").isEmpty())
        missing.clear()
        val browser = names.browser("en")
        assertEquals("Testus", browser.genus("testus")?.name)
        assertSame(browser, names.browser("en"))
        // A link to a page has no use for the names in another language
        assertSame(browser, names.pages("da"))
        assertEquals(listOf("DEN"), names.regions().genus("Testus").of("minor"))
        assertSame(names.regions(), names.regions())
    }
}
