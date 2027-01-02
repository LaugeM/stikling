package app.stikling.speciesfacts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.Announced
import app.stikling.FormSheet
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.careintervals.CareIntervalTexts
import app.stikling.core.settings.EverydayNameLanguage
import app.stikling.core.speciesfacts.FactName
import app.stikling.core.speciesfacts.SpeciesFacts
import app.stikling.dictionary.rememberRead
import app.stikling.guides.openInBrowser
import app.stikling.pots.PotsText
import app.stikling.problems.Body
import app.stikling.problems.Muted
import app.stikling.settings.LocalUnits

/** Only the local names are read here. Both screens use the same request, and only after a tap. */
@Composable
internal fun SpeciesFactsLink(
    owner: String, genus: String?, species: String?, cultivar: String?, qualifier: String? = null,
) {
    if (genus.isNullOrBlank()) return
    val app = LocalContext.current.applicationContext as StiklingApplication
    val appLanguage = stringResource(R.string.today_language)
    val settings by app.look.state.collectAsStateWithLifecycle()
    val language = when (settings.everydayNames) {
        EverydayNameLanguage.Danish -> "da"
        EverydayNameLanguage.English -> "en"
        null -> appLanguage
    }
    val book = rememberRead(app.names) { app.names.dictionary() }.value ?: return
    val name = remember(book, genus, species, qualifier) { FactName.of(book, genus, species, qualifier) } ?: return
    key(owner, name.genus, name.species, cultivar) {
        FactsControl(name, cultivar, language)
    }
}

@Composable
internal fun FactsControl(
    name: FactName, cultivar: String?, language: String,
    load: suspend (FactName, String) -> FactsAnswer = { n, l -> fetchSpeciesFacts(n, l) },
) {
    var open by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { open = true }, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(if (name.species == null) R.string.species_facts_about_genus else R.string.species_facts_about_species))
    }
    if (open) {
        FormSheet(close = { open = false }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(name.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                // A late response cannot appear under a different name/language, even during recomposition.
                key(name.genus, name.species, language) {
                    var attempt by remember { mutableIntStateOf(0) }
                    val result by produceState<FactsAnswer?>(null, attempt) {
                        value = null
                        value = load(name, language)
                    }
                    val answer = result
                    val message = when (answer) {
                        null -> R.string.loading
                        FactsAnswer.Offline -> R.string.species_facts_offline
                        FactsAnswer.Failed -> R.string.species_facts_failed
                        is FactsAnswer.Found -> R.string.species_facts_nothing.takeIf {
                            answer.body.summary == null && answer.body.facts == null
                        }
                    }
                    Announced { if (message != null) Muted(stringResource(message)) }
                    if (answer is FactsAnswer.Found && message == null) FactsBody(answer.body, language, cultivar)
                    if (answer == FactsAnswer.Offline || answer == FactsAnswer.Failed) {
                        TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.plants_retry)) }
                    }
                }
                TextButton(onClick = { open = false }) { Text(stringResource(R.string.act_close)) }
            }
        }
    }
}

@Composable
private fun FactsBody(answer: SpeciesFacts, requestedLanguage: String, cultivar: String?) {
    answer.summary?.let { wiki ->
        // Text, not HTML; TalkBack can read the original English when there was no Danish article.
        Text(buildAnnotatedString {
            withStyle(SpanStyle(localeList = LocaleList(Locale(wiki.language)))) { append(wiki.text) }
        }, style = MaterialTheme.typography.bodyLarge)
        if (wiki.language != requestedLanguage) Muted(stringResource(R.string.species_facts_in_english))
    }
    answer.facts?.let { facts ->
        val uiLanguage = stringResource(R.string.today_language)
        val locale = CareIntervalTexts.locale(uiLanguage)
        val resources = LocalResources.current
        val inches = LocalUnits.current.inches
        val lengths = remember(resources, uiLanguage, inches) { PotsText(resources, uiLanguage == "da", inches) }
        facts.maxHeightCm?.let { h -> FactText(R.string.species_facts_height,
            stringResource(R.string.species_facts_height_up_to, lengths.cm(h.toString()))) }
        if (facts.bloomMonths.isNotEmpty()) FactText(R.string.species_facts_bloom,
            facts.bloomMonths.joinToString(", ") { CareIntervalTexts.monthName(it, locale) })
        val habit = when (facts.growthHabit) {
            "Tree" -> R.string.species_facts_habit_tree
            "Shrub" -> R.string.species_facts_habit_shrub
            "Subshrub" -> R.string.species_facts_habit_subshrub
            "Vine" -> R.string.species_facts_habit_vine
            "Forb/herb" -> R.string.species_facts_habit_herb
            else -> null
        }
        if (habit != null) FactText(R.string.species_facts_habit, stringResource(habit))
    }
    if (!cultivar.isNullOrBlank()) Muted(stringResource(R.string.species_facts_cultivar_note, cultivar))
    answer.summary?.let { Credit(stringResource(R.string.species_facts_wikipedia_credit), creditAddress(it.pageUrl, true)) }
    answer.facts?.let { facts ->
        Credit(stringResource(R.string.species_facts_trefle_credit), "https://trefle.io/")
        for (source in facts.sources) Credit(source.name, creditAddress(source.url, false))
    }
}

@Composable
private fun FactText(label: Int, value: String) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Muted(stringResource(label))
        Body(value)
    }
}

@Composable
private fun Credit(label: String, url: String?) {
    if (url == null) return Muted(label)
    val context = LocalContext.current
    val hint = stringResource(R.string.outside_open_in_browser)
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = hint) { openInBrowser(context, url) }
        .heightIn(min = 48.dp), verticalArrangement = Arrangement.Center) {
        Text(label, color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline,
            style = MaterialTheme.typography.bodyMedium)
    }
}
