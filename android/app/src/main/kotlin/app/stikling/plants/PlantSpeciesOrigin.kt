package app.stikling.plants

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.BundledNames
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.dictionary.DictionaryPage
import app.stikling.core.guides.plantGuideMatch
import app.stikling.core.model.Plant
import app.stikling.dictionary.dictionaryPath
import app.stikling.dictionary.dictionaryText
import app.stikling.dictionary.rememberRead
import app.stikling.guides.PlantGuideLink
import app.stikling.plantform.FoldRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Facts about this name, shown in the plant's About card. Both books are assets shipped with the app. */
@Composable
internal fun PlantSpeciesSection(
    plant: Plant, openDictionary: ((String) -> Unit)?,
    books: BundledNames = (LocalContext.current.applicationContext as StiklingApplication).names,
) {
    if (plant.genus.isNullOrBlank()) return
    val language = stringResource(R.string.today_language)
    var expanded by rememberSaveable(plant.id) { mutableStateOf(false) }
    var allAreas by rememberSaveable(plant.id, plant.genus, plant.species, plant.nameQualifier, language) { mutableStateOf(false) }
    // The profile only needs this plant's facts. Release the bundled region index when the card leaves.
    DisposableEffect(books) { onDispose { books.forgetRegions() } }
    // A name can be changed while this page is open. Do not display the old origin while reading the new one.
    key(books, plant.id, plant.genus, plant.species, plant.nameQualifier) {
        val match = rememberRead {
            books.regions().plantGuideMatch(plant.genus, plant.species, plant.nameQualifier?.name, books::dictionary)
        }.value
        val family = match?.origin?.family?.takeIf { it.isNotBlank() }
        val areas = match?.origin?.areas.orEmpty()
        val guide = match?.guide
        val careBook = app.stikling.plantcare.rememberSpeciesCare(books)
        if (family != null || areas.isNotEmpty() || guide != null || !careBook.isEmpty) {
            FoldRow(stringResource(R.string.group_guide_species), "", expanded, { expanded = !expanded }) {
                family?.let { OriginFamily(it, books, language, openDictionary) }
                if (areas.isNotEmpty()) OriginAreas(areas, allAreas) { allAreas = true }
                app.stikling.plantcare.ProfilePetCare(plant, careBook)
                if (guide != null) {
                    PlantGuideLink(guide, plant)
                    app.stikling.guides.GenusOutsideLinks(match.origin?.genus ?: plant.genus, guide)
                }
            }
        }
    }
}

/** As on the web the name is plain text unless its local dictionary page exists. */
@Composable
private fun OriginFamily(family: String, books: BundledNames, language: String, openDictionary: ((String) -> Unit)?) {
    val hasPage by produceState(false, books, family, language, openDictionary != null) {
        value = openDictionary != null && withContext(Dispatchers.Default) { books.pages(language).generaInFamily(family).isNotEmpty() }
    }
    val open = openDictionary?.takeIf { hasPage }
    val action = if (open == null) Modifier else Modifier.clickable(role = Role.Button) {
        open(dictionaryPath(DictionaryPage.Family(family)))
    }.heightIn(min = 48.dp)
    Column(Modifier.fillMaxWidth().then(action).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.Center) {
        Text(stringResource(R.string.plant_species_origin_family), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(family, color = if (open == null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary)
    }
}

private const val FIRST_AREAS = 6

/** Area codes are translated and sorted in the app language, not the independently selected everyday-name language. */
@Composable
private fun OriginAreas(codes: List<String>, all: Boolean, showAll: () -> Unit) {
    val text = dictionaryText()
    val areas = remember(text, codes) { text.areas(codes) }
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Text(stringResource(R.string.plant_species_origin_areas), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text((if (all) areas else areas.take(FIRST_AREAS)).joinToString(", "))
    }
    if (!all && areas.size > FIRST_AREAS) TextButton(onClick = showAll, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(text.count(R.plurals.plant_species_origin_more, areas.size - FIRST_AREAS))
    }
}
