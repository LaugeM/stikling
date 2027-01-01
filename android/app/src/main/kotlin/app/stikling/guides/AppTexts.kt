package app.stikling.guides

import android.util.Log
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** The files made from the web app's text. tools/app-text/README.md says how. */
internal class AppText<T : Any>(val name: String, val serializer: KSerializer<T>) {
    companion object {
        val Guides = AppText("guides", GuideShelf.serializer())
        val Help = AppText("help", HelpText.serializer())
        val WhatsNew = AppText("whats-new", WhatsNewText.serializer())
    }
}

/** Reads the guides, Help and What's new, which come with the app, and keeps them for the next page that shows them. */
internal class AppTexts(private val open: (String) -> InputStream) {
    private val read = ConcurrentHashMap<String, Any>()

    /** What is already read, so a page someone goes back to is drawn at once. */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> cached(text: AppText<T>, language: String): T? = read[file(text, language)] as T?

    /** Null when the file can't be read. It is tried again the next time. */
    suspend fun <T : Any> get(text: AppText<T>, language: String): T? = cached(text, language) ?: withContext(Dispatchers.IO) {
        val file = file(text, language)
        try {
            Json.decodeFromString(text.serializer, open(file).bufferedReader().use { it.readText() }).also { read[file] = it }
        } catch (e: IOException) {
            failed(file, e)
        } catch (e: SerializationException) {
            failed(file, e)
        }
    }

    fun clear() = read.clear()

    private fun file(text: AppText<*>, language: String) = "app-text/${text.name}.$language.json"

    private fun failed(file: String, e: Exception): Nothing? {
        Log.e("AppTexts", "Couldn't read $file", e)
        return null
    }
}

@Serializable
internal data class GuideShelf(val groups: List<GuideGroup>, val outside: List<OutsideGroup>) {
    fun guide(id: String): Guide? = groups.firstNotNullOfOrNull { group -> group.guides.find { it.id == id } }
}

@Serializable
internal data class GuideGroup(val title: String, val guides: List<Guide>)

@Serializable
internal data class Guide(
    val id: String, val title: String, val row: String, val lead: String,
    /** What the guide builds on, for one whose sources are thin. */
    val where: String? = null,
    val blocks: List<GuideBlock>,
    val sources: List<GuideSource>,
)

@Serializable
internal data class GuideSource(val title: String, val publisher: String, val url: String)

@Serializable
internal data class OutsideGroup(val title: String, val pages: List<OutsidePage>)

@Serializable
internal data class OutsidePage(val title: String, val text: String, val site: String, val url: String)

@Serializable
internal sealed interface GuideBlock {
    @Serializable
    @SerialName("text")
    data class Paragraph(val text: String) : GuideBlock

    @Serializable
    @SerialName("section")
    data class Section(val title: String, val blocks: List<GuideBlock>) : GuideBlock

    @Serializable
    @SerialName("list")
    data class Points(val numbered: Boolean, val items: List<String>) : GuideBlock

    @Serializable
    @SerialName("field")
    data class Field(val label: String, val text: String) : GuideBlock

    @Serializable
    @SerialName("table")
    data class Table(val rows: List<TableRow>) : GuideBlock

    @Serializable
    @SerialName("links")
    data class Links(val rows: List<GuideLink>, val text: String? = null) : GuideBlock

    @Serializable
    @SerialName("photos")
    data class Photos(val photos: List<GuidePhoto>) : GuideBlock

    /** Ways to do the same thing, of which one is shown at a time. */
    @Serializable
    @SerialName("methods")
    data class Methods(val label: String, val methods: List<Method>, val note: String? = null) : GuideBlock
}

@Serializable
internal data class TableRow(val name: String, val text: String)

@Serializable
internal data class GuideLink(val guide: String, val text: String? = null)

@Serializable
internal data class GuidePhoto(
    val file: String, val caption: String, val width: Int, val height: Int,
    val author: String, val source: String, val licence: String, val licenceUrl: String,
)

@Serializable
internal data class Method(val id: String, val title: String, val detail: String? = null, val blocks: List<GuideBlock>)

@Serializable
internal data class HelpText(val topics: List<HelpTopic>) {
    /** Shared by the Help page and global search for this language. */
    val answers by lazy { indexAnswers() }

    fun topic(id: String): HelpTopic? = topics.find { it.id == id }

    fun topicOf(entry: String): HelpTopic? = topics.find { topic -> topic.entries.any { it.id == entry } }

    fun entry(id: String): HelpEntry? = topics.firstNotNullOfOrNull { topic -> topic.entries.find { it.id == id } }
}

@Serializable
internal enum class HelpBand { StartAndData, Everyday, PropagationAndPests, More }

@Serializable
internal data class HelpTopic(val id: String, val band: HelpBand, val title: String, val lead: String, val groups: List<HelpGroup>) {
    val entries get() = groups.flatMap { it.entries }
}

@Serializable
internal data class HelpGroup(val title: String, val entries: List<HelpEntry>)

@Serializable
internal data class HelpEntry(
    val id: String, val question: String,
    /** One of the answers to read first. */
    val essential: Boolean = false,
    /** Paragraphs of HTML with nothing but bold words and links. */
    val answer: List<String>,
    /** Pages the answer is about, by their address on the web. A button for one says the app's own name for it. */
    val opens: List<String> = emptyList(),
    val guides: List<String> = emptyList(),
    val related: List<String> = emptyList(),
)

@Serializable
internal data class WhatsNewText(val months: List<NewMonth>)

/** A month like 2026-12, with the newest line first. */
@Serializable
internal data class NewMonth(val month: String, val lines: List<NewLine>)

@Serializable
internal data class NewLine(val text: String, val page: String? = null)
