package app.stikling.plants

import app.stikling.displayFormats
import android.content.res.Resources
import app.stikling.R
import app.stikling.core.care.CareKind
import app.stikling.core.care.TimelineKind
import app.stikling.core.model.*
import app.stikling.core.plants.*
import app.stikling.core.today.HarvestUnit
import app.stikling.core.timeline.HistoryText
import app.stikling.core.text.shownDoses
import app.stikling.core.today.ProblemText
import app.stikling.core.care.WateringForm
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.format.DateTimeFormatter
import java.util.IllegalFormatException
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.toJavaLocalDate
import kotlinx.serialization.json.*

/** The words on the plant page: dates, care, and the lines the app wrote in the history. */
internal class DiaryText(private val resources: Resources, private val language: String, private val inches: Boolean = false) {
    private val locale = resources.configuration.locales[0]
    // Numbers follow the app's language, which need not be the first of the system's
    private val numberLocale = java.util.Locale.forLanguageTag(if (language == "da") "da" else "en")
    private val numbers = decimals("0.##", numberLocale)
    private val tenths = decimals("0.#", numberLocale)
    // EC and pH in a care line keep one decimal, as HistoryText.RenderCare does
    private val careReading = decimals("0.0#", numberLocale)

    private fun decimals(pattern: String, locale: java.util.Locale) =
        DecimalFormat(pattern, DecimalFormatSymbols.getInstance(locale)).apply { roundingMode = RoundingMode.HALF_UP }
    private val formats = mutableMapOf<Int, DateTimeFormatter>()

    private fun text(id: Int, vararg args: Any) = resources.getString(id, *args)

    private fun format(day: LocalDate, pattern: Int): String = day.toJavaLocalDate()
        .format(formats.getOrPut(pattern) { displayFormats.date(resources.getString(pattern), locale) })

    private val zone = java.time.ZoneId.systemDefault()

    fun entryTime(at: kotlin.time.Instant?, kind: TimelineKind?): String? {
        if (at == null || kind == TimelineKind.Created) return null
        return displayFormats.time.format(java.time.Instant.ofEpochMilli(at.toEpochMilliseconds()).atZone(zone))
    }

    fun harvestDate(day: LocalDate) = format(day, R.string.plant_harvest_date)

    fun fullDate(day: LocalDate) = format(day, R.string.plant_page_format_day_year)

    fun shortDay(day: LocalDate) = format(day, R.string.week_screen_short_day)

    fun month(day: LocalDate) = format(day, R.string.plant_page_format_month)

    /** "16 June", with the year when it isn't this one. */
    fun date(day: LocalDate, today: LocalDate) =
        format(day, if (day.year == today.year) R.string.plant_page_format_day else R.string.plant_page_format_day_year)

    /** "Today", "Yesterday" or the date, for the field where a day is chosen. */
    fun picked(day: LocalDate, today: LocalDate) = when (day.daysUntil(today)) {
        0 -> text(R.string.plant_page_today)
        1 -> text(R.string.plant_page_yesterday)
        else -> date(day, today)
    }

    fun ago(day: LocalDate, today: LocalDate): String = when (val days = day.daysUntil(today)) {
        0 -> text(R.string.today_days_ago_today)
        1 -> text(R.string.today_days_ago_yesterday)
        else -> text(R.string.plant_page_days_ago, days.toString())
    }

    fun days(count: Int): String = resources.getQuantityString(R.plurals.plant_page_days, count, count.toString())

    /** A stored number in the reader's language, or as it is when it is something else. */
    fun number(stored: String): String = stored.toBigDecimalOrNull()?.let(numbers::format) ?: stored

    fun care(kind: CareKind?, form: WateringForm): String = text(when (kind) {
        CareKind.Watered -> R.string.plants_care_watered
        CareKind.Fertilised -> R.string.plants_care_fertilised
        // Topping up a reservoir is called refilling, as on the watering screen
        CareKind.ToppedUp -> if (form == WateringForm.Reservoir) R.string.round_done_refilled else R.string.plants_care_topped_up
        CareKind.Flushed -> R.string.plants_care_flushed
        CareKind.Repotted -> R.string.plants_care_repotted
        CareKind.Pruned -> R.string.plants_care_pruned
        CareKind.Rotated -> R.string.plants_care_rotated
        CareKind.LeavesCleaned -> R.string.plants_care_leaves_cleaned
        CareKind.Harvested -> R.string.plants_care_harvested
        CareKind.MoistureReading -> R.string.plants_care_moisture_reading
        null -> R.string.plants_care_other
    })

