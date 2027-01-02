package app.stikling.dictionary

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.model.PlantStatus
import app.stikling.core.names.EverydayNameBook
import app.stikling.core.names.PlantNames
import app.stikling.core.dictionary.Yours
import app.stikling.core.plants.PlantReader
import app.stikling.core.plants.PlantRow
import app.stikling.core.propagations.Batch
import app.stikling.core.propagations.PropagationList
import app.stikling.core.propagations.PropagationLoader
import app.stikling.plants.DiaryText
import app.stikling.plants.Identity as PlantIdentity
import app.stikling.plants.LocalPhoto
import app.stikling.plants.Meta
import app.stikling.propagations.Identity as BatchIdentity
import app.stikling.propagations.LocalPhotos
import app.stikling.propagations.PropagationText
import app.stikling.settings.LocalUnits
import app.stikling.today.SubjectNames
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import kotlin.time.Clock

internal class PlantCardData(val row: PlantRow, names: EverydayNameBook?) {
    val called = with(row.plant) { names?.of(genus, PlantNames.speciesToLookUp(species, nameQualifier?.name), cultivar) }
}

internal class DictionaryCards(val plants: Map<String, PlantCardData>, val batches: PropagationList?)

/** One read per kind and entry, not one full collection read per card. The ordinary links remain
 * available before the pictures and card details are ready. */
@Composable
internal fun dictionaryCards(view: CollectionView, active: ActiveRecords, yours: Yours?): DictionaryCards? {
    if (yours == null || !yours.hasAnything) return null
    val app = LocalContext.current.applicationContext as StiklingApplication
    val language = stringResource(R.string.today_language)
    return rememberRead(view, active, language, yours) {
        val store = app.records.open()
        val zone = TimeZone.currentSystemDefault()
        val names = app.names.everyday(store.everydayLanguage(active, language, zone))
        val ids = (yours.plants + yours.had).mapTo(mutableSetOf()) { it.id }
        val plants = if (ids.isEmpty()) emptyList() else PlantReader(store, view.space, zone).dictionaryCards(ids, language)
        val batchIds = (yours.propagations + yours.past).mapTo(mutableSetOf()) { it.id }
        val batches = if (batchIds.isEmpty()) null else PropagationLoader(store, view.space, zone)
            .dictionaryCards(batchIds, Clock.System.todayIn(zone), language, names)
        DictionaryCards(plants.associate { it.plant.id to PlantCardData(it, names) }, batches)
    }.value
}

@Composable
internal fun PlantNameCard(view: CollectionView, card: PlantCardData, open: () -> Unit, since: String? = null) {
    val row = card.row
    val app = LocalContext.current.applicationContext as StiklingApplication
    val language = stringResource(R.string.today_language)
    val names = remember(language) { SubjectNames(app.resources) }
    val words = remember(language) { DiaryText(app.resources, language) }
    Surface(onClick = open, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.medium) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            LocalPhoto(app.media, view.space, row.cover, names.plant(row.plant).text, Modifier.size(56.dp), inRow = true, revision = view.revision)
            Column(Modifier.weight(1f)) {
                PlantIdentity(row, names, Modifier.fillMaxWidth(), showDeathDetails = true)
                if (names.botanicalUnderNickname(row.plant) == null) card.called?.let { Meta(it) }
                departure(row)?.let { Meta(it) }
                row.plant.tags.forEach { Meta(it) }
                if (row.howMany > 1) Meta("×${row.howMany}")
                row.spare?.takeIf { row.active }?.let {
                    Meta(stringResource(if (it == "CuttingsToSpare") R.string.plantlist_extra_cuttingstospare else R.string.plantlist_extra_upforswap))
                }
                row.origin?.let { Meta(words.origin(it)) }
                row.acquired?.let(words::acquired)?.let { Meta(it) }
                since?.let { Meta(it) }
            }
        }
    }
}

/** Plant.DescribeDeparture: the recipient and what was received are separate optional fields. */
@Composable
private fun departure(row: PlantRow): String? {
    val to = row.leftTo
    val what = row.leftFor
    if (to == null && what == null) return null
    return when (row.status) {
        PlantStatus.Sold -> when {
            to == null -> stringResource(R.string.history_departure_sold_for, checkNotNull(what))
            what == null -> stringResource(R.string.history_departure_sold_to, to)
            else -> stringResource(R.string.history_departure_sold_to_for, to, what)
        }
        PlantStatus.GivenAway -> when {
            to == null -> stringResource(R.string.history_departure_swapped_for, checkNotNull(what))
            what == null -> stringResource(R.string.history_departure_given_to, to)
            else -> stringResource(R.string.history_departure_given_to_swapped, to, what)
        }
        else -> null
    }
}

@Composable
internal fun BatchNameCard(view: CollectionView, row: Batch, open: () -> Unit) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val language = stringResource(R.string.today_language)
    val inches = LocalUnits.current.inches
    val words = remember(language, inches) { PropagationText(app.resources, inches) }
    val photos = remember(view.space) { LocalPhotos(app.media, view.space, TimeZone.currentSystemDefault()) }
    Surface(onClick = open, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.medium) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            row.cover?.let { photos.Show(it, row.displayName, Modifier.size(56.dp), thumbnail = true) }
            BatchIdentity(row, words, Modifier.weight(1f), compact = true)
        }
    }
}
