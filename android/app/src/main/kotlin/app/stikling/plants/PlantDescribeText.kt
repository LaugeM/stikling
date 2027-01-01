package app.stikling.plants

import android.content.res.Resources
import app.stikling.R
import app.stikling.core.care.CareKind
import app.stikling.core.care.WateringForm
import app.stikling.core.lights.RoomReadingValues
import app.stikling.core.lights.labels
import app.stikling.core.model.LooseDate
import app.stikling.core.model.ProblemSign
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.plants.*
import app.stikling.core.problems.PlantChangeKind
import app.stikling.core.today.UpdateAction
import app.stikling.core.today.UpdateTrend
import app.stikling.problems.ProblemWords
import app.stikling.propagations.potName
import app.stikling.story.StoryDates
import app.stikling.story.lines
import app.stikling.today.SubjectNames
import kotlinx.datetime.LocalDate
import java.util.Locale

/** PlantDetail.DescribeSections. Units, dates and translations are the same in preview, clipboard and chooser. */
internal fun describeSections(
    page: PlantPage, today: LocalDate, facts: PlantDescribeFacts, everyday: String?, windows: String?,
    days: Int, units: PlantFormUnits, dates: StoryDates, text: DiaryText, names: SubjectNames, r: Resources,
): List<DescribeSection> = buildList {
    fun s(id: Int, vararg args: Any) = r.getString(id, *args)
    fun addPart(part: DescribePart, vararg lines: String?) {
        val present = lines.filterNotNull().filter { it.isNotEmpty() }
        if (present.isNotEmpty()) add(DescribeSection(part, present))
    }
    val plant = page.row.plant
    val botanical = names.botanicalName(plant)
    addPart(DescribePart.Name, if (botanical == null) plant.nickname?.trim()
        else if (everyday == null) botanical else "$botanical ($everyday)")
    page.row.location?.let { addPart(DescribePart.Room, s(R.string.plant_describe_room, it)) }
    val grows = buildString {
        append(text.medium(page.row.medium ?: plant.medium))
        facts.inner?.let { append(", ").append(potName(it, units.inches, r)) }
        facts.outer?.let {
            val template = when (facts.watering) {
                "Wick" -> R.string.plant_describe_standing_wick
                "Submerged" -> R.string.plant_describe_standing_water
                else -> R.string.plant_describe_standing_in
            }
            append(". ").append(s(template, potName(it, units.inches, r)))
        }
        facts.mix?.let { append(". ").append(s(R.string.plant_describe_mix, it))
            facts.recipe?.let { recipe -> append(" (").append(recipe).append(")") } }
    }
    addPart(DescribePart.Pot, s(R.string.plant_describe_grows_in, grows))
    fun light(level: String?) = when (level) {
        "Low" -> R.string.plant_form_light_low
        "Medium" -> R.string.plant_form_light_medium
        "BrightIndirect" -> R.string.plant_form_light_bright
        "DirectSun" -> R.string.plant_form_light_direct
        else -> null
    }?.let(r::getString)
    val standing = facts.conditions?.let { standingReading(it, units, text, r) }
    addPart(DescribePart.Light, light(facts.light)?.let { s(R.string.plant_describe_light, it) },
        listOfNotNull(standing, windows).joinToString(" · "))
    val likes = listOfNotNull(light(facts.likesLight), water[facts.likesWater]?.let(r::getString),
        humidity[facts.likesHumidity]?.let(r::getString), facts.lowestC?.let { c ->
            s(R.string.plant_describe_down_to, RoomReadingValues(null, c, null).labels(units).single())
        }).joinToString(" · ")
    val rests = listOfNotNull(season[facts.season]?.let(r::getString), rest[facts.rest]?.let(r::getString)).joinToString(", ")
    listOf(likes, rests).filter(String::isNotEmpty).joinToString(". ").takeIf(String::isNotEmpty)?.let {
        addPart(DescribePart.Likes, s(R.string.plant_describe_likes, it))
    }
    val locale = Locale.forLanguageTag(dates.language)
    fun ago(day: LocalDate) = text.ago(minOf(day, today), today)
    val watered = page.lastWatering?.let {
        s(when {
            it.kind == CareKind.Watered -> R.string.plant_page_watered
            page.form == WateringForm.Reservoir -> R.string.plant_page_refilled
            else -> R.string.plant_page_topped_up
        }, ago(it.day))
    }
    val fed = page.diary.firstOrNull { day -> day.entries.any { it is DiaryCare && it.kind == CareKind.Fertilised } }
    addPart(DescribePart.Care, listOfNotNull(watered, fed?.let { s(R.string.plant_describe_fed, ago(it.day)) })
        .joinToString(", ").replaceFirstChar { it.uppercase(locale) })
    val changes = recentChanges(plant.copy(acquiredOn = facts.origin.acquired?.let(::LooseDate)), page.diary, today, days)
    if (changes.isNotEmpty()) addPart(DescribePart.Lately, s(R.string.plant_describe_lately, changes.joinToString(", ") {
        s(when (it.kind) {
            PlantChangeKind.Arrived -> R.string.plant_describe_arrived
            PlantChangeKind.Repotted -> R.string.plant_describe_repotted
            PlantChangeKind.Moved -> R.string.plant_describe_moved
        }, ago(it.day))
    }))
    val problems = ProblemWords(r)
    val words = object : DescribeWords {
        override fun title(signs: List<ProblemSign>) = problems.signs(signs)
        override fun shortDay(day: LocalDate) = text.shortDay(day)
        override fun duration(days: Int) = problems.duration(days)
        override fun trend(trend: UpdateTrend) = problems.trend(trend)
        override fun actions(did: List<UpdateAction>) = problems.actions(did.map { it.name })
        override fun problem(title: String, since: String, lasted: String) = s(R.string.plant_describe_problem, title, since, lasted)
        override fun update(day: String, what: String) = s(R.string.plant_describe_problem_update, day, what)
    }
    val trouble = PlantDescription.problemLines(facts.problems, today, words) + page.pests.filter { !it.isDeleted && it.isOpen }.map {
        s(R.string.plant_describe_pests, problems.pest(it.pest), s(R.string.plant_describe_pest_since,
            problems.status(it.status).lowercase(locale), problems.date(it.startedOn)))
    }
    addPart(DescribePart.Problems, *trouble.toTypedArray())
    addPart(DescribePart.CameFrom, *facts.origin.lines(r, dates).toTypedArray())
    facts.paid?.let { addPart(DescribePart.Price, s(R.string.plant_describe_paid, text.number(it))) }
    if (plant.tags.isNotEmpty()) addPart(DescribePart.Tags, s(R.string.plant_describe_tags, plant.tags.joinToString(", ")))
}

