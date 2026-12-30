package app.stikling.catalogueprint

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.dictionary.PageList
import app.stikling.rememberKeptListState
import androidx.compose.foundation.lazy.items
import app.stikling.R
import app.stikling.RecordsPage
import app.stikling.StiklingApplication
import app.stikling.core.catalogueprint.*
import app.stikling.core.model.Plant
import androidx.compose.runtime.saveable.Saver
import kotlinx.serialization.json.Json
import app.stikling.core.model.displayNameOrder
import app.stikling.core.model.Place
import app.stikling.core.model.PlantStatus
import app.stikling.core.model.RecordReader
import app.stikling.core.money.showMoney
import app.stikling.core.plants.PlantPicture
import app.stikling.core.settings.DateStyle
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.webField
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.latestSettings
import app.stikling.core.today.Places
import app.stikling.plants.LocalPhoto
import app.stikling.problems.BackButton
import app.stikling.problems.Chips
import app.stikling.problems.CheckRow
import app.stikling.problems.Label
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Title
import app.stikling.story.StoryDates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.time.Clock

/** What the screen has read from the store, so the builder and the print stay on the same records. */
private data class CatalogueData(
    val plants: List<CataloguePlant>,
    val places: Places,
    val photoDescriptions: Map<String, String>,
    val referenceIds: Set<String>,
    val dates: StoryDates,
)

private fun JsonObject.textOrNull(name: String): String? =
    (webField(name) as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }

private fun JsonObject.flagOrFalse(name: String): Boolean =
    (webField(name) as? JsonPrimitive)?.contentOrNull?.equals("true", ignoreCase = true) == true

private fun JsonObject.deleted(): Boolean =
    webField("deletedAt")?.let { it != JsonNull } == true

private fun readPlant(plant: Plant, data: JsonObject): CataloguePlant {
    return CataloguePlant(
        id = plant.id,
        nickname = plant.nickname,
        genus = plant.genus,
        species = plant.species,
        cultivar = plant.cultivar,
        nameQualifier = plant.nameQualifier,
        nameNote = plant.nameNote,
        placeId = plant.placeId,
        status = plant.status,
        statusSince = data.textOrNull("statusSince")?.let {
            try { LocalDate.parse(it) } catch (_: IllegalArgumentException) { null }
        },
        pottedWithPlantId = plant.pottedWithPlantId,
        livesElsewhere = plant.livesElsewhere,
        collectionNumber = data.textOrNull("collectionNumber"),
        acquiredOn = plant.acquiredOn?.text,
        pricePaid = (data.webField("pricePaid") as? JsonPrimitive)?.contentOrNull
            ?.trim()?.toBigDecimalOrNull()?.takeIf { it.signum() >= 0 }?.toPlainString(),
        coverPhotoId = guid(data.textOrNull("coverPhotoId")),
        isDeleted = data.deleted(),
    )
}

private suspend fun loadCatalogue(app: StiklingApplication, space: RecordSpace, language: String): CatalogueData {
    val store = app.records.open()
    val zone = TimeZone.currentSystemDefault()
    val reader = RecordReader(zone)
    val plantRecords = store.list(space, RecordKinds.plants.name)
    val placeRecords = store.list(space, RecordKinds.places.name)
    val photoRecords = store.list(space, RecordKinds.photos.name)

    val plants = plantRecords.mapNotNull { record ->
        try { reader.decode<Plant>(record.data)?.let { readPlant(it, record.data) } } catch (_: Exception) { null }
    }
    val placeList = placeRecords.mapNotNull { record ->
        try { reader.decode<Place>(record.data, keepMerges = true) } catch (_: IllegalArgumentException) { null }
    }
    val photoDescriptions = mutableMapOf<String, String>()
    val referenceIds = mutableSetOf<String>()
    for (record in photoRecords) {
        val data = record.data
        if (data.deleted() || data.flagOrFalse("isReference")) referenceIds.add(record.key.id)
        if (!data.deleted()) {
            data.textOrNull("description")?.let { photoDescriptions[record.key.id] = it }
        }
    }
    val person = app.sync.state.value.active?.person
    val settings = if (person != null) store.latestSettings(person, zone)?.data else null
    val dates = StoryDates.fromSettings(language, settings)
    return CatalogueData(plants, Places(placeList), photoDescriptions, referenceIds, dates)
}

