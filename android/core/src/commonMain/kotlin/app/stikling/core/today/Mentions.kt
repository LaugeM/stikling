package app.stikling.core.today

import app.stikling.core.model.DotNetText
import app.stikling.core.timeline.MentionChoice
import app.stikling.core.timeline.MentionTarget
import app.stikling.core.sync.string
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import app.stikling.core.storage.webField

/** The records named with an @ in a note. The text keeps "@Name", and a name is only a link while the text has it. */
object Mentions {
    fun stored(record: JsonObject) = (record.webField("mentions") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    /** What distinguishes two saves of the same words. Ignore extension fields; include which exact name names which id. */
    fun identities(record: JsonObject) = buildJsonArray {
        for (one in stored(record)) {
            val target = MentionTarget.read(one)
            add(buildJsonArray {
                add(target?.let { JsonPrimitive(it.kind.name) } ?: one.webField("kind") ?: JsonNull)
                add(target?.let { JsonPrimitive(it.id) } ?: one.webField("id") ?: JsonNull)
                add(one.webField("name") ?: JsonNull)
            })
        }
    }

    internal fun wire(text: String?, picked: List<JsonObject>) = keep(text, picked).let { if (it.isEmpty()) JsonNull else JsonArray(it) }

    data class Typing(val start: Int, val query: String)
    data class Pick(val text: String, val caret: Int, val picked: List<JsonObject>)

    fun typing(text: String, caret: Int): Typing? {
        if (caret !in 1..text.length) return null
        val at = text.lastIndexOf('@', caret - 1)
        if (at < 0 || caret - at - 1 > 40) return null
        if (at > 0 && !DotNetText.isWhiteSpace(text[at - 1]) && text[at - 1].category !in punctuation) return null
        val query = text.substring(at + 1, caret)
        return Typing(at, query).takeUnless { '\n' in query }
    }

    private val punctuation = setOf(CharCategory.CONNECTOR_PUNCTUATION, CharCategory.DASH_PUNCTUATION,
        CharCategory.START_PUNCTUATION, CharCategory.END_PUNCTUATION, CharCategory.INITIAL_QUOTE_PUNCTUATION,
        CharCategory.FINAL_QUOTE_PUNCTUATION, CharCategory.OTHER_PUNCTUATION)

    fun pick(text: String, caret: Int, picked: List<JsonObject>, choice: MentionChoice): Pick? {
        val typing = typing(text, caret) ?: return null
        val after = text.substring(caret)
        val gap = if (after.isNotEmpty() && DotNetText.isWhiteSpace(after.first())) "" else " "
        val before = text.take(typing.start) + "@" + choice.name
        // Picking a name again retargets it. Re-picking its own id preserves extension fields and their spelling.
        val raw = picked.firstOrNull { it.webField("name").string == choice.name &&
            MentionTarget.read(it) == choice.target } ?: choice.raw()
        return Pick(before + gap + after, before.length + 1, picked.filterNot { it.webField("name").string == choice.name } + raw)
    }

    fun snippet(text: String?, most: Int = 90): String {
        val line = DotNetText.trim(text.orEmpty()).takeWhile { it != '\r' && it != '\n' }.trimEnd(DotNetText::isWhiteSpace)
        if (line.length <= most) return line
        val cut = line.lastIndexOf(' ', most)
        return line.take(if (cut > most / 2) cut else most).trimEnd(DotNetText::isWhiteSpace) + "…"
    }

    /** The mentions whose "@Name" is still in the text, in the order they are in it. */
    fun keep(text: String?, mentions: List<JsonObject>): List<JsonObject> {
        val names = mentions.map { it.webField("name").string.orEmpty() }
        return ranges(text, names).map { (_, name) -> mentions[names.indexOf(name)] }.distinct()
    }

    fun links(text: String, mentions: List<JsonObject>): List<Pair<IntRange, MentionTarget>> {
        val names = mentions.map { it.webField("name").string.orEmpty() }
        return ranges(text, names).mapNotNull { (range, name) ->
            MentionTarget.read(mentions[names.indexOf(name)])?.let { range to it }
        }
    }

    /** Where each "@Name" is in the text. The longest name wins where two start at the same place. */
    fun ranges(text: String?, names: List<String>): List<Pair<IntRange, String>> {
        if (text.isNullOrEmpty()) return emptyList()
        val longest = names.filter { it.isNotEmpty() }.sortedByDescending { it.length }
        val found = mutableListOf<Pair<IntRange, String>>()
        var i = 0
        while (i < text.length) {
            val at = i++
            if (text[at] != '@' || at > 0 && text[at - 1].isLetterOrDigit()) continue
            val name = longest.firstOrNull {
                val end = at + 1 + it.length
                // Not followed by more of a word, so "@Fern" isn't found inside "@Fernando"
                text.startsWith(it, at + 1) && (end == text.length || !text[end].isLetterOrDigit())
            } ?: continue
            i = at + 1 + name.length
            found += at until i to name
        }
        return found
    }
}
