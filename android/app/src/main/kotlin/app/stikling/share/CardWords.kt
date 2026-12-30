package app.stikling.share

import android.content.Context
import app.stikling.R
import app.stikling.core.storage.webField
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.number
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

internal data class CardWords(val line: String?, val number: Int?, val caption: String?)

/** Strings the card rules read, so the rules run on the JVM without an Android runtime. */
internal class CardText(
    val string: (Int) -> String,
    val fmt: (Int, Array<out Any?>) -> String,
    val plural: (Int, Int) -> String,
    val pluralFmt: (Int, Int, Any?) -> String,
    val dateFmt: (Int, String) -> String,
)

private val JsonElement?.string: String?
    get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.field(name: String): String? = webField(name)?.string

private fun JsonObject.dateField(name: String): LocalDate? =
    field(name)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

private fun JsonObject.intField(name: String): Int =
    (webField(name) as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toIntOrNull() ?: 0

private fun JsonObject.boolField(name: String): Boolean =
    (webField(name) as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toBooleanStrictOrNull() ?: false

// --- Public interface ---

internal fun cardWords(
    context: Context,
    data: JsonObject,
    propagation: Boolean,
    today: LocalDate,
    parentName: String?,
    from: JsonObject?,
    taken: Int,
): CardWords = cardWords(data, propagation, today, parentName, from, taken, context.cardText())

internal fun daySuffix(context: Context, data: JsonObject, propagation: Boolean, day: LocalDate): String =
    daySuffix(data, propagation, day, context.cardText())

// --- Pure logic ---

internal fun cardWords(
    data: JsonObject,
    propagation: Boolean,
    today: LocalDate,
    parentName: String?,
    from: JsonObject?,
    taken: Int,
    text: CardText,
): CardWords =
    if (propagation) propagationCard(data, today, parentName, text)
    else plantCard(data, today, parentName, from, taken, text)

internal fun daySuffix(data: JsonObject, propagation: Boolean, day: LocalDate, text: CardText): String {
    val age = if (propagation) propagationDayLabel(data, day, text) else plantAge(data, day, text)
    return if (age == null) "" else " · $age"
}

// --- Shared rules ---

/** Days from start to the first sign of life, falling back to the rooting date. */
private fun daysToFirstSign(data: JsonObject): Int? {
    val type = data.field("type")
    val startedOn = data.dateField("startedOn") ?: return null
    val firstSign = if (type == "Seed") data.dateField("firstGerminatedOn") else data.dateField("firstRootOn")
    val date = firstSign ?: data.dateField("rootedOn") ?: return null
    return startedOn.daysUntil(date).coerceAtLeast(0)
}

private fun days(n: Int, text: CardText): String = text.pluralFmt(R.plurals.card_words_days, n, n)

private data class Figure(val number: Int, val caption: String)

private fun counted(value: Int, pluralRes: Int, text: CardText): Figure =
    Figure(value, text.plural(pluralRes, value))

private fun wholeMonths(from: LocalDate, to: LocalDate): Int {
    val months = (to.year - from.year) * 12 + to.month.number - from.month.number
    return if (to.day < from.day) months - 1 else months
}

private fun typeWord(type: String?, text: CardText): String = text.string(
    when (type) {
        "Cutting" -> R.string.card_words_type_cutting
        "Corm" -> R.string.card_words_type_corm
        "Offset" -> R.string.card_words_type_offset
        "Seed" -> R.string.card_words_type_seed
        "Division" -> R.string.card_words_type_division
        "AirLayer" -> R.string.card_words_type_air_layer
        "Leaf" -> R.string.card_words_type_leaf
        else -> R.string.card_words_type_other
    },
)

private fun mediumPhrase(medium: String?, text: CardText): String = when (medium) {
    "Soil" -> text.string(R.string.card_words_medium_soil)
    "OrchidBark" -> text.string(R.string.card_words_medium_orchid_bark)
    "Leca" -> text.string(R.string.card_words_medium_leca)
    "Pon" -> text.string(R.string.card_words_medium_pon)
    "Perlite" -> text.string(R.string.card_words_medium_perlite)
    "Sphagnum" -> text.string(R.string.card_words_medium_sphagnum)
    "Water" -> text.string(R.string.card_words_medium_water)
    "CormRiser" -> text.string(R.string.card_words_medium_corm_riser)
    else -> ""
}

private fun isActivePropagation(data: JsonObject): Boolean {
    val stage = data.field("stage")
    return stage != "Done" && stage != "Failed"
}

private fun capital(text: String?): String? =
    if (text.isNullOrEmpty()) null else text.replaceFirstChar { it.uppercase() }

// --- Propagation card ---

private fun propagationCard(data: JsonObject, today: LocalDate, parentName: String?, text: CardText): CardWords {
    val line = propagationLine(data, today, parentName, text)
    val figure = propagationFigure(data, today, text)
    return CardWords(line, figure?.number, figure?.caption)
}

private fun propagationLine(data: JsonObject, today: LocalDate, parentName: String?, text: CardText): String? {
    val typeName = data.field("type")
    val seed = typeName == "Seed"
    val startedOn = data.dateField("startedOn") ?: return null
    val stage = data.field("stage")
    val active = isActivePropagation(data)
    val medium = mediumPhrase(data.field("medium"), text)
    val sign = daysToFirstSign(data)
    val finishedOn = data.dateField("finishedOn")
    val ran = finishedOn?.let { startedOn.daysUntil(it).coerceAtLeast(0) }

    val type = typeWord(typeName, text)
    val origin = if (parentName == null) type
    else text.fmt(R.string.card_words_type_from_my, arrayOf(type, parentName))

    val what = if (active) {
        val first = if (seed) data.dateField("firstGerminatedOn") else data.dateField("firstRootOn")
        val started = startedOn.daysUntil(today).coerceAtLeast(0)
        when {
            first != null -> text.fmt(
                if (seed) R.string.card_words_first_seedling else R.string.card_words_first_roots,
                arrayOf(startedOn.daysUntil(first).coerceAtLeast(0), medium),
            )
            sign != null -> text.fmt(
                if (seed) R.string.card_words_came_up_in else R.string.card_words_rooted_in,
                arrayOf(days(sign, text), medium),
            )
            started == 0 -> text.fmt(R.string.card_words_started_today, arrayOf(medium))
            else -> text.fmt(R.string.card_words_day_n, arrayOf(started, medium))
        }
    } else if (sign != null) {
        val base = text.fmt(
            if (seed) R.string.card_words_came_up_in else R.string.card_words_rooted_in,
            arrayOf(days(sign, text), medium),
        )
        val pottedUp = data.intField("pottedUpCount")
        val startedCount = data.intField("initialCount") - data.intField("splitOffCount")
        when {
            pottedUp > 0 && startedCount > 1 ->
                base + text.fmt(R.string.card_words_some_potted_up, arrayOf(pottedUp, startedCount))
            stage == "Failed" -> base + text.string(R.string.card_words_it_didnt_make_it)
            else -> base
        }
    } else if (stage == "Failed") {
        if (ran != null) text.fmt(R.string.card_words_didnt_make_it_after, arrayOf(days(ran, text), medium))
        else text.fmt(R.string.card_words_didnt_make_it, arrayOf(medium))
    } else {
        if (ran != null) text.fmt(R.string.card_words_potted_up_after, arrayOf(days(ran, text), medium))
        else text.fmt(R.string.card_words_potted_up, arrayOf(medium))
    }

    return text.fmt(R.string.card_words_line, arrayOf(origin, what))
}

private fun propagationFigure(data: JsonObject, today: LocalDate, text: CardText): Figure? {
    val type = data.field("type")
    val seed = type == "Seed"
    val sign = daysToFirstSign(data)
    if (sign != null) {
        return counted(sign, if (seed) R.plurals.card_words_figure_to_come_up else R.plurals.card_words_figure_to_root, text)
    }
    if (!isActivePropagation(data)) {
        val startedOn = data.dateField("startedOn") ?: return null
        val finishedOn = data.dateField("finishedOn") ?: return null
        val ran = startedOn.daysUntil(finishedOn).coerceAtLeast(0)
        return counted(ran, if (data.field("stage") == "Done") R.plurals.card_words_figure_to_pot_up else R.plurals.card_words_figure_it_ran, text)
    }
    val startedOn = data.dateField("startedOn") ?: return null
    val started = startedOn.daysUntil(today).coerceAtLeast(0)
    return if (started == 0) null else counted(started, R.plurals.card_words_figure_so_far, text)
}

// --- Plant card ---

private fun plantCard(
    data: JsonObject,
    today: LocalDate,
    parentName: String?,
    from: JsonObject?,
    taken: Int,
    text: CardText,
): CardWords {
    val line = plantLine(data, today, parentName, from, text)
    val figure = plantFigure(data, from, taken, today, text)
    return CardWords(line, figure?.number, figure?.caption)
}

private fun inCollection(data: JsonObject): Boolean =
    data.field("status") == "Active" &&
        data.field("pottedWithPlantId") == null &&
        !data.boolField("livesElsewhere")

private fun plantLine(
    data: JsonObject,
    today: LocalDate,
    parentName: String?,
    from: JsonObject?,
    text: CardText,
): String? {
    val origin = if (parentName != null) {
        text.fmt(R.string.card_words_propagated_from_my, arrayOf(parentName))
    } else {
        when (data.field("origin")) {
            "GrownFromSeed" -> text.string(R.string.card_words_grown_from_seed)
            "Gift" -> text.string(R.string.card_words_a_gift)
            "Swap" -> text.string(R.string.card_words_from_a_swap)
            else -> null
        }
    }

    val rooted = if (from != null) {
        val sign = daysToFirstSign(from)
        if (sign != null) {
            val fromSeed = from.field("type") == "Seed"
            text.fmt(
                if (fromSeed) R.string.card_words_came_up_in else R.string.card_words_rooted_in,
                arrayOf(days(sign, text), mediumPhrase(from.field("medium"), text)),
            )
        } else null
    } else null

    val first = if (origin == null) capital(rooted)
    else if (rooted == null) origin
    else text.fmt(R.string.card_words_join, arrayOf(origin, rooted))

    val acquiredOn = data.field("acquiredOn")
    val since = if (inCollection(data) && acquiredOn != null) {
        val formatted = when (acquiredOn.length) {
            4 -> acquiredOn
            7 -> text.dateFmt(R.string.card_words_acquired_month_format, acquiredOn)
            10 -> text.dateFmt(R.string.card_words_acquired_day_format, acquiredOn)
            else -> acquiredOn
        }
        text.fmt(R.string.card_words_with_me_since, arrayOf(formatted))
    } else null

    val sentences = listOfNotNull(first, since).map { "$it." }
    return if (sentences.isEmpty()) null else sentences.joinToString(" ")
}

private fun plantFigure(
    data: JsonObject,
    from: JsonObject?,
    taken: Int,
    today: LocalDate,
    text: CardText,
): Figure? {
    if (taken > 0) {
        return Figure(taken, text.plural(R.plurals.card_words_figure_propagation, taken))
    }
    if (from != null) {
        val sign = daysToFirstSign(from)
        if (sign != null) {
            val fromSeed = from.field("type") == "Seed"
            return counted(sign, if (fromSeed) R.plurals.card_words_figure_to_come_up else R.plurals.card_words_figure_to_root, text)
        }
    }
    if (inCollection(data)) {
        val acquiredOn = data.field("acquiredOn")
        if (acquiredOn != null && acquiredOn.length == 10) {
            val start = runCatching { LocalDate.parse(acquiredOn) }.getOrNull() ?: return null
            val days = start.daysUntil(today)
            if (days < 0) return null
            val months = wholeMonths(start, today)
            return when {
                days < 60 -> counted(days, R.plurals.card_words_figure_days_with_me, text)
                months < 24 -> counted(months, R.plurals.card_words_figure_months_with_me, text)
                else -> counted(months / 12, R.plurals.card_words_figure_years_with_me, text)
            }
        }
    }
    return null
}

// --- Photo day suffix ---

private fun propagationDayLabel(data: JsonObject, day: LocalDate, text: CardText): String? {
    val startedOn = data.dateField("startedOn") ?: return null
    val days = startedOn.daysUntil(day)
    if (days < 0) return null
    return text.fmt(R.string.card_words_photo_day, arrayOf(days))
}

private fun plantAge(data: JsonObject, day: LocalDate, text: CardText): String? {
    val acquiredOn = data.field("acquiredOn") ?: return null
    if (acquiredOn.length == 4) return null
    val start = parseLooseStart(acquiredOn) ?: return null
    if (day < start) return null
    var months = (day.year - start.year) * 12 + day.month.number - start.month.number
    if (day.day < start.day) months--
    if (months < 1) {
        if (acquiredOn.length != 10) return null
        val days = start.daysUntil(day)
        return if (days == 0) text.string(R.string.card_words_age_first_day)
        else text.pluralFmt(R.plurals.card_words_age_days, days, days)
    }
    val years = months / 12
    val rest = months % 12
    return when {
        years == 0 -> text.fmt(R.string.card_words_age_months, arrayOf(rest))
        rest == 0 -> text.fmt(R.string.card_words_age_years, arrayOf(years))
        else -> text.fmt(R.string.card_words_age_years_months, arrayOf(years, rest))
    }
}

/** The first day a LooseDate covers: January 1 for a year, the 1st for a month, the day itself. */
private fun parseLooseStart(text: String): LocalDate? = runCatching {
    when (text.length) {
        4 -> LocalDate(text.toInt(), 1, 1)
        7 -> LocalDate(text.substring(0, 4).toInt(), text.substring(5, 7).toInt(), 1)
        10 -> LocalDate.parse(text)
        else -> null
    }
}.getOrNull()

// --- Android string provider ---

private fun Context.cardText(): CardText {
    val res = resources
    val locale = res.configuration.locales.get(0)
    return CardText(
        string = { id -> res.getString(id) },
        fmt = { id, args -> res.getString(id, *args) },
        plural = { id, count -> res.getQuantityString(id, count) },
        pluralFmt = { id, count, arg -> res.getQuantityString(id, count, arg) },
        dateFmt = { patternId, text ->
            val pattern = res.getString(patternId)
            formatLooseDate(pattern, text, locale)
        },
    )
}

private fun formatLooseDate(pattern: String, text: String, locale: Locale): String {
    val cal = Calendar.getInstance()
    when (text.length) {
        7 -> cal.set(text.substring(0, 4).toInt(), text.substring(5, 7).toInt() - 1, 1)
        10 -> cal.set(text.substring(0, 4).toInt(), text.substring(5, 7).toInt() - 1, text.substring(8, 10).toInt())
        else -> return text
    }
    return SimpleDateFormat(pattern, locale).format(cal.time)
}
