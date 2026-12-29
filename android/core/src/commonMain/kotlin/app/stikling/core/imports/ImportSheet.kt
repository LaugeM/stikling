package app.stikling.core.imports

import app.stikling.core.model.DotNetText
import app.stikling.core.pots.nameBasedRecordId
import kotlin.uuid.Uuid

enum class ImportKind { Plants, Propagations }

/** Row numbers include blank records, but a newline inside a quoted cell is not a new record. */
data class ImportSheet(
    val headings: List<String>,
    val rows: List<List<String>>,
    val rowNumbers: List<Int>,
    val separator: Char?,
    val fileId: String,
) {
    fun samples(column: Int) = rows.asSequence().mapNotNull { it.getOrNull(column)?.takeIf(String::isNotEmpty) }.take(2).toList()

    /**
     * The same sheet retains the same row identities across retries, filenames, encodings and restarts. [removed]
     * counts the records of this row that have been removed since, and each of those keeps its identity.
     */
    fun rowId(kind: ImportKind, row: Int, removed: Int = 0): String =
        nameBasedRecordId(Uuid.parse(fileId), kind.name + ":" + rowNumbers[row] + if (removed == 0) "" else ":$removed")

    companion object {
        const val maxBytes = 5 * 1024 * 1024
        private val separators = charArrayOf('\t', ';', ',')
        private const val high = "€\u0081‚ƒ„…†‡ˆ‰Š‹Œ\u008dŽ\u008f\u0090‘’“”•–—˜™š›œ\u009džŸ"

        /** Reads the Excel encodings that the web accepts. There is no file access in the shared module. */
        fun decode(bytes: ByteArray): String {
            require(bytes.size <= maxBytes) { "ImportFileTooBig" }
            fun b(i: Int) = bytes.getOrNull(i)?.toInt()?.and(255)
            if (b(0) == 239 && b(1) == 187 && b(2) == 191) return bytes.decodeToString(3, bytes.size)
            val little = b(0) == 255 && b(1) == 254
            if (little || (b(0) == 254 && b(1) == 255)) {
                val s = buildString {
                    var i = 2
                    while (i + 1 < bytes.size) {
                        val x = b(i)!!; val y = b(i+1)!!
                        append((if (little) x + 256*y else 256*x + y).toChar()); i += 2
                    }
                    if (i < bytes.size) append('\ufffd')
                }
                // A stream decoder substitutes one replacement character for each unpaired surrogate.
                return buildString {
                    s.forEachIndexed { i,c ->
                        val invalid = c.isHighSurrogate() && s.getOrNull(i+1)?.isLowSurrogate() != true ||
                            c.isLowSurrogate() && s.getOrNull(i-1)?.isHighSurrogate() != true
                        append(if (invalid) '\ufffd' else c)
                    }
                }
            }
            return try { bytes.decodeToString(throwOnInvalidSequence = true) }
                catch (_: CharacterCodingException) {
                    buildString(bytes.size) { for (v in bytes) { val n = v.toInt() and 255; append(if (n in 128..159) high[n-128] else n.toChar()) } }
                }
        }

        fun read(content: String, firstRowIsHeadings: Boolean = true, maxRows: Int = Int.MAX_VALUE, maxColumns: Int = Int.MAX_VALUE): ImportSheet {
            val text = content.trimStart('\ufeff')
            val delimiter = detect(text)
            val records = mutableListOf<List<String>>()
            val numbers = mutableListOf<Int>()
            var cells = mutableListOf<String>()
            val cell = StringBuilder()
            var quoted = false; var atStart = true; var pending = false; var number = 1
            fun endCell() {
                require(cells.size < maxColumns) { "SheetLimit" }
                val value = DotNetText.trim(cell.toString())
                cells += if (value.length > 1 && value[0] == '\'' && value[1] in "=+-@\t\r") DotNetText.trim(value.drop(1)) else value
                cell.clear(); atStart = true
            }
            fun endRow() {
                endCell()
                if (cells.any(String::isNotEmpty)) {
                    require(records.size < maxRows) { "SheetLimit" }
                    records += cells
                    numbers += number
                }
                cells = mutableListOf(); number++; pending = false
            }
            var i = 0
            while (i < text.length) {
                val c = text[i++]
                when {
                    quoted -> if (c != '"') cell.append(c) else if (text.getOrNull(i) == '"') { cell.append('"'); i++ } else quoted = false
                    c == '"' && atStart -> { cell.clear(); quoted = true; pending = true }
                    delimiter != null && c == delimiter -> { endCell(); pending = true }
                    c == '\r' || c == '\n' -> { if (c == '\r' && text.getOrNull(i) == '\n') i++; endRow() }
                    else -> { cell.append(c); if (!DotNetText.isWhiteSpace(c)) atStart = false; pending = true }
                }
                if (quoted && cell.isNotEmpty() && !DotNetText.isWhiteSpace(cell.last())) atStart = false
            }
            // An unterminated note can otherwise consume every following plant.
            // Reject the whole input, including complete rows before the broken cell.
            require(!quoted) { "UnclosedQuote" }
            if (pending) endRow()
            val headings = if (firstRowIsHeadings && records.isNotEmpty()) { numbers.removeAt(0); records.removeAt(0) } else emptyList()
            val width = maxOf(headings.size, records.maxOfOrNull { it.size } ?: 0)
            val columns = List(width) { col -> headings.getOrNull(col)?.takeIf(String::isNotEmpty) ?: "Column " + (col+1) }
            // A single wide record must not allocate width times height strings for an otherwise narrow sheet.
            val rows = records.map { cellsOfRow -> if (cellsOfRow.size == width) cellsOfRow else object: AbstractList<String>() {
                override val size = width
                override fun get(index: Int): String {
                    if (index !in indices) throw IndexOutOfBoundsException()
                    return cellsOfRow.getOrElse(index) { "" }
                }
            } }
            val file = nameBasedRecordId(Uuid.parse("c7aa5b21-a306-4c27-ae39-e57c946bd61b"), text)
            return ImportSheet(columns, rows, numbers, delimiter, file)
        }

        private fun detect(text: String): Char? {
            val lines = mutableListOf<IntArray>(); var counts = IntArray(3)
            var blank = true; var quoted = false; var cellStart = true
            fun end() { if (!blank) lines += counts; counts = IntArray(3); blank = true; cellStart = true }
            var i = 0
            while (i < text.length && lines.size < 10) {
                val c = text[i++]
                when {
                    quoted -> { blank = false; if (c == '"') { if (text.getOrNull(i) == '"') i++ else quoted = false } }
                    c == '"' && cellStart -> { blank = false; cellStart = false; quoted = true }
                    c == '\r' || c == '\n' -> end()
                    else -> { val index = separators.indexOf(c)
                        if (index >= 0) { counts[index]++; blank = false; cellStart = true }
                        else if (!DotNetText.isWhiteSpace(c)) { blank = false; cellStart = false }
                    }
                }
            }
            if (lines.size < 10) end()
            var score = 0; var best: Char? = null
            for (k in separators.indices) {
                val freq = lines.map { it[k] }.filter { it > 0 }.groupingBy { it }.eachCount().values.maxOrNull() ?: 0
                if (freq > score) { best = separators[k]; score = freq }
            }
            return best
        }
    }
}
