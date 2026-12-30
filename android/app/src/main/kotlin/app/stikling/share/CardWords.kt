package app.stikling.share

import android.content.Context
import app.stikling.R
import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.PropagationStage
import app.stikling.core.model.PropagationType
import app.stikling.core.storage.webField
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.number
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.format.DateTimeFormatter
import kotlinx.datetime.toJavaLocalDate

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

private fun JsonObject.intField(name: String, default: Int = 0): Int =
    (webField(name) as? JsonPrimitive)?.content?.toIntOrNull() ?: default

// Older records may use an enum number or a different casing, just as on the web.
private inline fun <reified E : Enum<E>> JsonObject.enumName(name: String, default: E): String {
    val value = (webField(name) as? JsonPrimitive)?.content?.trim() ?: return default.name
    val entries = enumValues<E>()
    return (value.toIntOrNull()?.let { entries.getOrNull(it) } ?: entries.find { it.name.equals(value, true) })?.name ?: value
}

private val JsonObject.startedCount: Int get() = intField("initialCount", 1) - intField("splitOffCount")

private fun JsonObject.boolField(name: String): Boolean =
    (webField(name) as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toBooleanStrictOrNull() ?: false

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
    val type = data.enumName("type", PropagationType.Cutting)
    val startedOn = data.dateField("startedOn") ?: return null
    val firstSign = if (type == "Seed") data.dateField("firstGerminatedOn") else data.dateField("firstRootOn")
    val date = firstSign ?: data.dateField("rootedOn") ?: return null
    return startedOn.daysUntil(date).coerceAtLeast(0)
}

private fun days(n: Int, text: CardText): String = text.pluralFmt(R.plurals.card_words_days, n, n)

private data class Figure(val number: Int, val caption: String)

private fun counted(value: Int, pluralRes: Int, text: CardText): Figure =
    Figure(value, text.plural(pluralRes, value))

internal fun wholeMonths(from: LocalDate, to: LocalDate): Int {
    val months = (to.year - from.year) * 12 + to.month.number - from.month.number
    return if (to.day < from.day) months - 1 else months
}

internal fun howStarted(typeName: String?, parentName: String?, text: CardText): String {
    val type = typeWord(typeName ?: "Cutting", text)
    return if (parentName == null) type else text.fmt(R.string.card_words_type_from_my, arrayOf(type, parentName))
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
    val stage = data.enumName("stage", PropagationStage.Started)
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
    val typeName = data.enumName("type", PropagationType.Cutting)
    val seed = typeName == "Seed"
    val startedOn = data.dateField("startedOn") ?: return null
    val stage = data.enumName("stage", PropagationStage.Started)
    val active = isActivePropagation(data)
    val medium = mediumPhrase(data.enumName("medium", GrowingMedium.Water), text)
    val sign = daysToFirstSign(data)
    val finishedOn = data.dateField("finishedOn")
    val ran = finishedOn?.let { startedOn.daysUntil(it).coerceAtLeast(0) }

    val origin = howStarted(typeName, parentName, text)

    val potted = data.intField("pottedUpCount")
    val given = data.intField("givenAwayCount")
    val failed = data.intField("failedCount")
    val total = data.startedCount
    var what: String? = if (active) {
        val first = if (seed) data.dateField("firstGerminatedOn") else data.dateField("firstRootOn")
        val started = startedOn.daysUntil(today).coerceAtLeast(0)
        when {
            first != null -> text.fmt(
                if (seed) R.string.card_words_first_seedling else R.string.card_words_first_roots,
                arrayOf<Any>(startedOn.daysUntil(first).coerceAtLeast(0), medium),
            )
            sign != null -> text.fmt(
                if (seed) R.string.card_words_came_up_in else R.string.card_words_rooted_in,
                arrayOf(days(sign, text), medium),
            )
            started == 0 -> text.fmt(R.string.card_words_started_today, arrayOf(medium))
            else -> text.fmt(R.string.card_words_day_n, arrayOf<Any>(started, medium))
        }
    } else if (sign != null) {
        val base = text.fmt(
            if (seed) R.string.card_words_came_up_in else R.string.card_words_rooted_in,
            arrayOf(days(sign, text), medium),
        )
        if (stage == "Failed") {
            if ((total > 1 || seed) && failed > 0) addSentence(base, text.fmt(R.string.card_words_some_failed, arrayOf(failed, total)))
            else base + text.string(R.string.card_words_it_didnt_make_it)
        } else base
    } else if (stage == "Failed") {
        if (ran != null) text.fmt(R.string.card_words_didnt_make_it_after, arrayOf(days(ran, text), medium))
        else text.fmt(R.string.card_words_didnt_make_it, arrayOf(medium))
    } else if (potted == 1 && total == 1) {
        if (ran != null) text.fmt(R.string.card_words_potted_up_after, arrayOf(days(ran, text), medium))
        else text.fmt(R.string.card_words_potted_up, arrayOf(medium))
    } else null

    // A finish dates the whole batch. Count each recorded outcome rather than dating the individual units.
    if (total > 1 && potted > 0 && (!active || given > 0))
        what = addSentence(what, text.fmt(R.string.card_words_some_potted_up, arrayOf(potted, total)))
    if (given > 0) {
        // The stored count includes sales, so the wording must cover every handover.
        val handover = when {
            total > 1 -> text.fmt(R.string.card_words_some_given_away, arrayOf(given, total))
            what == null && ran != null -> text.fmt(R.string.card_words_given_away_after, arrayOf(days(ran, text)))
            else -> text.string(R.string.card_words_given_away)
        }
        what = addSentence(what, handover)
        if (failed > 0 && total > 1)
            what = addSentence(what, text.fmt(R.string.card_words_some_failed, arrayOf(failed, total)))
    }
    return what?.let { text.fmt(R.string.card_words_line, arrayOf(origin, it)) }
}

