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
    fun inferOrder(values: Sequence<String>, today: LocalDate): DateOrder? = inspectDates(values, today).first

    /** Only a date that actually exists in one order is evidence against the other order. */
    internal fun inspectDates(values: Sequence<String>, today: LocalDate): Pair<DateOrder?, Boolean> {
        var day = false
        var month = false
        var different = false
        for (value in values) {
            val parts = date3.matchEntire(plain(value))?.groupValues ?: continue
            if (parts[1].length == 4) continue
            val first = parts[1].toInt()
            val second = parts[2].toInt()
            val y = readYear(parts[3], today) ?: continue
            val d = make(y, second, first)
            val m = make(y, first, second)
            different = different || d != m
            day = day || (d != null && m == null)
            month = month || (m != null && d == null)
        }
        val inferred = if (day == month) null else if (day) DateOrder.DayFirst else DateOrder.MonthFirst
        return inferred to (inferred == null && different)
    }
    private fun readYear(token: String, today: LocalDate): Int? {
        val n = token.toIntOrNull() ?: return null
        return when (token.length) { 4 -> n; 2 -> n + if (2000 + n > today.year) 1900 else 2000; else -> null }
    }
    private fun make(y: Int?, m: Int?, d: Int? = null): String? {
        if (y == null || y !in 1..9999 || m == null || m !in 1..12 || (d != null && d !in 1..31)) return null
        return runCatching { LocalDate(y,m,d ?: 1).toString().let { if (d == null) it.take(7) else it } }.getOrNull()
    }
    fun date(input: String, order: DateOrder, today: LocalDate): String? {
        val text = plain(input)
        fun year(token: String) = readYear(token, today)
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
    // Do not remove a sign, leading decimal, or malformed group while stripping a currency label.
    fun price(input: String): String? {
        fun digit(c: Char) = c in '0'..'9'
        fun separator(c: Char) = c == ',' || c == '.'
        val first = input.indexOfFirst(::digit)
        if (first < 0) return null
        val last = input.indexOfLast(::digit)
        var start = first
        while (start > 0 && separator(input[start - 1])) start--
        // Keep the customary "kr." and "ca." together, also without a space ("kr.50" means 50).
        // With any other word touching a leading decimal, don't guess which it belongs to.
        if (start < first && input.getOrNull(start - 1)?.isLetter() == true) {
            if (input[start] != '.' || input.take(start).takeLastWhile(Char::isLetter).lowercase() !in listOf("kr", "ca")) return null
            start++
        }
        // A negative sign, a stray separator and accounting parentheses are not currency decoration.
        fun label(text: String) = text.count { it == '+' } <= 1 && text.indices.all { i ->
            val c = text[i]
            c.isLetter() || c.category == CharCategory.CURRENCY_SYMBOL || DotNetText.isWhiteSpace(c) || c == '+' ||
                (c == '.' && i > 0 && text[i - 1].isLetter())
        }
        // In Danish ",-", ".-" or ":-" immediately after whole kroner stands for zero øre.
        val suffix = input.substring(last + 1)
        val wholeKroner = suffix.length > 1 && suffix[0] in ",.:" && suffix[1] in "-–—−"
        // After the amount a currency, a unit or a remark can follow ("kr/stk", "kr (brugt)"),
        // but not a loose separator or a trailing sign.
        val remark = DotNetText.trim(if (wholeKroner) suffix.drop(2) else suffix)
        if (!label(input.take(start)) || remark.isNotEmpty() && (remark.last() in "-–—−" ||
                !(remark[0].isLetter() || remark[0].category == CharCategory.CURRENCY_SYMBOL || remark[0] in "(/"))) return null

        val number = input.substring(start, last + 1).replace('\u00a0', ' ').replace('\u202f', ' ')
        val comma = number.lastIndexOf(',')
        val point = number.lastIndexOf('.')
        val at = maxOf(comma, point)
        val decimal = at >= 0 && (minOf(comma, point) >= 0 ||
            (number.indexOf(number[at]) == at && number.length - at - 1 in 1..2))
        // Before the dash the integer can use Danish thousands groups, but cannot have another comma or decimal.
        if (wholeKroner && (comma >= 0 || decimal)) return null
        val integer = if (decimal) number.take(at) else number
        val fraction = if (decimal) number.substring(at + 1) else ""
        if (decimal && (fraction.isEmpty() || !fraction.all(::digit) || number[at] in integer)) return null

        // Grouping is optional. When present, use one separator, 1–3 digits in
        // the first group and exactly 3 after every separator, including spaces.
        var group: Char? = null
        var width = 0
        for (c in integer) {
            if (digit(c)) width++ else {
                if (!(separator(c) || c == ' ')) return null
                if (group == null) {
                    if (width !in 1..3) return null
                    group = c
                } else if (c != group || width != 3) return null
                width = 0
            }
        }
        if (group != null && width != 3 || integer.isEmpty() && !decimal) return null
        val whole = integer.filter(::digit).ifEmpty { "0" }
        return runCatching { storedDecimal(JsonPrimitive(if (decimal) "$whole.$fraction" else whole)) }.getOrNull()
    }
    internal fun value(table: Map<String,String>, cell: String) = table[cell.lowercase().filterNot { it in " -_" }]
}

