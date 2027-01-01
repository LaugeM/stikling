package app.stikling

import android.util.Log
import app.stikling.core.dictionary.DictionaryBrowser
import app.stikling.core.dictionary.RegionBook
import app.stikling.core.plantcare.SpeciesCareBook
import app.stikling.core.names.EverydayNameBook
import app.stikling.core.names.EverydayNames
import app.stikling.core.names.NameSearchIndex
import app.stikling.core.names.PlantDictionary
import app.stikling.core.wishes.WishNameCatalog
import app.stikling.core.wishes.WishNames
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.serialization.SerializationException

/**
 * The plant names that come with the app. They are read off the main thread the first time they are asked for, and kept
 * for the next screen that uses them. A screen that is closed while they are read doesn't stop the reading.
 */
internal class BundledNames(private val scope: CoroutineScope, private val open: (String) -> InputStream) {
    internal var preferredLanguage: () -> String? = { null }
    private var dictionary: Deferred<PlantDictionary>? = null
    private val wishNames = mutableMapOf<String, Deferred<WishNames>>()
    private val searchIndexes = mutableMapOf<String, Deferred<NameSearchIndex>>()
    private val everydayBooks = mutableMapOf<String, Deferred<EverydayNameBook>>()
    private val browsers = mutableMapOf<String, Deferred<DictionaryBrowser>>()
    private var regions: Deferred<RegionBook>? = null
    private var care: Deferred<SpeciesCareBook>? = null

    suspend fun dictionary(): PlantDictionary = readDictionary().await()

    /** What the wishlist calls plants in [language]. */
    suspend fun forWishes(language: String): WishNames = readWishNames(preferredLanguage() ?: language).await()

    /** The everyday names alone, for a screen that has no use for the dictionary, which takes longer to read. */
    suspend fun everyday(language: String): EverydayNameBook = readEveryday(preferredLanguage() ?: language).await()

    /** What the search box looks through in [language]. The forms share it, and it is built at the first search. */
    suspend fun searchIndex(language: String): NameSearchIndex = readSearchIndex(preferredLanguage() ?: language).await()

    /** The dictionary laid out for its pages, with the everyday names in [language]. It is empty when it can't be read. */
    suspend fun browser(language: String): DictionaryBrowser = readBrowser(language).await()

    /** The same when only its pages are looked up, in whatever language it is already laid out in. */
    suspend fun pages(language: String): DictionaryBrowser = readPages(preferredLanguage() ?: language).await()

    /** Where the species grow wild. */
    suspend fun regions(): RegionBook = readRegions().await()

    suspend fun speciesCare(): SpeciesCareBook = readCare().await()

    @Synchronized
    private fun readCare() = care ?: scope.async(Dispatchers.IO) {
        read("plant-care.json", SpeciesCareBook::read) ?: SpeciesCareBook.Empty.also { forgetCare() }
    }.also { care = it }

    @Synchronized
    private fun forgetCare() { care = null }

    /** Lets go of the names when the phone is short of memory. They are read again when they are asked for. */
    @Synchronized
    fun clear() {
        dictionary = null
        wishNames.clear()
        searchIndexes.clear()
        everydayBooks.clear()
        browsers.clear()
        care = null
        regions = null
    }

    @Synchronized
    private fun readDictionary() = dictionary ?: scope.async(Dispatchers.IO) {
        read("plant-names.json", PlantDictionary::read) ?: PlantDictionary.Empty.also { forgetDictionary() }
    }.also { dictionary = it }

    // A read that failed is tried again the next time. These wait for the lock of the call that started the read, so
    // what they forget is there.
    @Synchronized
    private fun forgetDictionary() {
        dictionary = null
    }

    @Synchronized
    private fun forgetSearchIndex(language: String) {
        searchIndexes.remove(language)
    }

    @Synchronized
    private fun readSearchIndex(language: String) = searchIndexes.getOrPut(language) {
        val dictionary = readDictionary()
        scope.async(Dispatchers.IO) {
            // A missing file leaves the other language searchable
            val files = listOf("en", "da").mapNotNull { read("everyday-names.$it.json", EverydayNames::read) }
            val names = dictionary.await()
            if (files.size < 2 || names === PlantDictionary.Empty) forgetSearchIndex(language)
            NameSearchIndex(names, files, language)
        }
    }

    @Synchronized
    private fun forgetEveryday(language: String) {
        everydayBooks.remove(language)
    }

    @Synchronized
    private fun readEveryday(language: String) = everydayBooks.getOrPut(language) {
        scope.async(Dispatchers.IO) {
            val wanted = setOf(language, "en")
            val files = wanted.mapNotNull { read("everyday-names.$it.json", EverydayNames::read) }
            if (files.size < wanted.size) forgetEveryday(language)
            EverydayNameBook(files, language)
        }
    }

    @Synchronized
    private fun forgetBrowser(language: String) {
        browsers.remove(language)
    }

    @Synchronized
    private fun readBrowser(language: String) = browsers.getOrPut(language) {
        val dictionary = readDictionary()
        val everyday = readEveryday(language)
        scope.async(Dispatchers.IO) {
            val names = dictionary.await()
            if (names === PlantDictionary.Empty) forgetBrowser(language)
            DictionaryBrowser(names, everyday.await())
        }
    }

    @Synchronized
    private fun readPages(language: String) = browsers[language] ?: browsers.values.firstOrNull() ?: readBrowser(language)

    /** Only the pages of the dictionary use the areas, so they let go of them. */
    @Synchronized
    fun forgetRegions() {
        regions = null
    }

    @Synchronized
    private fun readRegions() = regions ?: scope.async(Dispatchers.IO) {
        read("plant-regions.json", RegionBook::read) ?: RegionBook.Empty.also { forgetRegions() }
    }.also { regions = it }

    @Synchronized
    private fun readWishNames(language: String) = wishNames.getOrPut(language) {
        val dictionary = readDictionary()
        scope.async(Dispatchers.IO) {
            val files = setOf(language, "en").mapNotNull { read("everyday-names.$it.json", EverydayNames::read) }
            WishNameCatalog(dictionary.await(), EverydayNameBook(files, language))
        }
    }

    // The names are only a help, so the app does without a file it can't read
    private fun <T> read(file: String, parse: (String) -> T): T? = try {
        parse(open(file).bufferedReader().use { it.readText() })
    } catch (e: IOException) {
        failed(file, e)
    } catch (e: SerializationException) {
        failed(file, e)
    }

    private fun failed(file: String, e: Exception): Nothing? {
        Log.e("BundledNames", "Couldn't read $file", e)
        return null
    }
}