private fun addSentence(first: String?, next: String): String =
    if (first == null) next else "$first. ${capital(next)}"

private fun propagationFigure(data: JsonObject, today: LocalDate, text: CardText): Figure? {
    val type = data.enumName("type", PropagationType.Cutting)
    val seed = type == "Seed"
    val sign = daysToFirstSign(data)
    if (sign != null) {
        return counted(sign, if (seed) R.plurals.card_words_figure_to_come_up else R.plurals.card_words_figure_to_root, text)
    }
    if (!isActivePropagation(data)) {
        val given = data.intField("givenAwayCount")
        if (given > 0) return Figure(given, text.string(R.string.card_words_given_away))
        val potted = data.intField("pottedUpCount")
        if (potted > 0 && data.startedCount > 1)
            return Figure(potted, text.fmt(R.string.card_words_potted_up, arrayOf("")))
        val startedOn = data.dateField("startedOn") ?: return null
        val finishedOn = data.dateField("finishedOn") ?: return null
        val ran = startedOn.daysUntil(finishedOn).coerceAtLeast(0)
        return when {
            data.enumName("stage", PropagationStage.Started) == "Failed" -> counted(ran, R.plurals.card_words_figure_it_ran, text)
            potted == 1 && data.startedCount == 1 -> counted(ran, R.plurals.card_words_figure_to_pot_up, text)
            else -> null
        }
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
    (data.field("status") ?: "Active") == "Active" &&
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

    val acquiredOn = data.field("acquiredOn")?.takeIf { parseLooseStart(it) != null }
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
    val months = wholeMonths(start, day)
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
        7 -> LocalDate.parse("$text-01")
        10 -> LocalDate.parse(text)
        else -> null
    }
}.getOrNull()

// --- Android string provider ---

internal fun Context.cardText(): CardText {
    val res = resources
    val locale = res.configuration.locales.get(0)
    return CardText(
        string = { id -> res.getString(id) },
        fmt = { id, args -> res.getString(id, *args) },
        plural = { id, count -> res.getQuantityString(id, count) },
        pluralFmt = { id, count, arg -> res.getQuantityString(id, count, arg) },
        dateFmt = { patternId, text ->
            val pattern = res.getString(patternId)
            checkNotNull(parseLooseStart(text)).toJavaLocalDate().format(DateTimeFormatter.ofPattern(pattern, locale))
        },
    )
}
