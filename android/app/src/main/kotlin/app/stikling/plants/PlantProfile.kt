package app.stikling.plants

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.care.CareKind
import app.stikling.core.media.MediaStore
import app.stikling.core.model.GrowingMedium
import app.stikling.core.plants.*
import app.stikling.core.storage.RecordSpace
import app.stikling.round.RoundRequest
import app.stikling.today.SubjectNames
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toLocalDateTime

@Composable
internal fun PlantProfile(
    row: PlantRow, names: SubjectNames, reader: PlantReader, media: MediaStore, space: RecordSpace, close: () -> Unit,
    onStartRound: ((RoundRequest) -> Unit)?,
) {
    var history by remember { mutableStateOf<PlantHistory?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(reader, row.plant.id, attempt) {
        failed = false
        try {
            history = withContext(Dispatchers.Default) { reader.history(row.plant.id) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }

    val locale = LocalConfiguration.current.locales[0]
    val date = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    val zone = remember { TimeZone.currentSystemDefault() }
    val unknown = stringResource(R.string.plants_unknown_date)
    val entries = history
    Column(Modifier.widthIn(max = 760.dp).fillMaxSize()) {
        TextButton(onClick = close, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text(stringResource(R.string.plants_back))
        }
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Identity(row, names, Modifier.fillMaxWidth(), profile = true) }
            if (row.active && onStartRound != null) item {
                OutlinedButton(
                    onClick = { onStartRound(RoundRequest.One(row.plant.id)) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.round_one)) }
            }
            if (row.cover != null) item {
                var picked by rememberSaveable { mutableStateOf<String?>(null) }
                val picture = row.pictures.firstOrNull { it.id == picked } ?: checkNotNull(row.cover)
                val name = names.plant(row.plant).text
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LocalPhoto(media, space, picture, name, Modifier.align(Alignment.CenterHorizontally)
                        .widthIn(max = 525.dp).fillMaxWidth()
                        .aspectRatio(1.25f), large = true)
                    Meta(picture.takenAt?.toLocalDateTime(zone)?.date?.toJavaLocalDate()?.format(date) ?: unknown)
                    picture.description?.let { Text(it) }
                    if (row.pictures.size > 1) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(row.pictures, key = { it.id }) { photo ->
                            Surface(selected = photo == picture, onClick = { picked = photo.id },
                                shape = MaterialTheme.shapes.medium,
                                border = if (photo == picture) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null) {
                                LocalPhoto(media, space, photo, name, Modifier.size(72.dp))
                            }
                        }
                    }
                }
            }
            item { Section(R.string.plants_notes) }
            row.notes?.let { item { Text(it) } }
            if (entries != null) {
                if (entries.notes.isEmpty() && row.notes == null) item { Meta(stringResource(R.string.plants_no_notes)) }
                items(entries.notes, key = { "note-" + it.id }) { note ->
                    Column {
                        Meta(note.at?.toLocalDateTime(zone)?.date?.toJavaLocalDate()?.format(date) ?: unknown)
                        Text(note.text)
                    }
                }
                item { Section(R.string.plants_care) }
                if (entries.care.isEmpty()) item { Meta(stringResource(R.string.plants_no_care)) }
                items(entries.care, key = { "care-" + it.id }) { log ->
                    Column {
                        Meta(log.day?.toJavaLocalDate()?.format(date) ?: unknown)
                        Text(listOfNotNull(
                            log.customName ?: stringResource(if (log.lookedOver) R.string.round_looked_over else careLabel(log.kind)),
                            log.moisture?.let { stringResource(R.string.plants_reading, it.toString()) },
                            log.reservoir?.let { stringResource(R.string.plants_level, it.toString()) },
                            log.feed,
                        ).joinToString(" · "), style = MaterialTheme.typography.titleMedium)
                        log.notes?.let { Text(it) }
                    }
                }
            } else if (failed) {
                item { Retry(R.string.plants_history_failed) { attempt++ } }
            } else {
                item { LinearProgressIndicator() }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Section(R.string.plants_details)
                    row.acquired?.let {
                        val acquired = try {
                            when (it.length) {
                                4 -> java.time.Year.parse(it).toString()
                                7 -> java.time.YearMonth.parse(it).format(DateTimeFormatter.ofPattern("LLLL yyyy", locale))
                                else -> java.time.LocalDate.parse(it).format(date)
                            }
                        } catch (_: java.time.format.DateTimeParseException) { unknown }
                        Fact(R.string.plants_acquired, acquired)
                    }
                    row.origin?.let { Fact(R.string.plants_origin, stringResource(originLabel(it))) }
                    row.source?.let { Fact(R.string.plants_source, it) }
                    row.medium?.let { Fact(R.string.plants_medium, stringResource(mediumLabel(it))) }
                    if (row.plant.tags.isNotEmpty()) Fact(R.string.plants_tags, row.plant.tags.joinToString(", "))
                }
            }
        }
    }
}

@Composable
private fun Section(title: Int) {
    Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HorizontalDivider()
        Text(stringResource(title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
private fun Fact(label: Int, value: String) {
    Column {
        Meta(stringResource(label))
        Text(value)
    }
}

private fun careLabel(kind: CareKind?) = when (kind) {
    CareKind.Watered -> R.string.plants_care_watered
    CareKind.Fertilised -> R.string.plants_care_fertilised
    CareKind.ToppedUp -> R.string.plants_care_topped_up
    CareKind.Flushed -> R.string.plants_care_flushed
    CareKind.Repotted -> R.string.plants_care_repotted
    CareKind.Pruned -> R.string.plants_care_pruned
    CareKind.Rotated -> R.string.plants_care_rotated
    CareKind.LeavesCleaned -> R.string.plants_care_leaves_cleaned
    CareKind.Harvested -> R.string.plants_care_harvested
    CareKind.MoistureReading -> R.string.plants_care_moisture_reading
    null -> R.string.plants_care_other
}

private fun originLabel(origin: String) = when (origin) {
    "Purchased" -> R.string.plants_origin_purchased
    "Propagated" -> R.string.plants_origin_propagated
    "GrownFromSeed" -> R.string.plants_origin_grown_from_seed
    "Gift" -> R.string.plants_origin_gift
    "Swap" -> R.string.plants_origin_swap
    else -> R.string.plants_origin_unknown
}

private fun mediumLabel(medium: GrowingMedium) = when (medium) {
    GrowingMedium.Soil -> R.string.today_medium_soil
    GrowingMedium.OrchidBark -> R.string.today_medium_orchid_bark
    GrowingMedium.Leca -> R.string.today_medium_leca
    GrowingMedium.Pon -> R.string.today_medium_pon
    GrowingMedium.Perlite -> R.string.today_medium_perlite
    GrowingMedium.Sphagnum -> R.string.today_medium_sphagnum
    GrowingMedium.Water -> R.string.today_medium_water
    GrowingMedium.CormRiser -> R.string.today_medium_corm_riser
    GrowingMedium.Other -> R.string.today_medium_other
}
