package app.stikling.dictionary

import android.content.res.Configuration
import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import app.stikling.R
import app.stikling.core.dictionary.DictionaryBrowser
import app.stikling.core.dictionary.DictionaryGroup
import app.stikling.core.dictionary.GenusSummary
import app.stikling.core.dictionary.OwnNames
import app.stikling.core.model.displayNameOrder
import java.text.NumberFormat
import java.util.Locale

/** The words the pages of the dictionary are put together from. */
internal class DictionaryText(private val resources: Resources, private val english: Resources = resources) {
    private val language = resources.getString(R.string.today_language)
    private val numbers = NumberFormat.getIntegerInstance(Locale.forLanguageTag(if (language == "da") "da-DK" else "en-GB"))
    private val byName = displayNameOrder(language)

    // Read when a page first asks for it. It is each area's code and its name.
    private val areas by lazy {
        resources.getStringArray(R.array.dictionary_regions).associate { it.substringBefore(' ') to it.substringAfter(' ') }
    }

    fun number(count: Int): String = numbers.format(count)

    fun count(@PluralsRes plural: Int, count: Int) = resources.getQuantityString(plural, count, number(count))

    /** Such as "119 genera · 3,300 species". */
    fun counts(genera: Int, species: Int) = listOfNotNull(
        count(R.plurals.dictionary_genus, genera), if (species > 0) count(R.plurals.dictionary_species, species) else null,
    ).joinToString(" · ")

    fun group(group: DictionaryGroup) = resources.getString(label(group))

    /** What a group can be searched by: its name in the app's language and in English. */
    fun searchNames(group: DictionaryGroup) = listOf(group(group), english.getString(label(group)))

    fun genusLine(genus: GenusSummary, showFamily: Boolean) = listOfNotNull(
        genus.everyday, genus.family.takeIf { showFamily }, count(R.plurals.dictionary_species, genus.species),
        if (genus.cultivars > 0) count(R.plurals.dictionary_cultivar, genus.cultivars) else null,
    ).joinToString(" · ")

    /** The names of the areas in alphabetical order. An area this version has no name for shows its code. */
    fun areas(codes: List<String>) = codes.map { areas[it] ?: it }.sortedWith(byName)

    /** The first two areas and how many more there are, for one line in a list. */
    fun areasShort(codes: List<String>): String? {
        val names = areas(codes)
        val first = names.take(2).joinToString(", ")
        return if (names.isEmpty()) null else if (names.size <= 2) first
            else resources.getString(R.string.dictionary_range_short, first, number(names.size - 2))
    }

    companion object {
        fun icon(group: DictionaryGroup) = when (group) {
            DictionaryGroup.Aroids -> R.drawable.ic_group_aroids
            DictionaryGroup.PrayerPlants -> R.drawable.ic_group_prayer_plants
            DictionaryGroup.Begonias -> R.drawable.ic_group_begonias
            DictionaryGroup.Carnivorous -> R.drawable.ic_group_carnivorous
            DictionaryGroup.Cacti -> R.drawable.ic_group_cacti
            DictionaryGroup.Succulents -> R.drawable.ic_group_succulents
            DictionaryGroup.Orchids -> R.drawable.ic_group_orchids
            DictionaryGroup.Bromeliads -> R.drawable.ic_group_bromeliads
            DictionaryGroup.Other -> R.drawable.ic_group_other
        }

        private fun label(group: DictionaryGroup) = when (group) {
            DictionaryGroup.Aroids -> R.string.dictionary_group_aroids
            DictionaryGroup.PrayerPlants -> R.string.dictionary_group_prayer_plants
            DictionaryGroup.Begonias -> R.string.dictionary_group_begonias
            DictionaryGroup.Carnivorous -> R.string.dictionary_group_carnivorous
            DictionaryGroup.Cacti -> R.string.dictionary_group_cacti
            DictionaryGroup.Succulents -> R.string.dictionary_group_succulents
            DictionaryGroup.Orchids -> R.string.dictionary_group_orchids
            DictionaryGroup.Bromeliads -> R.string.dictionary_group_bromeliads
            DictionaryGroup.Other -> R.string.dictionary_group_other
        }
    }
}

@Composable
internal fun dictionaryText(): DictionaryText {
    val resources = LocalResources.current
    val context = LocalContext.current
    return remember(context, resources, resources.configuration.locales[0]) {
        val english = Configuration(resources.configuration).apply { setLocale(Locale.ENGLISH) }
        DictionaryText(resources, context.createConfigurationContext(english).resources)
    }
}

/** How many plants and propagations there are of [genera] together. */
internal fun OwnNames.count(genera: List<GenusSummary>) = genera.sumOf { count(it.name) }

internal fun DictionaryBrowser.ownByGroup(own: OwnNames) = DictionaryGroup.entries.associateWith { own.count(generaIn(it)) }

/** The letter a name is found under. One that starts with a sign, like a hybrid genus, is under "#". */
internal fun letterOf(name: String): Char = name.firstOrNull()?.uppercaseChar()?.takeIf { it in 'A'..'Z' } ?: '#'

/** Where each letter starts in a list that is sorted by name. */
internal fun letterStarts(names: List<String>): List<Pair<Char, Int?>> {
    val starts = names.withIndex().distinctBy { letterOf(it.value) }.associate { letterOf(it.value) to it.index }
    return "ABCDEFGHIJKLMNOPQRSTUVWXYZ#".map { it to starts[it] }
}
