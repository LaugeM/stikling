package app.stikling.core.imports

import app.stikling.core.fields.*
import app.stikling.core.model.DotNetText
import app.stikling.core.stock.storedDecimal
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonPrimitive

enum class DateOrder { DayFirst, MonthFirst }

/** A cell is never silently discarded: unread values go back into the notes for that row. */
object ImportCells {
    private val date3 = Regex("""^([0-9]{1,4})[/.\-]([0-9]{1,2})[/.\-]([0-9]{1,4})\.?$""")
    private val date2 = Regex("""^([0-9]{1,4})[/.\-]([0-9]{1,4})$""")
    private val time = Regex("""[ T][0-9]{1,2}:[0-9]{2}.*$""")
    private val months = listOf("january januar jan", "february februar feb", "march marts mar", "april apr", "may maj", "june juni jun",
        "july juli jul", "august aug", "september sep sept", "october oktober oct okt", "november nov", "december dec")
        .flatMapIndexed { i, names -> names.split(' ').map { it to i + 1 } }.toMap()
    private fun plain(input: String) = DotNetText.trim(time.replace(DotNetText.trim(input),""))
    fun defaultOrder(languages: List<String>) =
        if (languages.firstOrNull()?.endsWith("-US",true) == true) DateOrder.MonthFirst else DateOrder.DayFirst
    fun inferOrder(values: Sequence<String>): DateOrder? {
        var day = false; var month = false
        for (v in values) {
            val p = date3.matchEntire(plain(v))?.groupValues ?: continue
            if (p[1].length == 4) continue
            day = day || p[1].toInt() > 12; month = month || p[2].toInt() > 12
        }
        return if (day == month) null else if (day) DateOrder.DayFirst else DateOrder.MonthFirst
    }
    fun date(input: String, order: DateOrder, today: LocalDate): String? {
        val text = plain(input)
        fun year(token: String): Int? {
            val n = token.toIntOrNull() ?: return null
            return when(token.length) {4 -> n; 2 -> n + if (2000+n > today.year) 1900 else 2000; else -> null}
        }
        fun make(y: Int?, m: Int?, d: Int? = null): String? {
            if (y == null || y !in 1..9999 || m == null || m !in 1..12) return null
            return runCatching { LocalDate(y,m,d ?: 1).toString().let { if (d == null) it.take(7) else it } }.getOrNull()
        }
        if (text.length == 4 && text.all { it in '0'..'9' } && text != "0000") return text
        date3.matchEntire(text)?.groupValues?.let { (_,a,b,c) ->
            return if (a.length == 4) make(a.toInt(),b.toInt(),c.toInt())
                else if (order == DateOrder.DayFirst) make(year(c),b.toInt(),a.toInt()) else make(year(c),a.toInt(),b.toInt())
        }
        date2.matchEntire(text)?.groupValues?.let { (_,a,b) ->
            return if (a.length == 4 && b.length <= 2) make(a.toInt(),b.toInt()) else if (b.length == 4 && a.length <= 2) make(b.toInt(),a.toInt()) else null
        }
        val tokens = Regex("""(?<=[0-9])(st|nd|rd|th)\b""").replace(text.lowercase(),"").split(' ','.',',','/','-')
            .filter { it.isNotEmpty() && it !in listOf("the","den","of") }
        val m = tokens.indexOfFirst { it in months }
        if (m < 0 || tokens.any { it !in months && (it.any { c -> c !in '0'..'9' } || it.toIntOrNull() == null) }) return null
        return when {
            tokens.size == 2 && tokens[1-m].length == 4 -> make(year(tokens[1-m]),months[tokens[m]])
            tokens.size == 3 && m == 0 -> make(year(tokens[2]),months[tokens[0]],tokens[1].toIntOrNull() ?: return null)
            tokens.size == 3 && m == 1 && tokens[0].length == 4 -> make(year(tokens[0]),months[tokens[1]],tokens[2].toIntOrNull() ?: return null)
            tokens.size == 3 && m == 1 -> make(year(tokens[2]),months[tokens[1]],tokens[0].toIntOrNull() ?: return null)
            else -> null
        }
    }
    fun price(input: String): String? {
        val start = input.indexOfFirst { it in '0'..'9' }
        if (start < 0 || DotNetText.trim(input.take(start)).lastOrNull() in listOf('-','−')) return null
        val number = input.substring(start,input.indexOfLast { it in '0'..'9' }+1).filterNot { it == ' ' || it == '\u00a0' || it == '\u202f' }
        if (number.any { it !in '0'..'9' && it != ',' && it != '.' }) return null
        val a = number.lastIndexOf(','); val b = number.lastIndexOf('.'); val last = maxOf(a,b)
        val fraction = last >= 0 && (minOf(a,b) >= 0 || (number.count { it == number[last] } == 1 && number.length-last-1 in 1..2))
        val digits = if (fraction) number.take(last).filter(Char::isDigit) + "." + number.drop(last+1) else number.filter(Char::isDigit)
        return runCatching { storedDecimal(JsonPrimitive(digits)) }.getOrNull()
    }
    internal fun value(table: Map<String,String>, cell: String) = table[cell.lowercase().filterNot { it in " -_" }]
}

