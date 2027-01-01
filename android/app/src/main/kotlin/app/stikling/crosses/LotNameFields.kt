package app.stikling.crosses

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import app.stikling.core.names.NameSuggester
import app.stikling.plantform.NameBoxes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

@Composable
internal fun LotNameFields(ui: BreedingUi, fields: JsonObject, change: (Map<String, String>) -> Unit) {
    val names by key(ui.session) {
        produceState<NameSuggester?>(null) {
            try {
                val dictionary = ui.app.names.dictionary()
                val index = ui.app.names.searchIndex(ui.session.language)
                value = withContext(Dispatchers.Default) { NameSuggester(dictionary, ui.session.lotNames(), index) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A failed lookup must still leave the three fields usable.
            }
        }
    }
    NameBoxes(fields.word("genus").orEmpty(), fields.word("species").orEmpty(), fields.word("cultivar").orEmpty(),
        suggester = names, errorAt = { null }, change = change)
}