data class OwnTarget(val name: String, val kind: FieldKind, val existingId: String? = null, val choices: List<String> = emptyList(),
                     val link: Boolean = false, val several: Boolean = false, val restoring: FieldReactivation? = null) {
    val id get() = existingId ?: restoring?.id ?: fieldId(name)
}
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
    private fun OwnFieldsPageRow.target() = OwnTarget(name, kind, id, choices, isLink, severalPicks)

    /** Resolve a saved column mapping against the collection being reviewed or written.
     * A new field may have arrived in a pull. A missing, ambiguous or displaced target
     * keeps the original cell in About it rather than writing to another definition. */
    fun currentTargets(matches: List<ColumnMatch>, definitions: ImportDefinitions, danish: Boolean): List<ColumnMatch> {
        if (matches.none { it.own != null }) return matches
        val names = FieldNames(danish)
        val byId = definitions.live.associateBy { it.id }
        val used = mutableSetOf<String>()
        val keepInNotes = ColumnMatch(Column.AboutLine)
        return matches.map { match ->
            val old = match.own ?: return@map match
            val target = if (old.existingId != null) {
                byId[old.existingId]?.target() ?: return@map keepInNotes
            } else {
                val same = definitions.live.filter { names.equal(it.name, old.name) }
                when (same.size) {
                    0 -> definitions.forNewField(old, names) ?: return@map keepInNotes
                    1 -> same.single().takeIf { old.restoring == null || it.id == old.restoring.id }?.target() ?: return@map keepInNotes
                    else -> return@map keepInNotes
                }
            }
            if (used.add(target.id)) ColumnMatch(Column.OwnField, target) else keepInNotes
        }
    }

    fun suggest(kind: ImportKind, sheet: ImportSheet, own: ImportDefinitions, order: DateOrder, today: LocalDate, danish: Boolean): List<ColumnMatch> {
        val names = FieldNames(danish)
        val seen = mutableListOf<String>()
        val prefix = fixed(kind,sheet.headings)
        val suggested = base(kind,sheet.headings).mapIndexed { i,f ->
            val h = sheet.headings[i]
            val name = DotNetText.trim(h).take(40).trimEnd()
            if (kind != ImportKind.Plants || f != Column.AboutLine || (if(prefix!=null) i<prefix.size else word(kind,h)!=null) ||
                name.isEmpty() || Regex("""Column [0-9]+""").matches(name) || seen.any { names.equal(it,name) }) ColumnMatch(f)
            else {
                seen += name
                val matching = own.live.filter { names.equal(it.name, name) }
                if (matching.size > 1) ColumnMatch(Column.AboutLine)
                else if (matching.size == 1) ColumnMatch(Column.OwnField, matching.single().target())
                else {
                    val values = sheet.rows.mapNotNull { it[i].takeIf(String::isNotEmpty) }
                    val distinct = mutableListOf<String>()
                    for (v in values) { if(distinct.size>10) break; if(distinct.none { names.equal(it,v) }) distinct+=v }
                    // As the web's LooksLikeLinks: the cell itself has to be an http or https address
                    val address = Regex("""https?://[^\s/?#]+(?:[/?#][\s\S]*)?""",RegexOption.IGNORE_CASE)
                    val links = values.isNotEmpty() && values.all { address.matches(DotNetText.trim(it)) }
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
        return currentTargets(suggested, own, danish)
    }
    fun order(sheet: ImportSheet, matches: List<ColumnMatch>, languages: List<String>, today: LocalDate) =
        ImportReview.dateChoice(sheet,matches,ImportCells.defaultOrder(languages), today).order
}
