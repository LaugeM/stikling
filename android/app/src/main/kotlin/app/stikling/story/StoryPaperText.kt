package app.stikling.story

import android.content.res.Resources
import app.stikling.R
import app.stikling.core.plants.*

internal sealed interface PaperLine {
    data class Heading(val text: String) : PaperLine
    data class Words(val text: String) : PaperLine
    /** Exactly one grid row so the lazy preview needn't load later photos. */
    data class Pictures(val photos: List<StoryPhoto>, val columns: Int) : PaperLine
}

internal fun ordinal(n: Int, da: Boolean): String = if (da) "$n." else n.toString() + when {
    n % 100 in 11..13 -> "th"
    n % 10 == 1 -> "st"
    n % 10 == 2 -> "nd"
    n % 10 == 3 -> "rd"
    else -> "th"
}

private val originLabels = mapOf("Purchased" to R.string.st_history_origin_purchased, "Gift" to R.string.st_history_origin_gift,
    "Swap" to R.string.st_history_origin_swap,"Propagated" to R.string.st_history_origin_propagated,
    "GrownFromSeed" to R.string.st_history_origin_grown_from_seed, "Unknown" to R.string.st_history_origin_unknown)
private val raisedLabels = mapOf("NurseryGrown" to R.string.st_history_raised_nursery_grown,
    "TissueCulture" to R.string.st_history_raised_tissue_culture, "Seed" to R.string.st_history_raised_seed,
    "Cutting" to R.string.st_history_raised_cutting, "WildCollected" to R.string.st_history_raised_wild_collected)
private val typeArticle = mapOf("Cutting" to R.string.plant_story_type_a_cutting, "Corm" to R.string.plant_story_type_a_corm,
    "Offset" to R.string.plant_story_type_an_offset,"Seed" to R.string.plant_story_type_a_seed,
    "Division" to R.string.plant_story_type_a_division, "AirLayer" to R.string.plant_story_type_an_air_layer,
    "Leaf" to R.string.plant_story_type_a_leaf,"Other" to R.string.plant_story_type_an_other)
private val taken = mapOf("Corm" to R.plurals.plant_story_taken_corm, "Offset" to R.plurals.plant_story_taken_pup,
    "Division" to R.plurals.plant_story_taken_division, "AirLayer" to R.plurals.plant_story_taken_air_layer,
    "Leaf" to R.plurals.plant_story_taken_leaf, "Other" to R.plurals.plant_story_taken_other)

internal fun StoryIdentity.statusLabel(r: Resources, with: String? = null): String? = when {
    inCollection -> null
    livesElsewhere -> with?.let { r.getString(R.string.st_history_status_lives_with,it) } ?: r.getString(R.string.st_history_status_not_yours)
    status == "Active" && pottedTogether -> r.getString(R.string.st_history_status_potted_with_other)
    status == "Died" -> r.getString(R.string.st_history_status_died)
    status == "Sold" -> r.getString(R.string.st_history_status_sold)
    status == "GivenAway" -> r.getString(R.string.st_history_status_given_away)
    else -> null
}

/** Preview and print use the identical projection. Prices and recipient names aren't inputs to this function. */
internal fun StoryPaper.lines(r: Resources, dates: StoryDates): List<PaperLine> = buildList {
    fun words(s: String?) { if (!s.isNullOrBlank()) add(PaperLine.Words(s)) }
    fun heading(id: Int) { add(PaperLine.Heading(r.getString(id))) }
    words(r.getString(R.string.plant_story_the_story_of))
    add(PaperLine.Heading(plant.name))
    if (plant.nickname != null) words(plant.botanical?.takeUnless { it == plant.name })
    words(this@lines.words)
    origin?.let { o ->
        heading(R.string.st_history_came_from)
        o.lines(r, dates).forEach(::words)
    }
    about?.let { heading(R.string.st_history_about_it); words(it) }
    if (photos.isNotEmpty()) {
        heading(R.string.st_history_photos)
        photoBlocks.forEach { add(PaperLine.Pictures(it, photoColumns)) }
    }
    if (notes.isNotEmpty()) {
        heading(R.string.st_history_notes)
        notes.forEach { words(dates.day(it.day)); words(it.text) }
    }
    if (given != null || children.isNotEmpty()) heading(R.string.plant_story_come_from_it)
    fun joined(parts: List<String>): String = if (parts.size < 2) parts.firstOrNull().orEmpty() else
        r.getString(R.string.st_history_list_and, parts.dropLast(1).joinToString(", "), parts.last())
    given?.let { g ->
        if (g.showsTaken) {
            val text = joined(g.taken.filter { it.second > 0 }.map { (kind,n) ->
                val res = taken[kind] ?: if (kind == "Seed") R.plurals.st_history_taken_seed else R.plurals.st_history_taken_cutting
                r.getQuantityString(res,n,n)
            })
            words(r.getQuantityString(R.plurals.plant_story_given_taken,g.rooted,text,g.rooted))
        }
        words(joined(buildList {
            if (g.givenAway > 0) add(r.getString(R.string.st_history_given_away,g.givenAway.toString()))
            if (g.sold > 0) add(r.getString(R.string.st_history_sold_count,g.sold.toString()))
        }))
        if (g.further > 0) words(r.getQuantityString(R.plurals.plant_story_grown_in_turn,g.further,g.further))
    }
    children.forEach { val status = it.statusLabel(r); words(listOfNotNull(it.name,status).joinToString(" · ")) }
}

/** Identical wording in the plant story and the opt-in origin lines of its description. */
internal fun StoryOrigin.lines(r: Resources, dates: StoryDates): List<String> = buildList {
    if (showsHow) add(listOfNotNull(r.getString(originLabels[how] ?: R.string.st_history_origin_unknown),
        raisedLabels[raised]?.let { r.getString(it) },acquired?.let { dates.loose(it) },source).joinToString(" · "))
    val type = cuttingType?.let { r.getString(typeArticle[it] ?: R.string.plant_story_type_an_other) }
    when {
        type != null && parent != null -> add(r.getString(R.string.plant_story_grown_from_type_of,type,parent))
        type != null -> add(r.getString(R.string.plant_story_grown_from_type,type))
        parent != null -> add(r.getString(R.string.plant_story_grown_from_plant,parent))
    }
    generation?.let { g -> add(r.getString(R.string.plant_story_generation_from,
        r.getString(R.string.plant_story_fact_generation, ordinal(g.number,dates.language.startsWith("da"))), g.oldest)) }
}
