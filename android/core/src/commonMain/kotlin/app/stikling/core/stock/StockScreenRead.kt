package app.stikling.core.stock

import app.stikling.core.today.sortName
import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.MIN_INSTANT
import app.stikling.core.storage.*
import app.stikling.core.sync.*
import app.stikling.core.model.DotNetText
import kotlinx.datetime.*
import kotlinx.serialization.json.*
import kotlin.time.Instant

enum class ShelfLevel { Have, Low, Out }

data class ShelfRow(val raw: RawRecord, val name: String, val form: SupplyForm, val level: ShelfLevel,
    val amount: String?, val countedOn: LocalDate?, val lastBought: RawRecord?, val useBy: LocalDate?,
    /** It has been bought or counted, whatever has been said of it since. */
    val hasMarks: Boolean = false)
data class ShoppingLine(val name: String, val supply: ShelfRow?, val item: RawRecord?, val entry: RawRecord?) {
    /** The record the line stands for: a purchase, a loose line, or a supply that is low or out. */
    val recordKey get() = requireNotNull(entry ?: item ?: supply?.raw).key
    val potId get() = item?.data?.idAt("potId")
}
data class ShelfView(val supplies: List<ShelfRow>, val toBuy: List<ShoppingLine>, val boughtToday: List<ShoppingLine>) {
    /** Re-read the selected line before acting on it: it may have changed since the page opened. */
    fun pending(line: ShoppingLine) = toBuy.firstOrNull { it.recordKey == line.recordKey }

    val runningLow get() = supplies.count { it.level != ShelfLevel.Have }
    val groups get() = StockKind.entries.mapNotNull { kind ->
        supplies.filter { (it.form.kind ?: StockKind.Other) == kind }.takeIf { it.isNotEmpty() }?.let { kind to it }
    }
}

fun RawRecord.liveOnShelf() = data.text("deletedAt") == null
internal fun RawRecord.time(name: String, zone: TimeZone): Instant = data.text(name)?.let {
    requireNotNull(timestamp(it, zone)) { "Unreadable stock date: $name" }
} ?: MIN_INSTANT
internal fun JsonObject.intOrNull(name: String) = webField(name)?.takeUnless { it == JsonNull }?.let {
    requireNotNull(it.jsonPrimitive.content.toIntOrNull()) { "Unreadable stock integer: $name" }
}
internal inline fun <reified E: Enum<E>> JsonObject.enumOrNull(name: String): E? =
    (webField(name) as? JsonPrimitive)?.takeIf { it.isString }?.let { DotNetEnum.parse(it.content, enumValues<E>().asList()) }
internal fun useBy(day: LocalDate?, months: Int?) = if (day == null || months == null || months !in 1..120) null
    else day.plus(months, DateTimeUnit.MONTH)

/** The exact sum of two signed decimal strings. The result is rounded only to System.Decimal's representable range. */
internal fun plusAmount(left: String, right: String): String {
    val places = maxOf(left.substringAfter('.', "").length, right.substringAfter('.', "").length)
    fun digits(s: String) = (s.removePrefix("-").substringBefore('.') + s.substringAfter('.', "").padEnd(places, '0')).trimStart('0').ifEmpty { "0" }
    val a = digits(left); val b = digits(right)
    val aLargest = a.length > b.length || a.length == b.length && a >= b
    val big = if (aLargest) a else b
    val small = (if (aLargest) b else a).padStart(big.length, '0')
    val add = left.startsWith('-') == right.startsWith('-')
    var carry = 0
    val coeff = buildString {
        for (i in big.indices.reversed()) {
            val n = big[i].digitToInt() + (if (add) small[i].digitToInt() else -small[i].digitToInt()) + carry
            append(((n + 10) % 10).digitToChar())
            carry = when { n < 0 -> -1; n >= 10 -> 1; else -> 0 }
        }
        if (carry != 0) append('1')
    }.reversed().padStart(places + 1, '0')
    val signed = if ((if (aLargest) left else right).startsWith('-')) "-" else ""
    return storedDecimal(JsonPrimitive(signed + if (places == 0) coeff else coeff.dropLast(places) + "." + coeff.takeLast(places)))!!
}

/**
 * What is there after a count, given what was bought and used [since], with a null amount where none was said.
 * "0" means the count is used up. Null means nobody knows, because it ran out but something was bought since
 * without saying how much, so what was said last stands.
 */
internal fun leftAfterCount(counted: String, since: List<Pair<StockMark?, String?>>): String? {
    fun sum(mark: StockMark) = since.filter { it.first == mark }.fold("0") { s, e -> plusAmount(s, e.second ?: "0") }
    val used = sum(StockMark.Used)
    val left = plusAmount(plusAmount(counted, sum(StockMark.Bought)), if (used.startsWith('-')) used.drop(1) else "-$used")
    return when {
        left != "0" && !left.startsWith('-') -> left
        since.any { it.first == StockMark.Bought && it.second == null } -> null
        else -> "0"
    }
}