    fun level(value: Int): String = text(when {
        value <= 0 -> R.string.plant_page_level_empty
        value <= 37 -> R.string.plant_page_level_low
        value <= 75 -> R.string.plant_page_level_half
        else -> R.string.plant_page_level_full
    })

    fun title(entry: DiaryCare, form: WateringForm): String =
        if (entry.isReservoirReading) text(R.string.plant_page_level)
        else entry.currentName ?: entry.ownName
            // An own kind that counts as nothing is stored as Rotated, which isn't what was done
            ?: if (entry.ownKindId != null && entry.kind == CareKind.Rotated) text(R.string.plant_page_care) else care(entry.kind, form)

    /** What a care entry says besides what was done, without the person's own note. */
    fun details(entry: DiaryCare): String = listOfNotNull(
        entry.moisture?.let { text(R.string.plant_page_reading, it.toString()) },
        entry.reservoirLevel?.let(::level),
        entry.harvestAmount?.let { harvest(it, entry.harvestUnit) },
        entry.feed,
        entry.waterLitres?.let(::water),
        entry.ec?.let { text(R.string.plant_page_ec, number(it)) },
        entry.ph?.let { text(R.string.plant_page_ph, number(it)) },
    ).joinToString(" · ")

    fun harvest(amount: String, unit: HarvestUnit?) = if (unit == null) number(amount) else text(R.string.plant_page_harvest, number(amount),
        text(if (unit == HarvestUnit.Pieces) R.string.plant_page_pieces else R.string.plant_page_grams))

    /** Less than a litre is shown in millilitres, as the web does. */
    fun water(litres: String): String = litres.toBigDecimalOrNull()?.let { water(it) } ?: litres

    private fun water(litres: BigDecimal) =
        if (litres < BigDecimal.ONE) "${numbers.format(litres.movePointRight(3))} ml" else "${numbers.format(litres)} L"

    fun dose(dose: CareDose): String {
        val amount = dose.amount ?: return dose.name
        return text(R.string.plant_page_dose, dose.name, rate(number(amount), dose))
    }

    /** What the amount of a dose is counted in: "ml/L", or "g per 10 L" when it isn't per one. */
    fun doseUnit(dose: CareDose): String = rate("", dose).trim()

    private fun rate(amount: String, dose: CareDose): String {
        val unit = "$amount ${unit(dose.unit, amount == "1")}".trim()
        return if (number(dose.per) == "1" && dose.perUnit == "Litres") "$unit/L"
        else text(R.string.plant_page_dose_rate, unit, number(dose.per), unit(dose.perUnit))
    }

    /** What to measure out for that much water: 5 ml per 4 L is "2.5 ml" for 2 L. Null when there is no dose. */
    fun measured(dose: CareDose, litres: String): String? {
        val per = dose.per.toBigDecimalOrNull()?.let { if (dose.perUnit == "Millilitres") it.movePointLeft(3) else it }
        if (per == null || per.signum() <= 0) return null
        val amount = (dose.amount?.toBigDecimalOrNull() ?: return null) * (litres.toBigDecimalOrNull() ?: return null)
        val shown = numbers.format(amount.divide(per, 4, RoundingMode.HALF_UP))
        return "$shown ${unit(dose.unit, shown == "1")}"
    }

    private fun unit(name: String, single: Boolean = false) = when (name) {
        "Millilitres" -> "ml"
        "Litres" -> "L"
        "Grams" -> "g"
        "Drops" -> text(if (single) R.string.plant_page_drop else R.string.plant_page_drops)
        else -> name.lowercase(locale)
    }