private val water = mapOf("DryOut" to R.string.plant_describe_water_dry, "DryPartly" to R.string.plant_describe_water_partly,
    "EvenlyMoist" to R.string.plant_describe_water_moist)
private val humidity = mapOf("Low" to R.string.plant_describe_humidity_low, "Medium" to R.string.plant_describe_humidity_medium,
    "High" to R.string.plant_describe_humidity_high)
private val season = mapOf("Summer" to R.string.plant_describe_season_summer, "Winter" to R.string.plant_describe_season_winter,
    "NoRest" to R.string.plant_describe_season_year)
private val rest = mapOf("Cooler" to R.string.plant_describe_rest_cooler, "Drier" to R.string.plant_describe_rest_drier,
    "CoolerAndDrier" to R.string.plant_describe_rest_both, "DiesBack" to R.string.plant_describe_rest_back)

internal fun standingReading(c: DescribeConditions, units: PlantFormUnits, text: DiaryText, r: Resources): String {
    // The compact line uses just the degree sign, even in Fahrenheit.
    val values = c.values.labels(units).map { if (it.endsWith(" °F") || it.endsWith(" °C")) it.dropLast(3) + "°" else it }
    return r.getString(R.string.plant_describe_conditions, values.joinToString(", "), text.shortDay(c.day))
}