/** Open from More or from a room. This is a private paper draft, not an edit of any plant. */
@Composable
internal fun CatalogueScreen(
    collection: CollectionView, active: ActiveRecords, roomId: String?, parent: Int,
    back: () -> Unit, addPlant: () -> Unit,
) = RecordsPage(active) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val language = stringResource(R.string.today_language)
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val androidContext = LocalContext.current

    var data by remember { mutableStateOf<CatalogueData?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }

    val space = collection.space
    val canPrint = { app.sync.state.value.active == active && active.space == space }

    LaunchedEffect(space, collection.revision, language, attempt) {
        try {
            if (!canPrint()) return@LaunchedEffect
            val loaded = withContext(Dispatchers.IO) { loadCatalogue(app, space, language) }
            if (canPrint()) { data = loaded; failed = false }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (canPrint()) { failed = true; data = null } }
    }

    // The room in the address is only the starting point. After that, what is picked here stands.
    var choices by rememberSaveable(space.id, stateSaver = Saver<CatalogueChoices, String>(
        save = { Json.encodeToString(it) }, restore = { Json.decodeFromString<CatalogueChoices>(it) },
    )) { mutableStateOf(CatalogueChoices(roomId = roomId)) }

    val words = CatalogueWords(
        title = stringResource(R.string.catalogueprint_page_title),
        noRoom = stringResource(R.string.catalogueprint_no_room),
        noGenus = stringResource(R.string.catalogueprint_no_genus),
        goneGroup = stringResource(R.string.catalogueprint_gone_group),
        nameUnknown = stringResource(R.string.catalogueprint_name_unknown),
        nameNone = stringResource(R.string.catalogueprint_name_none),
    )

    val loaded = data
    val view = remember(loaded, choices, language) {
        loaded?.let {
            CatalogueBuilder.build(
                it.plants, it.places,
                photoDescription = { id -> it.photoDescriptions[id] },
                referenceIds = it.referenceIds,
                choices = choices,
                words = words,
                language = language,
            )
        }
    }

    val dates = loaded?.dates ?: StoryDates(language, DateStyle.DayFirst)
    val today = remember { Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date }

    // The paper lines, shared by the preview and the print adapter.
    val paperLines = remember(view, choices, dates, language, today) {
        view?.let { v -> paperLines(v, choices, dates, language, resources, today) }
    }

    var preparing by remember { mutableStateOf(false) }
    var printFailed by remember { mutableStateOf(false) }
    var reviewNeeded by remember { mutableStateOf(false) }

    val startPrint = LocalCataloguePrint.current

    val printAction: () -> Unit = {
        val currentView = view
        val currentLines = paperLines
        if (!preparing && canPrint() && currentView != null && currentLines != null) {
            preparing = true; printFailed = false; reviewNeeded = false
            val atPress = choices
            val stillChosen = { canPrint() && choices == atPress }
            scope.launch {
                try {
                    // Re-read live data and compare before printing, so a sync or edit
                    // during preparation never silently changes the paper.
                    val live = withContext(Dispatchers.IO) { loadCatalogue(app, space, language) }
                    val liveView = CatalogueBuilder.build(
                        live.plants, live.places,
                        photoDescription = { id -> live.photoDescriptions[id] },
                        referenceIds = live.referenceIds,
                        choices = atPress,
                        words = words,
                        language = language,
                    )
                    val liveLines = paperLines(liveView, atPress, live.dates, language, resources, today)
                    if (!canPrint()) return@launch
                    if (liveLines != currentLines || !stillChosen()) {
                        reviewNeeded = true
                        data = live
                    } else {
                        val title = currentView.title
                        val adapter = CataloguePrint(
                            androidContext.applicationContext, title, currentLines,
                            app.media, space, canPrint,
                            stillReviewed = {
                                canPrint() && stillChosen() &&
                                    withContext(Dispatchers.IO) {
                                        val again = loadCatalogue(app, space, language)
                                        val againView = CatalogueBuilder.build(
                                            again.plants, again.places,
                                            photoDescription = { id -> again.photoDescriptions[id] },
                                            referenceIds = again.referenceIds,
                                            choices = atPress, words = words, language = language,
                                        )
                                        paperLines(againView, atPress, again.dates, language, resources, today) == currentLines
                                    }
                            },
                            changedMessage = resources.getString(R.string.catalogueprint_print_changed),
                        )
                        startPrint(androidContext, title, adapter)
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { printFailed = true }
                finally { preparing = false }
            }
        }
    }

    PageList("catalogue-preview", rememberKeptListState(space.id, ready = loaded != null)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                BackButton(
                    label = if (roomId != null) {
                        loaded?.places?.find(roomId)?.name ?: stringResource(R.string.rooms_title)
                    } else {
                        stringResource(parent)
                    },
                    onClick = back,
                )
                Title(stringResource(R.string.catalogueprint_heading))
                Muted(stringResource(R.string.catalogueprint_intro))

                if (failed) {
                    Muted(stringResource(R.string.catalogueprint_print_failed))
                    PrimaryButton(stringResource(R.string.ci_try_again), enabled = true, onClick = { attempt++ })
                } else if (loaded == null) {
                    Muted(stringResource(R.string.st_history_loading))
                } else {
                    // Options
                    Panel {
                        Label(stringResource(R.string.catalogueprint_options_label))
                        Label(stringResource(R.string.catalogueprint_which_plants))
                        val scope = loaded.places.roomOf(choices.roomId)
                        val rooms = remember(loaded.places, scope) {
                            (loaded.places.currentRooms + listOfNotNull(scope)).distinctBy { it.id }
                                .sortedWith(compareBy(displayNameOrder(language)) { it.name })
                        }
                        Chips(
                            options = listOf(null to stringResource(R.string.catalogueprint_whole_collection)) +
                                rooms.map { it.id to it.name },
                            picked = { scope?.id == it },
                            onPick = { choices = choices.copy(roomId = it) },
                        )
                        Label(stringResource(R.string.catalogueprint_group_by))
                        Chips(
                            options = listOf(
                                CatalogueGrouping.Room to stringResource(R.string.catalogueprint_group_room),
                                CatalogueGrouping.Genus to stringResource(R.string.catalogueprint_group_genus),
                            ),
                            picked = { choices.grouping == it },
                            onPick = { choices = choices.copy(grouping = it) },
                        )
                        Label(stringResource(R.string.catalogueprint_columns))
                        CheckRow(stringResource(R.string.catalogueprint_column_photo), choices.showPhoto, { choices = choices.copy(showPhoto = it) })
                        CheckRow(stringResource(R.string.catalogueprint_column_number), choices.showNumber, { choices = choices.copy(showNumber = it) })
                        CheckRow(stringResource(R.string.catalogueprint_column_botanical), choices.showBotanical, { choices = choices.copy(showBotanical = it) })
                        CheckRow(stringResource(R.string.catalogueprint_column_room), choices.showRoom, { choices = choices.copy(showRoom = it) })
                        CheckRow(stringResource(R.string.catalogueprint_column_received), choices.showReceived, { choices = choices.copy(showReceived = it) })
                        CheckRow(stringResource(R.string.catalogueprint_column_price), choices.showPrice, { choices = choices.copy(showPrice = it) })
                        CheckRow(stringResource(R.string.catalogueprint_include_gone), choices.includeGone, { choices = choices.copy(includeGone = it) })
                    }

                    if (view == null || view.count == 0) {
                        // Empty states
                        if (view != null && view.goneLeftOut > 0) {
                            Muted(stringResource(R.string.catalogueprint_empty_only_gone))
                            Muted(pluralStringResource(R.plurals.catalogueprint_gone_left_out, view.goneLeftOut, view.goneLeftOut))
                        } else if (choices.roomId == null) {
                            Muted(stringResource(R.string.catalogueprint_empty_all))
                            if (active.canEdit) {
                                PrimaryButton(stringResource(R.string.catalogueprint_add_plant), enabled = true, onClick = addPlant)
                            }
                        } else {
                            Muted(stringResource(R.string.catalogueprint_empty_room))
                        }
                    } else {
                        PrimaryButton(
                            stringResource(R.string.catalogueprint_print),
                            enabled = !preparing,
                            onClick = printAction,
                        )
                        if (preparing) Muted(stringResource(R.string.catalogueprint_preparing))
                        if (printFailed) Muted(stringResource(R.string.catalogueprint_print_failed))
                        if (reviewNeeded) Muted(stringResource(R.string.catalogueprint_print_changed))
                        Label(stringResource(R.string.catalogueprint_paper_label))
                    }
                }
            }
        }
        if (view != null && view.count > 0) items(paperLines.orEmpty()) { line ->
            Column(Modifier.fillMaxWidth().background(Color.White).padding(12.dp)) {
                when (line) {
                    is CataloguePaperLine.Title -> {
                        Text(line.title, color = Color.Black,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() })
                        Text(line.countLine, color = Color.Black, style = MaterialTheme.typography.bodySmall)
                        line.goneLine?.let { Text(it, color = Color.Black, style = MaterialTheme.typography.bodySmall) }
                    }
                    is CataloguePaperLine.GroupHeading -> {
                        Text(line.text, color = Color.Black,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() })
                    }
                    is CataloguePaperLine.Row -> {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            if (choices.showPhoto && line.photoId != null) {
                                LocalPhoto(
                                    app.media, space,
                                    PlantPicture(line.photoId, null, line.photoAlt),
                                    line.photoAlt,
                                    Modifier.size(48.dp),
                                    inRow = true,
                                )
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    line.number?.let {
                                        Text(it, color = Color.Black, style = MaterialTheme.typography.bodySmall)
                                    }
                                    Text(line.name, color = Color.Black,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold)
                                }
                                line.botanical?.let {
                                    Text(it, color = Color.Black,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontStyle = FontStyle.Italic)
                                }
                                line.left?.let {
                                    Text(it, color = Color.Black, style = MaterialTheme.typography.bodySmall)
                                }
                                val stacked = buildList {
                                    line.place?.let { add(it) }
                                    line.received?.let { add(it) }
                                    line.price?.let { add(it) }
                                }.joinToString(" · ")
                                if (stacked.isNotEmpty()) {
                                    Text(stacked, color = Color.Black, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    is CataloguePaperLine.Total -> {
                        Text(line.text, color = Color.Black,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

/** The lines of the paper, shared by the preview and the print adapter. Hidden columns never appear. */
internal fun paperLines(
    view: CatalogueView,
    choices: CatalogueChoices,
    dates: StoryDates,
    language: String,
    resources: android.content.res.Resources,
    today: LocalDate,
): List<CataloguePaperLine> {
    val lines = mutableListOf<CataloguePaperLine>()
    val countLine = resources.getQuantityString(
        R.plurals.catalogueprint_count_line, view.count, view.count, dates.day(today),
    )
    val goneLine = when {
        view.goneLeftOut > 0 -> resources.getQuantityString(
            R.plurals.catalogueprint_gone_left_out, view.goneLeftOut, view.goneLeftOut,
        )
        view.goneListed > 0 -> resources.getQuantityString(
            R.plurals.catalogueprint_gone_listed, view.goneListed, view.goneListed,
        )
        else -> null
    }
    lines.add(CataloguePaperLine.Title(view.title, countLine, goneLine))

    for (group in view.groups) {
        lines.add(CataloguePaperLine.GroupHeading(group.heading))
        for (row in group.rows) {
            val left = row.left?.let { status ->
                val label = when (status) {
                    PlantStatus.Died -> resources.getString(R.string.plants_status_died)
                    PlantStatus.GivenAway -> resources.getString(R.string.plants_status_given_away)
                    PlantStatus.Sold -> resources.getString(R.string.plants_status_sold)
                    PlantStatus.Active -> null
                }
                val leftOn = row.leftOn
                if (label != null && leftOn != null) "$label · ${dates.day(leftOn)}"
                else label
            }
            lines.add(CataloguePaperLine.Row(
                photoId = if (choices.showPhoto) row.photoId else null,
                photoAlt = if (choices.showPhoto) row.photoAlt else "",
                number = if (choices.showNumber) row.number else null,
                name = row.name,
                botanical = if (choices.showBotanical) row.botanical else null,
                place = if (choices.showRoom) row.place else null,
                received = if (choices.showReceived) row.received?.let { dates.loose(it) } else null,
                price = if (choices.showPrice) row.price?.let { showMoney(it, language) } else null,
                left = left,
            ))
        }
        val groupTotal = group.priceTotal
        if (choices.showPrice && groupTotal != null) {
            val total = showMoney(groupTotal, language)
            val text = if (group.pricedCount < group.rows.size) {
                resources.getString(R.string.catalogueprint_total, total) + " " +
                    resources.getString(R.string.catalogueprint_priced_of, group.pricedCount, group.rows.size)
            } else {
                resources.getString(R.string.catalogueprint_total, total)
            }
            lines.add(CataloguePaperLine.Total(text))
        }
    }

    val viewTotal = view.priceTotal
    if (choices.showPrice && viewTotal != null) {
        val total = showMoney(viewTotal, language)
        val plantCount = view.count - view.goneListed
        val text = if (view.pricedCount < plantCount) {
            resources.getString(R.string.catalogueprint_total, total) + " " +
                resources.getString(R.string.catalogueprint_priced_of, view.pricedCount, plantCount)
        } else {
            resources.getString(R.string.catalogueprint_total, total)
        }
        lines.add(CataloguePaperLine.Total(text))
    }

    return lines
}