data class OwnTarget(val name: String, val kind: FieldKind, val existingId: String? = null, val choices: List<String> = emptyList(),
                     val link: Boolean = false, val several: Boolean = false) { val id get() = existingId ?: fieldId(name) }
data class ColumnMatch(val field: Column, val own: OwnTarget? = null)

/** Headings and a user's explicit changes are different: only untouched, unrecognised headings become new custom fields. */
object ImportColumns {
    val plantGroups = listOf(listOf(Column.AboutLine,Column.Skip),
        listOf(Column.Name,Column.Number,Column.Nickname,Column.Genus,Column.Species,Column.Cultivar,Column.NameSure,Column.NameNote),
        listOf(Column.Place,Column.GotOn,Column.Origin,Column.Raised,Column.Source,Column.Price),
        listOf(Column.LastWatered,Column.LastFed,Column.LastRepotted),
        listOf(Column.HowMany,Column.PottedWith,Column.Medium,Column.Status,Column.Tags,Column.AboutIt),listOf(Column.OwnField))
    val propagationFields = listOf(Column.AboutLine,Column.Skip,Column.Name,Column.Nickname,Column.Genus,Column.Species,Column.Cultivar,
        Column.NameSure,Column.NameNote,Column.Parent,Column.StartedOn,Column.Method,Column.Medium,Column.HowMany,Column.Place,Column.AboutIt)
    private fun key(text: String) = text.lowercase().map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").split(' ').filter(String::isNotEmpty).joinToString(" ")
    private fun word(kind: ImportKind, header: String) = if (kind == ImportKind.Plants && DotNetText.trim(header) == "#") Column.Number
        else (if (kind == ImportKind.Plants) ImportWords.plants else ImportWords.propagations)[key(header)]
    private fun fixed(kind: ImportKind, headers: List<String>) = if (kind != ImportKind.Plants) null else ImportWords.exports.firstOrNull { (prefix, known) ->
        (prefix || headers.size == known.size) && headers.take(known.size) == known
    }?.second
    fun base(kind: ImportKind, headers: List<String>): List<Column> {
        val builtIn = fixed(kind,headers)
        val used = mutableSetOf<Column>()
        return headers.mapIndexed { i,h ->
            if (builtIn != null) {
                if (i >= builtIn.size) Column.AboutLine else if (h == "Name" || h == "Added") Column.Skip else word(kind,h) ?: Column.AboutLine
            } else word(kind,h)?.takeIf(used::add) ?: Column.AboutLine
        }
    }
    fun suggest(kind: ImportKind, sheet: ImportSheet, own: List<OwnFieldsPageRow>, order: DateOrder, today: LocalDate, danish: Boolean): List<ColumnMatch> {
        val names = FieldNames(danish)
        val seen = mutableListOf<String>()
        val prefix = fixed(kind,sheet.headings)
        return base(kind,sheet.headings).mapIndexed { i,f ->
            val h = sheet.headings[i]
            val name = DotNetText.trim(h).take(40).trimEnd()
            if (kind != ImportKind.Plants || f != Column.AboutLine || (if(prefix!=null) i<prefix.size else word(kind,h)!=null) ||
                name.isEmpty() || Regex("""Column [0-9]+""").matches(name) || seen.any { names.equal(it,name) }) ColumnMatch(f)
            else {
                seen += name
                val def = own.firstOrNull { names.equal(it.name.trim(),name) }
                if (def != null) ColumnMatch(Column.OwnField,OwnTarget(def.name,def.kind,def.id,def.choices,def.isLink,def.severalPicks))
                else {
                    val values = sheet.rows.mapNotNull { it[i].takeIf(String::isNotEmpty) }
                    val distinct = mutableListOf<String>()
                    for (v in values) { if(distinct.size>10) break; if(distinct.none { names.equal(it,v) }) distinct+=v }
                    val links = values.isNotEmpty() && values.all { v ->
                        val link = runCatching { FieldValues.normalize(FieldKind.Text,emptyList(),true,false,v) }.getOrNull().orEmpty()
                        Regex("""https?://[^\s/?#]+(?:[/?#][^\s]*)?""",RegexOption.IGNORE_CASE).matches(link)
                    }
                    val type = when {
                        values.isEmpty() || links -> FieldKind.Text
                        values.all { runCatching { FieldValues.normalize(FieldKind.Number,emptyList(),false,false,it) }.getOrNull()!=null } -> FieldKind.Number
                        values.all { ImportCells.date(it,order,today)?.length == 10 } -> FieldKind.Date
                        distinct.size<=10 && distinct.size<values.size -> FieldKind.Choice
                        else -> FieldKind.Text
                    }
                    ColumnMatch(Column.OwnField,OwnTarget(name,type,link=links))
                }
            }
        }
    }
    fun order(sheet: ImportSheet, matches: List<ColumnMatch>, languages: List<String>) =
        ImportReview.dateChoice(sheet,matches,ImportCells.defaultOrder(languages)).order
}