    fun title(entry: DiaryNote): String = text(when (entry.event) {
        TimelineEvent.PottedUp -> R.string.prop_tl_kind_potted_up
        TimelineEvent.Failed -> R.string.prop_tl_kind_failed
        TimelineEvent.GaveAway -> R.string.prop_tl_kind_gave_away
        TimelineEvent.LookedOver -> R.string.prop_tl_kind_looked_over
        TimelineEvent.Flowering -> R.string.prop_tl_kind_flowering
        TimelineEvent.Arrived -> R.string.prop_tl_kind_arrived
        TimelineEvent.Problem -> R.string.prop_tl_kind_problem
        TimelineEvent.Identified -> R.string.prop_tl_kind_identified
        TimelineEvent.NewLeaf -> R.string.prop_tl_kind_new_leaf
        TimelineEvent.Pest -> R.string.prop_tl_kind_pest
        TimelineEvent.Measured -> R.string.prop_measured
        TimelineEvent.MovedHouse -> R.string.prop_moved
        null -> when (entry.kind) {
            TimelineKind.Note -> R.string.prop_tl_kind_note
            TimelineKind.Photo -> R.string.prop_tl_kind_photo
            TimelineKind.Created -> R.string.prop_tl_kind_added
            TimelineKind.Propagated -> R.string.prop_tl_kind_propagated
            else -> R.string.prop_tl_kind_updated
        }
    })

    /** The person's own words as they are, and what the app wrote in the reader's language. */
    fun body(entry: DiaryNote): String? {
        if (entry.kind == TimelineKind.Note || entry.kind == TimelineKind.Photo) return entry.text
        if (entry.isMeasured) entry.lines.singleOrNull()?.let(::measurements)?.let { return it }
        return lines(entry.text, entry.lines, entry.kind, entry.event)
    }

    fun body(line: DiaryLine): String? = lines(line.saved, line.lines, event = line.event)

    /** The saved text is English with lengths in centimetres. [HistoryText.show] has what is shown when. */
    fun lines(
        saved: String?, lines: List<JsonObject>, kind: TimelineKind? = null, event: TimelineEvent? = null,
        render: (JsonObject) -> String? = ::line,
    ): String? = HistoryText.show(saved, lines, kind, event, language == "en", inches, render)

    private fun toInches(value: BigDecimal, perInch: String) = value.divide(BigDecimal(perInch), MathContext.DECIMAL128)

    /** `Lengths.Mm`: "12 mm" or "0.47 in". */
    fun cormSize(mm: BigDecimal) =
        if (inches) "${numbers.format(toInches(mm, "25.4"))} ${text(R.string.plant_form_unit_inch)}" else "${numbers.format(mm)} mm"

    /** `MeasureText.Length`: "34.5 cm" or "13.6 in". Inches are rounded to two decimals first, as in the web's number box. */
    private fun measured(cm: BigDecimal) =
        if (inches) "${tenths.format(toInches(cm, "2.54").setScale(2, RoundingMode.HALF_EVEN))} ${text(R.string.plant_form_unit_inch)}"
        else "${tenths.format(cm)} cm"

    fun line(line: JsonObject): String? {
        val args = (line["args"] as? JsonArray).orEmpty().map { it as? JsonObject ?: return null }
        return when (val key = line.string("key")) {
            "Care" -> care(args)
            "Measured" -> measurements(line)?.let { text(R.string.history_measured_line, it) }
            "CormSize" -> args.singleOrNull()?.number()?.let { text(R.string.history_corm_size, cormSize(it)) }
            else -> {
                val template = historyTemplates[key] ?: return null
                if (args.size != template.args.length) return null
                val values = args.mapIndexed { i, arg -> value(arg, template.args[i]) ?: return null }
                val one = template.count >= 0 && args[template.count].number()?.compareTo(BigDecimal.ONE) == 0
                try {
                    text(if (one) template.one else template.text, *values.toTypedArray())
                } catch (_: IllegalFormatException) {
                    null
                }
            }
        }
    }

    private fun value(arg: JsonObject, kind: Char): String? = when (kind) {
        'T' -> arg.string("text")
        'N' -> arg.number()?.let(numbers::format)
        'M' -> arg.string("day")?.let {
            try {
                java.time.LocalDate.parse(it).format(DateTimeFormatter.ofPattern("LLLL yyyy", locale))
            } catch (_: java.time.format.DateTimeParseException) {
                null
            }
        }
        'E' -> arg.string("enum")?.let(::label)
        'L' -> arg.string("enum")?.let(::label)?.lowercase(locale)
        'F' -> arg.string("enum")?.let(::label)?.lowerFirst()
        else -> (arg["enums"] as? JsonArray)?.mapIndexed { i, item ->
            val label = (item as? JsonPrimitive)?.contentOrNull?.let(::label) ?: return null
            if (kind == 'A' || kind == 'S' && i == 0) label else label.lowerFirst()
        }?.joinToString(", ")
    }

