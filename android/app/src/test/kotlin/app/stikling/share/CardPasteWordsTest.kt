package app.stikling.share

import app.stikling.R
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element

/** Exercise the real card rules and both sets of shipped strings without Android or a clipboard. */
class CardPasteWordsTest {
    private val today = LocalDate(2026, 12, 1)
    private fun words(da: Boolean): CardText {
        val locale = if (da) Locale.forLanguageTag("da-DK") else Locale.UK
        val res = File("src/main/res").takeIf(File::isDirectory) ?: File(checkNotNull(System.getenv("STIKLING_GOLDEN_VECTORS")))
            .resolve("../../android/app/src/main/res")
        val folder = res.resolve(if (da) "values-da" else "values")
        val strings = mutableMapOf<Int, String>()
        val plurals = mutableMapOf<Pair<Int, String>, String>()
        fun value(s: String) = s.replace("\\'", "'").replace("\\u0020", " ")
        for (area in listOf("card_words", "card_paste")) {
            val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(folder, "$area.xml")).documentElement
            for (i in 0 until root.childNodes.length) {
                val e = root.childNodes.item(i) as? Element ?: continue
                val name = e.getAttribute("name")
                if (e.tagName == "string") strings[R.string::class.java.getField(name).getInt(null)] = value(e.textContent)
                else {
                    val id = R.plurals::class.java.getField(name).getInt(null)
                    val items = e.getElementsByTagName("item")
                    for (n in 0 until items.length) {
                        val item = items.item(n) as Element
                        plurals[id to item.getAttribute("quantity")] = value(item.textContent)
                    }
                }
            }
        }
        fun plural(id: Int, n: Int) = plurals.getValue(id to if (n == 1) "one" else "other")
        return CardText(strings::getValue, { id, args -> String.format(locale, strings.getValue(id), *args) },
            ::plural, { id, n, arg -> String.format(locale, plural(id, n), arg) }, { _, _ -> error("No dates in a paste line") })
    }

    private fun line(fields: String, root: String? = null, medium: String = "", da: Boolean = false): String {
        val data = Json.parseToJsonElement(fields).jsonObject
        val text = words(da)
        return cardPaste("private subject id", data, today, root, medium, text).line("Pothos", text)
    }

    @Test fun activeCuttingMatchesShareMethodInBothLanguagesAndIgnoresPrivateFields() {
        val data = """{"startedOn":"2026-11-12","firstRootOn":"2026-11-24","notes":"private notes","salePrice":81,
            "source":"private seller","placeId":"private room","description":"photo text","tags":["private tag"]}"""
        assertEquals("Pothos cutting, day 19: roots 4.5 cm, LECA. stikling.app", line(data, "4.5 cm", "LECA"))
        assertEquals("Stikling af Pothos, dag 19: rødder 4,5 cm, LECA. stikling.app", line(data, "4,5 cm", "LECA", true))
        assertEquals("Pothos cutting, day 19: first roots on day 12, water. stikling.app", line(data, medium = "Water"))
    }

    @Test fun missingFieldsDoNotInventDatesOrLeaveSeparators() {
        val text = words(true)
        assertEquals("Stikling. stikling.app", cardPaste("id", Json.parseToJsonElement("{}").jsonObject, today, null, "", text)
            .line("   ", text))
        assertEquals("Pothos cutting. stikling.app", line("{}"))
        assertEquals("Stikling af Pothos. stikling.app", line("""{"startedOn":"","firstRootOn":null}""", da = true))
        assertEquals("Pothos cutting, day 3. stikling.app", line("""{"startedOn":"2026-11-28"}"""))
        assertEquals("Pothos cutting, day 0: PON. stikling.app", line("""{"startedOn":"2027-01-01"}""", medium = "PON"))
    }

    @Test fun seedsAndFinishedBatchesUseTheirOwnWords() {
        val seed = """{"type":3,"startedOn":"2026-11-12","initialCount":10,"seedsGerminated":3}"""
        assertEquals("Pothos seeds, day 19: 3 of 10 up, soil. stikling.app", line(seed, medium = "Soil"))
        assertEquals("Frø af Pothos, dag 19: 3 af 10 er kommet op, jord. stikling.app", line(seed, medium = "Jord", da = true))
        val rooted = """{"stage":3,"startedOn":"2026-11-12","firstRootOn":"2026-11-13","finishedOn":"2026-11-30"}"""
        assertEquals("Pothos cutting: rooted in 1 day, LECA. stikling.app", line(rooted, "4 cm", "LECA"))
        assertEquals("Stikling af Pothos: slog rødder på 1 dag, LECA. stikling.app", line(rooted, "4 cm", "LECA", true))
        assertEquals("Pothos cutting: didn't make it after 10 days, water. stikling.app",
            line("""{"stage":"failed","startedOn":"2026-11-12","finishedOn":"2026-11-22"}""", medium = "Water"))
        assertEquals("Stikling af Pothos: pottet op. stikling.app", line("""{"stage":"Done"}""", da = true))
    }
}
