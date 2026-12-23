package app.stikling

import android.util.Log
import app.stikling.core.names.EverydayNameBook
import app.stikling.core.names.EverydayNames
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
    private var dictionary: Deferred<PlantDictionary>? = null
    private val wishNames = mutableMapOf<String, Deferred<WishNames>>()

    suspend fun dictionary(): PlantDictionary = readDictionary().await()

    /** What the wishlist calls plants in [language]. */
    suspend fun forWishes(language: String): WishNames = readWishNames(language).await()

    /** Lets go of the names when the phone is short of memory. They are read again when they are asked for. */
    @Synchronized
    fun clear() {
        dictionary = null
        wishNames.clear()
    }

    @Synchronized
    private fun readDictionary() = dictionary ?: scope.async(Dispatchers.IO) {
        read("plant-names.json", PlantDictionary::read) ?: PlantDictionary.Empty
    }.also { dictionary = it }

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