/** What the form for a supply holds of it. The name comes from its [product], when it has one that isn't deleted. */
fun RawRecord.supplyForm(product: RawRecord?) = SupplyForm(
    product?.data?.text("name")?.let(DotNetText::trim)?.takeIf(String::isNotEmpty) ?: DotNetText.trim(data.text("name").orEmpty()),
    data.enumOrNull("kind"), data.enumOrNull("unit"), data.idAt("productId"), data.text("notes"),
    data.text("openedOn")?.let(LocalDate::parse), data.intOrNull("keepsMonths"),
)

object ShelfReader {
    /** Use the current language and unit setting to format a pot's DisplayName, never the shopping line's cached text if the pot is live. */
    fun build(supplies: List<RawRecord>, entries: List<RawRecord>, items: List<RawRecord>,
        products: List<RawRecord>, pots: List<RawRecord>, gone: Set<String>, today: LocalDate, zone: TimeZone,
        language: String, potName: (RawRecord) -> String): ShelfView {
        fun live(rows: List<RawRecord>) = rows.filter { it.liveOnShelf() }
        val product = live(products).associateBy { it.key.id }
        val pot = live(pots).associateBy { it.key.id }
        val liveEntries = live(entries).filter { it.data.idAt("usedForId") !in gone }
        val bySupply = liveEntries.groupBy { it.data.idAt("supplyId") }
        val order = compareBy<RawRecord>({ it.time("at", zone) }, { it.time("createdAt", zone) }, { it.key.id })
        val said = compareBy<RawRecord>({ it.time("createdAt", zone) }, { it.time("at", zone) }, { it.key.id })
        fun RawRecord.mark() = data.enumOrNull<StockMark>("kind")
        fun RawRecord.amount() = storedDecimal(data.webField("amount"))
        val statuses = live(supplies).distinctBy { it.key.id }.map { supply ->
            val d = supply.data
            val form = supply.supplyForm(product[d.idAt("productId")])
            val name = form.name.orEmpty()
            val known = bySupply[supply.key.id].orEmpty().filter { it.mark() != null }.sortedWith(order)
            val latest = known.filter { it.mark() != StockMark.Used }.maxWithOrNull(said)
            var level = when (latest?.mark()) {
                StockMark.RunningLow -> ShelfLevel.Low
                StockMark.Out -> ShelfLevel.Out
                StockMark.Counted -> if (latest.amount() == "0") ShelfLevel.Out else ShelfLevel.Have
                else -> ShelfLevel.Have
            }
            val i = known.indexOfLast { it.mark() == StockMark.Counted || it.mark() == StockMark.Out }
            val count = known.getOrNull(i)?.takeIf { it.mark() == StockMark.Counted && it.amount() != null }
            var countedOn = count?.time("at", zone)?.toLocalDateTime(zone)?.date
            val amount = count?.let {
                val left = leftAfterCount(it.amount()!!, known.drop(i + 1).map { e -> e.mark() to e.amount() })
                if (left == null) countedOn = null
                if (left == "0") level = ShelfLevel.Out
                left
            }
            ShelfRow(supply, name, form, level, amount, countedOn,
                known.lastOrNull { it.mark() == StockMark.Bought }, useBy(form.openedOn, form.keepsMonths),
                hasMarks = known.any { it.mark() == StockMark.Bought || it.mark() == StockMark.Counted })
        }.sortedWith(compareBy({ it.name.sortName(language) }, { it.raw.key.id }))
        val byId = statuses.associateBy { it.raw.key.id }
        val loose = live(items)
        fun looseLine(item: RawRecord) = ShoppingLine(pot[item.data.idAt("potId")]?.let(potName) ?: item.data.text("text").orEmpty(), null, item, null)
        val buy = statuses.filter { it.level != ShelfLevel.Have }.sortedBy { it.level != ShelfLevel.Out }
            .map { ShoppingLine(it.name, it, null, null) } + loose.filter { it.data.text("boughtAt") == null }
            .sortedWith(compareByDescending<RawRecord> { it.time("createdAt", zone) }.thenBy { it.key.id }).map(::looseLine)
        val bought = buildList {
            for ((id, history) in bySupply) {
                val s = byId[id] ?: continue
                for (e in history) if (e.mark() == StockMark.Bought && e.time("at", zone).toLocalDateTime(zone).date == today)
                    add(e.time("at", zone) to ShoppingLine(s.name, s, null, e))
            }
            for (item in loose.filter { it.data.text("boughtAt") != null }) {
                val t = item.time("boughtAt", zone)
                if (t.toLocalDateTime(zone).date == today) add(t to looseLine(item))
            }
        }.sortedByDescending { it.first }.map { it.second }
        return ShelfView(statuses, buy, bought)
    }
}
