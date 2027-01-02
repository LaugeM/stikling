package app.stikling.crosses

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.core.names.NameSuggester
import app.stikling.core.names.PlantNames
import app.stikling.plantform.NameBoxes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

@Composable
internal fun LotNameFields(ui: BreedingUi, fields: JsonObject, change: (Map<String, String>) -> Unit) {
    val names by key(ui.p) {
        produceState<NameSuggester?>(null) {
            try {
                val dictionary = ui.app.names.dictionary()
                val index = ui.app.names.searchIndex(ui.session.language)
                value = withContext(Dispatchers.Default) { NameSuggester(dictionary, ui.p.lotNames(), index) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A failed lookup must still leave the three fields usable.
            }
        }
    }
    val genus = fields.word("genus")
    val species = fields.word("species")
    val cultivar = fields.word("cultivar")
    val everyday = ui.everydayNames()?.of(genus, PlantNames.speciesToLookUp(species, null), cultivar)
    NameBoxes(genus.orEmpty(), species.orEmpty(), cultivar.orEmpty(),
        everyday = everyday?.let { stringResource(R.string.wishes_name_everyday, it) },
        suggester = names, errorAt = { null }, change = change)
}
