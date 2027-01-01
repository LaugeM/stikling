package app.stikling.plantcare

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.BundledNames
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.model.Subject
import app.stikling.core.plantcare.PetsAnswer
import app.stikling.core.plantcare.SpeciesCare
import app.stikling.core.plantcare.SpeciesCareBook
import app.stikling.core.plantcare.fills
import app.stikling.core.plantcare.petsAnswer
import app.stikling.core.plantcare.use
import app.stikling.dictionary.rememberRead
import app.stikling.guides.openInBrowser
import app.stikling.plantform.FormUi
import java.net.URI

@Composable
internal fun rememberSpeciesCare(
    books: BundledNames = (LocalContext.current.applicationContext as StiklingApplication).names,
): SpeciesCareBook = rememberRead(books) { books.speciesCare() }.value ?: SpeciesCareBook.Empty

@Composable
internal fun ProfilePetCare(subject: Subject, book: SpeciesCareBook = rememberSpeciesCare()) {
    if (subject.genus.isNullOrBlank() || book.isEmpty) return
    val care = book.find(subject.genus, subject.species, subject.nameQualifier?.name)
    Column {
        Column(Modifier.semantics(mergeDescendants = true) {}) {
            Text(stringResource(R.string.species_care_pets), style = MaterialTheme.typography.labelLarge)
            Text(stringResource(petsAnswer(care).label()))
        }
        Source(book, care?.petsFrom)
        val people = when (care?.people) {
            "Toxic" -> R.string.species_care_people_toxic
            "NonToxic" -> R.string.species_care_people_not_toxic
            else -> null
        }
        if (people != null) {
            Text(stringResource(people))
            Source(book, care?.peopleFrom)
        }
    }
}

@StringRes
private fun PetsAnswer.label(): Int = when (this) {
    PetsAnswer.Both -> R.string.species_care_pets_both
    PetsAnswer.Neither -> R.string.species_care_pets_neither
    PetsAnswer.CatsOnly -> R.string.species_care_pets_cats_only
    PetsAnswer.DogsOnly -> R.string.species_care_pets_dogs_only
    PetsAnswer.Cats -> R.string.species_care_pets_cats
    PetsAnswer.NotCats -> R.string.species_care_pets_not_cats
    PetsAnswer.Dogs -> R.string.species_care_pets_dogs
    PetsAnswer.NotDogs -> R.string.species_care_pets_not_dogs
    PetsAnswer.Unknown -> R.string.species_care_pets_unknown
}

/** No source is requested on opening the page; only a tap launches the browser. */
@Composable
private fun Source(book: SpeciesCareBook, url: String?, from: Boolean = false) {
    if (url == null) return
    val host = remember(url) {
        runCatching { URI(url) }.getOrNull()?.takeIf {
            it.scheme.equals("https", true) || it.scheme.equals("http", true)
        }?.host
    } ?: return
    val context = LocalContext.current
    val name = book.sourceName(host.lowercase())
    val label = if (from) stringResource(R.string.species_care_from, name) else name
    TextButton(onClick = { openInBrowser(context, url) }, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(label)
    }
}

@Composable
internal fun FormCareOffer(ui: FormUi, book: SpeciesCareBook) {
    if (ui.draft.plant.genus.isNullOrBlank()) return
    val care = book.find(ui.draft) ?: return
    val offered = care.fills(ui.draft)
    if (offered.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(offerText(care, offered))
        Source(book, care.careFrom, from = true)
        OutlinedButton(onClick = { ui.update { live -> book.use(live, care, offered) } }) {
            Text(stringResource(R.string.species_care_use))
        }
    }
}

/** Labels.Offer: when only rest would be filled, say which season that rest goes with. */
@Composable
private fun offerText(care: SpeciesCare, fields: Map<String, String>): String {
    val parts = mutableListOf<String>()
    for (field in listOf("likesLight", "likesWater", "likesHumidity")) {
        valueLabel(field, fields[field])?.let { parts.add(stringResource(it).replaceFirstChar(Char::lowercaseChar)) }
    }
    if ("growingSeason" in fields || "restHow" in fields) {
        val season = valueLabel("growingSeason", care.season)?.let { stringResource(it).replaceFirstChar(Char::lowercaseChar) }
        val rest = valueLabel("restHow", fields["restHow"])?.let { stringResource(it) }
        parts.add(listOfNotNull(season, rest).joinToString(", "))
    }
    return stringResource(R.string.species_care_likes, parts.joinToString(" · "))
}

@StringRes
private fun valueLabel(field: String, value: String?): Int? = when (field to value) {
    "likesLight" to "Low" -> R.string.species_care_light_low
    "likesLight" to "Medium" -> R.string.species_care_light_medium
    "likesLight" to "BrightIndirect" -> R.string.species_care_light_bright_indirect
    "likesLight" to "DirectSun" -> R.string.species_care_light_direct_sun
    "likesWater" to "DryOut" -> R.string.species_care_water_dry_out
    "likesWater" to "DryPartly" -> R.string.species_care_water_dry_partly
    "likesWater" to "EvenlyMoist" -> R.string.species_care_water_evenly_moist
    "likesHumidity" to "Low" -> R.string.species_care_humidity_low
    "likesHumidity" to "Medium" -> R.string.species_care_humidity_medium
    "likesHumidity" to "High" -> R.string.species_care_humidity_high
    "growingSeason" to "Summer" -> R.string.species_care_season_rests_in_winter
    "growingSeason" to "Winter" -> R.string.species_care_season_rests_in_summer
    "growingSeason" to "NoRest" -> R.string.species_care_season_grows_all_year
    "restHow" to "Cooler" -> R.string.species_care_rest_cooler
    "restHow" to "Drier" -> R.string.species_care_rest_drier
    "restHow" to "CoolerAndDrier" -> R.string.species_care_rest_cooler_and_drier
    "restHow" to "DiesBack" -> R.string.species_care_rest_dies_back
    else -> null
}
