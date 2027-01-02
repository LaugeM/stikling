package app.stikling.labels

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.*
import app.stikling.R
import app.stikling.core.labels.*
import app.stikling.core.settings.DateStyle
import app.stikling.core.settings.SettingsReader
import app.stikling.core.sync.latestSettings
import app.stikling.problems.BackButton
import app.stikling.problems.ButtonShape
import app.stikling.problems.Muted
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Title
import java.time.Month
import java.time.format.TextStyle
import kotlinx.coroutines.*
import kotlinx.datetime.TimeZone

/** Plant/cutting pages or their Select actions pass comma-delimited ids, not labels or records. */
@Composable
internal fun LabelsPage(plants: String?, cuttings: String?, fromPlants: MutableState<List<String>?>? = null,
                        backLabel: Int = R.string.back, onNavigate: (String) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as StiklingApplication
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val view by app.collectionView.collectAsStateWithLifecycle()
    val active = sync.active
    if (active == null) {
        Text(stringResource(R.string.loading))
        return
    }
    val locale = LocalConfiguration.current.locales[0]
    val resources = LocalResources.current
    key(active.space.toString(), active.person.toString(), plants, cuttings) {
        val prefs = remember { context.getSharedPreferences("print-labels", Context.MODE_PRIVATE) }
        var json by rememberSaveable {
            mutableStateOf(prefs.getString(LabelChoices.deviceSetting, null))
        }
        val choices = remember(json) { LabelChoices.fromDeviceJson(json) }
        val initialSelection = remember(plants, cuttings) { LabelSelection.read(plants, cuttings) }
        var ownSelection by rememberSaveable(
            plants, cuttings,
            stateSaver = listSaver<LabelSelection, String>(
                save = { listOf(it.plants.joinToString(","), it.cuttings.joinToString(",")) },
                restore = { LabelSelection.read(it[0], it[1]) },
            ),
        ) { mutableStateOf(initialSelection) }
        // Plants already saves its whole selection (including this screen) with a size budget.
        // Never put a second, unbounded comma-delimited list in the activity state.
        val pickedIds = fromPlants?.value
        val selection = if (pickedIds == null) ownSelection
            else remember(pickedIds) { LabelSelection(pickedIds, emptyList()) }
        val invalid = remember { mutableStateMapOf<String, Boolean>() }
        var sticker by
            rememberSaveable(
                stateSaver =
                    listSaver<StickerStartInput, Any>(
                        save = { listOf(it.start, it.text) },
                        restore = { StickerStartInput(it[0] as Int, it[1] as String) },
                    )
            ) {
                mutableStateOf(StickerStartInput())
            }
        val first = sticker.start
        val validSticker = !choices.showsStickerStart || sticker.valid(choices)
        var content by remember { mutableStateOf<LabelPage?>(null) }
        var failed by remember { mutableStateOf(false) }
        var attempt by remember { mutableIntStateOf(0) }
        var readForOutput by remember { mutableStateOf<PrintRead?>(null) }
        val requested = PrintRead(view.revision, attempt)
        LaunchedEffect(active, view, locale, attempt, selection) {
            failed = false
            try {
                val store = app.records.open()
                val style =
                    SettingsReader(
                            store
                                .latestSettings(active.person, TimeZone.currentSystemDefault())
                                ?.data
                        )
                        .choice("dates", DateStyle.entries) ?: DateStyle.DayFirst
                val words =
                    object : LabelWords {
                        override val language = locale.toLanguageTag()
                        override val dateStyle = style

                        override fun shortMonth(month: Int) =
                            Month.of(month).getDisplayName(TextStyle.SHORT, locale)

                        override fun dateLine(plant: Boolean, date: String) =
                            resources.getString(
                                if (plant) R.string.wishes_wishlist_got_on
                                else R.string.labels_started,
                                date,
                            )
                    }
                // After a removal, load the narrowed query, not rows no longer on the sheet.
                val original = fromPlants == null && selection == initialSelection
                val loaded =
                    LabelPageLoader(store, active.space, TimeZone.currentSystemDefault())
                        .load(
                            if (original) plants else selection.plants.joinToString(","),
                            if (original) cuttings else selection.cuttings.joinToString(","),
                            words,
                        )
                if (app.sync.state.value.active == active) {
                    content = loaded
                    readForOutput = requested
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                content = null
                failed = true
            }
        }
        fun change(next: LabelChoices) {
            if (next.paper != choices.paper || next.showsStickerStart != choices.showsStickerStart)
                sticker = sticker.forPaper(next)
            json = next.toDeviceJson()
            prefs.edit().putString(LabelChoices.deviceSetting, json).apply()
        }
        val scope = rememberCoroutineScope()
        var working by remember { mutableStateOf(false) }
        var outputError by remember { mutableStateOf(false) }
        var previewChanged by remember { mutableStateOf(false) }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val loaded = content
            val back = loaded?.items?.filter(selection::includes)
            BackButton(
                stringResource(backLabel),
                {
                    onNavigate(
                        if (
                            if (selection == initialSelection) loaded?.backToCuttings == true
                            else !back.isNullOrEmpty() && back.none { it.isPlant }
                        )
                            "propagations"
                        else "plants"
                    )
                },
            )
            Title(stringResource(R.string.labels_title))
            if (loaded == null) {
                if (failed) {
                    Text(stringResource(R.string.ci_load_failed))
                    Button(onClick = { attempt++ }) { Text(stringResource(R.string.plants_retry)) }
                } else Text(stringResource(R.string.loading))
                return@Column
            }
            val items = back.orEmpty()
            if (items.isEmpty()) {
                Muted(stringResource(R.string.labels_empty))
                val lists = LocalLabelLists.current
                fun open(plantsList: Boolean) {
                    val close = { onNavigate(if (plantsList) "plants" else "propagations") }
                    if (lists == null) close() else lists(plantsList, close)
                }
                PrimaryButton(stringResource(R.string.labels_go_plants), true, { open(true) })
                OutlineButton(stringResource(R.string.labels_go_propagations), { open(false) })
                return@Column
            }
            Text(
                stringResource(R.string.labels_how_to_print),
                style = MaterialTheme.typography.titleMedium,
            )
            Options(
                LabelTab.entries,
                choices.tab,
                {
                    stringResource(
                        when (it) {
                            LabelTab.App -> R.string.labels_tab_app
                            LabelTab.Tape -> R.string.labels_tab_tape
                            LabelTab.Sheet -> R.string.labels_tab_sheet
                        }
                    )
                },
            ) {
                change(choices.copy(tab = it))
            }
            when (choices.tab) {
                LabelTab.App -> {
                    Text(stringResource(R.string.labels_size))
                    Options(
                        LabelChoices.appSizes.map { it.id } + "custom",
                        choices.appSize,
                        { v ->
                            LabelChoices.appSizes.find { it.id == v }?.caption
                                ?: stringResource(R.string.labels_custom)
                        },
                    ) {
                        change(choices.copy(appSize = it))
                    }
                    if (choices.appSize == "custom") {
                        NumberField(
                            stringResource(R.string.labels_width),
                            choices.customWidthMm,
                            10..100,
                            invalid,
                        ) {
                            change(choices.copy(customWidthMm = it))
                        }
                        NumberField(
                            stringResource(R.string.labels_length),
                            choices.customLengthMm,
                            10..100,
                            invalid,
                        ) {
                            change(choices.copy(customLengthMm = it))
                        }
                    }
                }
                LabelTab.Tape -> {
                    Text(stringResource(R.string.labels_tape_width))
                    Options(LabelChoices.tapeWidths, choices.tapeMm, { it.toString() + " mm" }) {
                        change(choices.copy(tapeMm = it))
                    }
                    Text(stringResource(R.string.labels_label_length))
                    Options(
                        LabelChoices.tapeLengths,
                        choices.tapeLengthMm,
                        { it.toString() + " mm" },
                    ) {
                        change(choices.copy(tapeLengthMm = it))
                    }
                }
                LabelTab.Sheet -> {
                    Text(stringResource(R.string.labels_paper))
                    Options(
                        LabelPaper.entries,
                        choices.paper,
                        {
                            stringResource(
                                if (it == LabelPaper.A4) R.string.labels_paper_a4
                                else R.string.labels_paper_letter
                            )
                        },
                    ) {
                        change(choices.copy(paper = it))
                    }
                    Text(stringResource(R.string.labels_layout))
                    Options(
                        LabelLayout.entries,
                        choices.layout,
                        {
                            stringResource(
                                when (it) {
                                    LabelLayout.Pots -> R.string.labels_layout_pots
                                    LabelLayout.Stakes -> R.string.labels_layout_stakes
                                    LabelLayout.Stickers -> R.string.labels_layout_stickers
                                }
                            )
                        },
                    ) {
                        change(choices.copy(layout = it))
                    }
                    Text(
                        stringResource(
                            when (choices.layout) {
                                LabelLayout.Pots -> R.string.labels_layout_pots_note
                                LabelLayout.Stakes -> R.string.labels_layout_stakes_note
                                LabelLayout.Stickers ->
                                    if (choices.paper == LabelPaper.A4)
                                        R.string.labels_layout_stickers_note_a4
                                    else R.string.labels_layout_stickers_note_letter
                            }
                        )
                    )
                    if (choices.showsStickerStart) {
                        OutlinedTextField(
                            sticker.text,
                            { sticker = sticker.edit(it, choices) },
                            label = { Text(stringResource(R.string.labels_start_at)) },
                            singleLine = true,
                            isError = !validSticker,
                            keyboardOptions =
                                androidx.compose.foundation.text.KeyboardOptions(
                                    keyboardType =
                                        androidx.compose.ui.text.input.KeyboardType.Number
                                ),
                        )
                        if (validSticker) {
                            val cell = choices.stickerCell(first)
                            Text(
                                stringResource(
                                    R.string.labels_starts_at,
                                    first,
                                    cell.first,
                                    cell.second,
                                )
                            )
                        } else Text("1–" + choices.stickersPerSheet)
                    }
                }
            }
            val p = choices.parts
            val shape = choices.shape()
            fun set(part: LabelParts) = change(choices.copy(parts = part))
            Tick(R.string.plant_form_number, p.number) { set(p.copy(number = it)) }
            Tick(R.string.plant_form_name, p.name) { set(p.copy(name = it)) }
            Tick(R.string.labels_show_botanical, p.botanical, !shape.oneLine) {
                set(p.copy(botanical = it))
            }
            Tick(R.string.plant_actions_date, p.date, !shape.oneLine) { set(p.copy(date = it)) }
            Tick(R.string.labels_show_qr, p.qr, shape.qrFits) { set(p.copy(qr = it)) }
            choices.fitHints().forEach {
                Text(
                    when (it) {
                        LabelHint.NoRoomOnTape ->
                            stringResource(R.string.labels_no_room_tape, choices.tapeMm)
                        LabelHint.TooLow -> stringResource(R.string.labels_no_room_low)
                        LabelHint.NoQrOnTape ->
                            stringResource(R.string.labels_qr_no_room_tape, choices.tapeMm)
                        LabelHint.TooSmallForQr -> stringResource(R.string.labels_qr_no_room_small)
                    }
                )
            }
            val print = remember(items, choices, first) { LabelPrint(items, choices, first) }
            val prepared = readForOutput
            val picked = selection
            val options = json
            val startCell = sticker
            fun currentOutput(): Boolean {
                val now = app.collectionView.value
                return prepared.canHandOff(
                    PrintRead(now.revision, attempt),
                    app.sync.state.value.active == active && now.space == active.space,
                    content === loaded && selection == picked && json == options && sticker == startCell && invalid.isEmpty(),
                )
            }
            if (choices.tab == LabelTab.App) {
                Button(
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = ButtonShape,
                    enabled = !working && invalid.isEmpty() && currentOutput(),
                    onClick = {
                        if (!working && invalid.isEmpty() && currentOutput()) {
                            working = true
                            previewChanged = false
                            scope.launch {
                                var pending: java.io.File? = null
                                try {
                                    val intent =
                                        withContext(Dispatchers.IO) {
                                            print.pictures(context) { file ->
                                                pending = file.parentFile
                                                FileProvider.getUriForFile(
                                                    context,
                                                    context.packageName + ".photos",
                                                    file,
                                                )
                                            }
                                        }
                                    val directory = checkNotNull(pending)
                                    // Ownership passes to the handoff guard, including stale and failed launches.
                                    pending = null
                                    previewChanged =
                                        !LabelCopyCache(context.cacheDir).offer(directory, ::currentOutput) {
                                            context.startActivity(Intent.createChooser(intent, null))
                                        }
                                    outputError = false
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    outputError = true
                                } finally {
                                    withContext(NonCancellable + Dispatchers.IO) {
                                        pending?.deleteRecursively()
                                    }
                                    working = false
                                }
                            }
                        }
                    },
                ) {
                    Text(
                        resources.getQuantityString(
                            R.plurals.labels_share,
                            items.size,
                            items.size,
                        )
                    )
                }
                Text(stringResource(R.string.labels_share_note))
            } else {
                Button(
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = ButtonShape,
                    enabled = invalid.isEmpty() && validSticker && currentOutput(),
                    onClick = {
                        if (validSticker && invalid.isEmpty() && currentOutput())
                            try {
                                previewChanged = false
                                print.print(context, resources.getString(R.string.labels_title))
                                outputError = false
                            } catch (_: Exception) {
                                outputError = true
                            }
                    },
                ) {
                    Text(stringResource(R.string.labels_print))
                }
                Text(stringResource(R.string.labels_print_actual_size))
            }
            if (previewChanged) Text(stringResource(R.string.print_preview_changed),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            else if (outputError) Text(stringResource(R.string.labels_failed))
            Text(
                stringResource(R.string.labels_preview),
                style = MaterialTheme.typography.titleMedium,
            )
            items.forEach { item ->
                key(item.isPlant, item.id) {
                    Text(item.name)
                    val alt = stringResource(R.string.labels_for, item.name)
                    Canvas(
                        Modifier.fillMaxWidth().height(100.dp).semantics {
                            contentDescription = alt
                        }
                    ) {
                        drawIntoCanvas { cc ->
                            val nc = cc.nativeCanvas
                            val scale =
                                minOf(
                                    size.width / shape.widthMm.toFloat(),
                                    size.height / shape.heightMm.toFloat(),
                                )
                            nc.save()
                            nc.scale(scale, scale)
                            nc.drawRect(
                                0f,
                                0f,
                                shape.widthMm.toFloat(),
                                shape.heightMm.toFloat(),
                                android.graphics.Paint().apply {
                                    color = android.graphics.Color.WHITE
                                },
                            )
                            print.paint(nc, item)
                            nc.restore()
                        }
                    }
                    TextButton(
                        onClick = {
                            val next = selection.without(item, loaded)
                            if (fromPlants == null) ownSelection = next else fromPlants.value = next.plants
                        }
                    ) {
                        Text(stringResource(R.string.labels_leave_out, item.name))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> Options(
    options: List<T>,
    selected: T?,
    name: @Composable (T) -> String,
    choose: (T) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { o ->
            FilterChip(
                selected = o == selected,
                onClick = { choose(o) },
                // Full strength text, so a chip that isn't picked doesn't look switched off
                colors = FilterChipDefaults.filterChipColors(labelColor = MaterialTheme.colorScheme.onSurface),
                label = { Text(name(o)) },
                // So color isn't the only sign of what is picked
                leadingIcon =
                    if (o == selected) {
                        { Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp)) }
                    } else null,
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
}

@Composable
internal fun Tick(id: Int, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) =
    TickText(stringResource(id), checked, enabled, change)

@Composable
internal fun TickText(
    title: String,
    checked: Boolean,
    enabled: Boolean = true,
    change: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = change,
            ),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        Checkbox(checked, null, enabled = enabled)
        Spacer(Modifier.width(8.dp))
        Text(title)
    }
}

@Composable
private fun NumberField(
    label: String,
    n: Int,
    range: IntRange,
    invalid: androidx.compose.runtime.snapshots.SnapshotStateMap<String, Boolean>,
    change: (Int) -> Unit,
) {
    var draft by rememberSaveable(label) { mutableStateOf(n.toString()) }
    val ok = draft.toIntOrNull()?.let { it in range } == true
    SideEffect { if (ok) invalid.remove(label) else invalid[label] = true }
    DisposableEffect(label) { onDispose { invalid.remove(label) } }
    OutlinedTextField(
        draft,
        { input ->
            draft = input
            input.toIntOrNull()?.takeIf { it in range }?.let(change)
        },
        label = { Text(label) },
        singleLine = true,
        isError = !ok,
        keyboardOptions =
            androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number
            ),
    )
}