    private fun label(name: String): String? = historyLabels[name]?.let { text(it) }
        ?: name.removePrefix("ProblemSign.").takeIf { it != name }?.let { sign -> ProblemSign.entries.find { it.name == sign } }?.let { ProblemText.sign(it, language) }

    /** "Fertilised with Aroid feed (2 L): Silica, 0.5 ml/L · half strength", from the eight values of a care line. */
    private fun care(args: List<JsonObject>): String? {
        if (args.size != 8) return null
        var what = args[0].string("enum")?.let { label(it) ?: return null } ?: args[0].string("text") ?: return null
        args[1].number()?.let { what = text(R.string.history_care_moisture, what, numbers.format(it)) }
        args[2].string("text")?.let { what = text(R.string.history_care_with, what, it) }
        args[3].number()?.let { what = text(R.string.history_care_water, what, water(it)) }
        val products = args[4].string("text")?.let { shownDoses(it, language) }
        val note = args[5].string("text")
        if (products != null && note != null) what = text(R.string.history_care_tail_notes, what, products, note)
        else (products ?: note)?.let { what = text(R.string.history_care_tail, what, it) }
        return listOfNotNull(what,
            args[6].number()?.let { text(R.string.plant_page_ec, careReading.format(it)) },
            args[7].number()?.let { text(R.string.plant_page_ph, careReading.format(it)) },
        ).joinToString(" · ")
    }

    /** "34 cm tall, 7 leaves". Each measurement is three values: its kind, the number, and a length or a count. */
    private fun measurements(line: JsonObject): String? {
        val args = (line["args"] as? JsonArray).orEmpty().map { it as? JsonObject ?: return null }
        if (args.isEmpty() || args.size % 3 != 0) return null
        return args.chunked(3).map { (kind, value, unit) ->
            val number = value.number() ?: return null
            val shown = when (unit.string("enum")) {
                "MeasureUnit.Length" -> measured(number)
                "MeasureUnit.Count" -> tenths.format(number)
                else -> return null
            }
            when (kind.string("enum")) {
                "MeasureKind.Height" -> text(R.string.history_phrase_height, shown)
                "MeasureKind.Width" -> text(R.string.history_phrase_width, shown)
                "MeasureKind.Leaves" -> text(if (number.compareTo(BigDecimal.ONE) == 0) R.string.history_phrase_leaves_one
                    else R.string.history_phrase_leaves_other, shown)
                "MeasureKind.RootLength" -> text(R.string.history_phrase_root_length, shown)
                null -> text(R.string.history_phrase_own, kind.string("text") ?: return null, shown)
                else -> return null
            }
        }.joinToString(", ")
    }

    private fun String.lowerFirst() = replaceFirstChar { it.lowercase(locale) }
    private fun JsonObject.string(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.number() = string("number")?.toBigDecimalOrNull()

    fun origin(origin: String): String = text(when (origin) {
        "Purchased" -> R.string.plants_origin_purchased
        "Propagated" -> R.string.plants_origin_propagated
        "GrownFromSeed" -> R.string.plants_origin_grown_from_seed
        "Gift" -> R.string.plants_origin_gift
        "Swap" -> R.string.plants_origin_swap
        else -> R.string.plants_origin_unknown
    })

    fun medium(medium: GrowingMedium): String = text(historyLabels.getValue("GrowingMedium.${medium.name}"))

    fun pest(pest: Pest): String = text(historyLabels.getValue("Pest.${pest.name}"))

    fun problem(problem: Problem): String =
        ProblemText.signs(problem.knownSigns, language).ifEmpty { text(R.string.plant_page_problem) }

    /** The day a plant came, which can be a year or a month. Null when it is something else. */
    fun acquired(day: String): String? = try {
        when (day.length) {
            4 -> java.time.Year.parse(day).toString()
            7 -> java.time.YearMonth.parse(day).format(DateTimeFormatter.ofPattern("LLLL yyyy", locale))
            else -> fullDate(LocalDate.parse(day))
        }
    } catch (_: java.time.format.DateTimeParseException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}
