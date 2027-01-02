package app.stikling.sitter

import app.stikling.KeepScreenOn
import app.stikling.LocalMenuLabel
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.*
import app.stikling.R
import app.stikling.core.care.*
import app.stikling.core.edits.*
import app.stikling.core.model.*
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.PhotoSize
import app.stikling.edits.*
import app.stikling.labels.Options
import app.stikling.labels.PrintRead
import app.stikling.labels.canHandOff
import app.stikling.labels.Tick
import app.stikling.labels.TickText
import app.stikling.plantform.FormPlace
import app.stikling.plantform.Notice
import app.stikling.plantform.GuardForm
import app.stikling.plantform.GuardFormPlace
import app.stikling.problems.BackButton
import app.stikling.problems.Muted
import app.stikling.plantform.FoldCard
import app.stikling.plantform.FoldRow
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.QuietButton
import app.stikling.problems.Title
import app.stikling.settings.LocalUnits
import kotlin.time.Clock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.datetime.*
import kotlinx.serialization.json.*

/**
 * Open from Away / Sitter sheet. Host owns back navigation and routes away, away/new or away/{id}.
 */
@Composable
internal fun SitterSheet(
    onNavigate: (String) -> Unit,
    onBack: () -> Unit,
    fromAway: Boolean = false,
    fromToday: Boolean = false,
    /** Where the records are read from and written to. A test hands in a store whose save fails. */
    openStore: (suspend () -> RecordStore)? = null,
) {
    val context = LocalContext.current
    val app = context.applicationContext as StiklingApplication
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val view by app.collectionView.collectAsStateWithLifecycle()
    val open: suspend () -> RecordStore = openStore ?: { app.records.open() }
    val active = sync.active
    if (active == null) {
        Text(stringResource(R.string.loading))
        return
    }
    if (!active.canEdit) {
        Column {
            Text(stringResource(R.string.ci_not_allowed))
            Button(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
        return
    }
    val locale = LocalConfiguration.current.locales[0]
    val resources = LocalResources.current
    val units = LocalUnits.current
    val words = remember(locale, units) { SitterAndroidWords(context, locale, units) }
    KeepScreenOn()
    key(active.space.toString(), active.person.toString(), active.role?.name) {
        val scope = rememberCoroutineScope()
        val zone = remember { TimeZone.currentSystemDefault() }
        var session by remember { mutableStateOf<SitterSession?>(null) }
        var data by remember { mutableStateOf<SitterData?>(null) }
        var today by remember { mutableStateOf(Clock.System.now().toLocalDateTime(zone).date) }
        LaunchedEffect(zone) {
            while (true) {
                today = Clock.System.now().toLocalDateTime(zone).date
                delay(60_000)
            }
        }
        var loadFailed by remember { mutableStateOf(false) }
        var seq by remember { mutableIntStateOf(0) }
        var readForOutput by remember { mutableStateOf<PrintRead?>(null) }
        // The choices made here that the device may not have kept yet. The sheet shows them all the same.
        var pending by remember { mutableStateOf<Map<String, PendingChoice>>(emptyMap()) }
        var choicesFailed by remember { mutableStateOf(false) }
        var savingChoices by remember { mutableStateOf(false) }
        var loaded by remember { mutableIntStateOf(0) }
        val requested = PrintRead(view.revision, seq)
        LaunchedEffect(active, view, seq) {
            loadFailed = false
            try {
                val store = open()
                if (app.sync.state.value.active != active) return@LaunchedEffect
                val s =
                    SitterSession(
                        store,
                        active,
                        { app.sync.state.value.active == active },
                        { app.sync.localWrite(active) },
                        SitterNotes(app.noBackupFilesDir, active.space),
                        zone,
                    )
                val d = s.load()
                if (app.sync.state.value.active == active) {
                    session = s
                    data = d
                    readForOutput = requested
                    // A choice the device shows is no longer one waiting to be kept
                    pending = pending.filterValues { !d.shows(it) }
                    choicesFailed = false
                }
                loaded++
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                loadFailed = true
                session = null
                data = null
            }
        }
        // Keep the opened row and edited control pinned even if a pull replaces the page meanwhile.
        var token by rememberSaveable { mutableStateOf(java.util.UUID.randomUUID().toString()) }
        val copy =
            remember(token) {
                SheetCopy(SheetCopy.folder(app.noBackupFilesDir, active.person), token)
            }
        fun safe(part: String) =
            Saver<String?, String>(
                save = { v ->
                    v?.let { copy.saveText(part, "!" + it, privateOnly = true) ?: BAD_DRAFT }
                },
                restore = { t -> copy.readText(part, t)?.removePrefix("!") ?: BAD_DRAFT },
            )
        var field by rememberSaveable { mutableStateOf<String?>(null) }
        var opened by
            rememberSaveable(stateSaver = safe("before")) { mutableStateOf<String?>(null) }
        var before by rememberSaveable(stateSaver = safe("shown")) { mutableStateOf<String?>(null) }
        var draft by rememberSaveable(stateSaver = safe("draft")) { mutableStateOf<String?>(null) }
        var editingText by rememberSaveable { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var saveFailed by remember { mutableStateOf(false) }
        var printFailed by remember { mutableStateOf(false) }
        var previewChanged by remember { mutableStateOf(false) }
        var printing by remember { mutableStateOf(false) }
        DisposableEffect(copy, active) {
            onDispose {
                if (app.sync.state.value.active != active) app.appScope.launch { copy.clear() }
            }
        }
        val prompts = androidx.lifecycle.viewmodel.compose.viewModel<SitterQuestions>(key = "sitter-questions|${active.space.id}")
        val q = remember(token) { prompts.forToken(token) }
        fun close() {
            val oldCopy = copy
            token = java.util.UUID.randomUUID().toString()
            app.appScope.launch { oldCopy.clear() }
            field = null
            opened = null
            before = null
            draft = null
            editingText = false
            saveFailed = false
            q.clear()
        }
        fun save() {
            val f = field ?: return
            val s = session ?: return
            if (busy) return
            if (opened == BAD_DRAFT || before == BAD_DRAFT || draft == BAD_DRAFT) {
                saveFailed = true
                return
            }
            busy = true
            saveFailed = false
            val orig = opened
            val oldValue = before
            val next = draft
            val answers = q.answers
            scope.launch {
                try {
                    s.save(f, orig, oldValue, next, answers)
                    close()
                    seq++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AskFirst) {
                    q.ask(e.question)
                } catch (_: Exception) {
                    saveFailed = true
                } finally {
                    busy = false
                }
            }
        }
        val scroll = rememberScrollState()
        var place by rememberSaveable { mutableIntStateOf(0) }
        // Keeps every choice the person has made, on the sheet as it is stored now. A failure leaves them on the paper
        // and the warning stays up until they are kept.
        fun pushChoices() {
            val s = session ?: return
            if (savingChoices || pending.isEmpty()) return
            savingChoices = true
            choicesFailed = false
            scope.launch {
                try {
                    while (pending.isNotEmpty()) {
                        val batch = pending.values.toList()
                        val seen = loaded
                        try {
                            s.saveChoices(batch, q.answers)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: AskFirst) {
                            q.ask(e.question)
                            break
                        } catch (_: Exception) {
                            choicesFailed = true
                            break
                        }
                        seq++
                        // The choices that were kept leave the paper's waiting ones when the page is read again
                        val came = withTimeoutOrNull(10_000) { snapshotFlow { loaded }.first { it != seen } } != null
                        if (!came) {
                            choicesFailed = true
                            break
                        }
                        if (pending.values.all { it in batch }) break
                    }
                } finally {
                    savingChoices = false
                }
            }
        }
        fun choose(k: String, v: String?) {
            if (session == null) return
            pending = pending + (k to PendingChoice(k, v))
            pushChoices()
        }
        fun choosePlantWater(k: String, raw: JsonObject, original: String?, v: String?) {
            if (session == null) return
            pending = pending + (k to PendingChoice(k, v, raw.toString(), original))
            pushChoices()
        }
        fun begin(k: String, row: String?, old: String?, v: String?) {
            if (busy || field != null || session == null) return
            q.opened(token)
            place = scroll.value
            field = k
            opened = row
            before = old
            draft = v
            editingText = true
        }
        var asking by rememberSaveable { mutableStateOf(false) }
        var listOpen by rememberSaveable { mutableStateOf(false) }
        GuardFormPlace(FormPlace.More)
        BackHandler(enabled = field != null) {
            if (!busy) {
                if (draft != before) asking = true else close()
            }
        }
        if (asking)
            LeaveDialog(stay = { asking = false }) {
                asking = false
                close()
            }
        GuardForm(
            id = "sitter-sheet",
            space = active.space.id,
            makes = null,
            unsaved = field != null && draft != before,
            photos = false,
            leave = { close() },
            saving = busy,
        )

        // A form takes the place of all the choices, so the page goes to it, and back to where it was opened from
        val inForm = field != null
        var wasInForm by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(inForm, data == null) {
            // Until the choices are read again there is nothing to scroll
            if (data == null) return@LaunchedEffect
            if (wasInForm && !inForm) scroll.scrollTo(place)
            wasInForm = inForm
        }

        Column(
            Modifier.fillMaxSize().verticalScroll(scroll).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (field == null)
                BackButton(
                    stringResource(if (fromToday) R.string.back else if (fromAway) R.string.away_title else LocalMenuLabel.current),
                    onBack,
                )
            Title(stringResource(R.string.sitter_sheet_away_sitter_sheet))
            Muted(stringResource(R.string.sitter_sheet_intro))
            Muted(stringResource(R.string.sitter_private_notes))
            if (loadFailed) {
                Text(stringResource(R.string.ci_load_failed))
                Button(onClick = { seq++ }) { Text(stringResource(R.string.plants_retry)) }
            }
            val d =
                data
                    ?: run {
                        if (!loadFailed) Text(stringResource(R.string.loading))
                        return@Column
                    }
            // The choices are shown before the device has kept them, as the web's sheet does
            val p = remember(d, pending, today, words) {
                SitterPageRules.build(d.showing(pending.values), today, zone, words)
            }
            val prepared = readForOutput
            val shownDay = today
            fun currentOutput(): Boolean {
                val now = app.collectionView.value
                return prepared.canHandOff(
                    PrintRead(now.revision, seq),
                    app.sync.state.value.active == active && now.space == active.space,
                    field == null && !busy && data === d && today == shownDay,
                )
            }
            val choices = p.choices
            val current = field
            val editHeading =
                when (current) {
                    "ownWords" -> R.string.sitter_sheet_own_words_label
                    "meterWhere" -> R.string.sitter_sheet_meter_where
                    "generalNote" -> R.string.sitter_sheet_general_note
                    else -> R.string.sitter_sheet_options_label
                }
            if (inForm) {
                val typing = remember { FocusRequester() }
                // A question already there keeps the focus when the phone is turned
                if (editingText) LaunchedEffect(Unit) { if (q.question == null) typing.requestFocus() }
                ShownWhole { Panel {
                    Column(Modifier.padding(12.dp)) {
                        if (editingText)
                            OutlinedTextField(
                                draft.orEmpty(),
                                { draft = it },
                                label = { Text(stringResource(editHeading)) },
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth().focusRequester(typing),
                            )
                        NewerVersion(
                            q,
                            object : EditWords {
                                override fun heading(unit: EditUnit) =
                                    resources.getString(editHeading)

                                override fun value(unit: EditUnit, values: JsonObject) =
                                    values["value"]?.jsonPrimitive?.contentOrNull?.let {
                                        if (editingText) it
                                        else choiceText(it)?.let(resources::getString) ?: it
                                    }

                                override fun reason(reason: Any) =
                                    resources.getString(R.string.ci_save_failed)
                            },
                            !busy,
                            {
                                q.bringBack()
                                save()
                            },
                            { close() },
                        )
                        if (saveFailed) Text(stringResource(R.string.ci_save_failed))
                        PrimaryButton(stringResource(R.string.plant_form_save), !busy, { save() }, Modifier.padding(top = 8.dp))
                        QuietButton(stringResource(R.string.cancel), !busy, { close() })
                    }
                } }
            } else {
                fun change(k: String, v: String?) = choose(k, v)
                fun edit(k: String) =
                    begin(k, d.sheetRecord?.json, choices.field(k), choices.field(k))
                val from = p.from
                val until = p.until
                if (from != null && until != null) {
                    Text(
                        stringResource(
                            R.string.sitter_sheet_away,
                            words.day(from),
                            words.day(until),
                        )
                    )
                    TextButton(onClick = { onNavigate(p.changeAwayRoute) }) {
                        Text(stringResource(R.string.plant_actions_change))
                    }
                } else {
                    Text(stringResource(R.string.sitter_sheet_add_away))
                    TextButton(onClick = { onNavigate("away/new") }) {
                        Text(stringResource(R.string.plant_form_tag_add))
                    }
                }
                Text(stringResource(R.string.sitter_sheet_layout))
                Options(
                    SitterChoices.layouts,
                    choices.layout,
                    {
                        stringResource(
                            when (it) {
                                SitterLayout.Labels -> R.string.sitter_sheet_layout_labels
                                SitterLayout.Visits -> R.string.sitter_sheet_layout_visits
                                SitterLayout.Chart -> R.string.sitter_sheet_layout_chart
                            }
                        )
                    },
                ) {
                    change("layout", it.name)
                }
                Text(stringResource(R.string.sitter_sheet_visits))
                Options(
                    SitterChoices.visitChoices,
                    choices.visits,
                    {
                        stringResource(
                            when (it) {
                                VisitPattern.EveryDay -> R.string.notify_every_day
                                VisitPattern.EveryTwoDays -> R.string.sitter_sheet_visits_every_two
                                VisitPattern.EveryThreeDays ->
                                    R.string.sitter_sheet_visits_every_three
                                VisitPattern.TwiceAWeek -> R.string.sitter_sheet_visits_twice_aweek
                                VisitPattern.Weekly -> R.string.sitter_sheet_visits_weekly
                                VisitPattern.None -> R.string.sitter_sheet_visits_none
                            }
                        )
                    },
                ) {
                    change("visits", it.name)
                }
                Text(stringResource(R.string.sitter_sheet_usual_way_label))
                Options(
                    SitterMethod.entries.map { it.name } + "own",
                    choices.field("method"),
                    { methodLabel(it) },
                ) {
                    change("method", it)
                }
                if (p.showOwnWordsInput)
                    TextButton(onClick = { edit("ownWords") }) {
                        Text(
                            listOfNotNull(
                                    stringResource(R.string.sitter_sheet_own_words_label),
                                    choices.ownWords?.ifBlank { null },
                                )
                                .joinToString(": ")
                        )
                    }
                Tick(R.string.sitter_sheet_has_meter, choices.hasMeter) {
                    change("hasMeter", it.toString())
                }
                if (p.showMeterLocationInput)
                    TextButton(onClick = { edit("meterWhere") }) {
                        Text(
                            listOfNotNull(
                                    stringResource(R.string.sitter_sheet_meter_where),
                                    choices.meterWhere,
                                )
                                .joinToString(" ")
                        )
                    }
                Text(stringResource(R.string.sitter_sheet_show))
                for ((id, k) in
                    listOf(
                        R.string.plant_form_photos to "photos",
                        R.string.sitter_sheet_show_places to "places",
                        R.string.sitter_sheet_show_how to "how",
                        R.string.plant_form_feed_often to "pace",
                        R.string.search_group_notes to "notes",
                    )) Tick(id, choices.field(k) == "true") { change(k, it.toString()) }
                if (choicesFailed) {
                    Notice(stringResource(R.string.sitter_sheet_choices_not_saved), Modifier)
                    OutlineButton(stringResource(R.string.plant_form_save), { pushChoices() }, enabled = !savingChoices)
                }
                if (q.question != null)
                    ShownWhole { Panel {
                        Column(Modifier.padding(12.dp)) {
                            NewerVersion(
                                q,
                                object : EditWords {
                                    override fun heading(unit: EditUnit) =
                                        resources.getString(R.string.sitter_sheet_options_label)

                                    override fun value(unit: EditUnit, values: JsonObject) =
                                        values["value"]?.jsonPrimitive?.contentOrNull?.let {
                                            choiceText(it)?.let(resources::getString) ?: it
                                        }

                                    override fun reason(reason: Any) =
                                        resources.getString(R.string.ci_save_failed)
                                },
                                !savingChoices,
                                {
                                    q.bringBack()
                                    pushChoices()
                                },
                                { q.clear()
                                    choicesFailed = true },
                            )
                            PrimaryButton(stringResource(R.string.plant_form_save), !savingChoices, { pushChoices() },
                                Modifier.padding(top = 8.dp))
                        }
                    } }
                TextButton(onClick = { edit("generalNote") }) {
                    Text(
                        listOfNotNull(
                                stringResource(R.string.sitter_sheet_general_note),
                                choices.generalNote?.ifBlank { null },
                            )
                            .joinToString(": ")
                    )
                }
                // Folded away as on the web, so printing and sharing aren't below a long list of plants
                FoldCard {
                    FoldRow(
                        stringResource(R.string.sitter_sheet_list_title),
                        stringResource(
                            R.string.sitter_sheet_list_summary,
                            p.candidates.count { it.onSheet }.toString(),
                            p.candidates.size.toString(),
                        ),
                        listOpen,
                        { listOpen = !listOpen },
                    ) {
                        if (p.candidates.isEmpty()) Text(stringResource(R.string.sitter_sheet_list_empty))
                        p.candidates.forEach { c ->
                            TickText(listOfNotNull(c.name, c.place).joinToString(" · "), c.onSheet) {
                                change("include:" + c.id, it.toString())
                            }
                            if (c.isPlant && c.topWatered) {
                                val raw = d.extra[SitterSubjectId(SubjectType.Plant, c.id)]
                                if (raw != null) {
                                    Text(stringResource(R.string.sitter_sheet_watered_how, c.name))
                                    Options(
                                        listOf("none") + SitterMethod.entries.map { it.name },
                                        c.waterBy?.name ?: if (c.waterByNumber == null) "none" else null,
                                        { methodLabel(it) },
                                    ) { m ->
                                        val original =
                                            raw.entries
                                                .lastOrNull { it.key.equals("waterBy", true) }
                                                ?.value
                                                ?.jsonPrimitive
                                                ?.contentOrNull
                                        choosePlantWater(
                                            "water:" + c.id,
                                            raw,
                                            original,
                                            if (m == "none") null else m,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (p.dueBeforeYouGo.isNotEmpty() && p.from?.let { it > today } == true)
                Text(
                    stringResource(
                        R.string.sitter_sheet_due_before_you_go,
                        p.dueBeforeYouGo.joinToString(", "),
                    )
                )
            if (p.showNoPace) Text(stringResource(R.string.sitter_sheet_no_pace))
            PrimaryButton(
                text = stringResource(R.string.sitter_sheet_print),
                enabled = !printing && current == null && currentOutput(),
                onClick = {
                    if (!printing && currentOutput()) {
                        printing = true
                        printFailed = false
                        previewChanged = false
                        scope.launch {
                            try {
                                val images = mutableMapOf<String, String>()
                                if (p.showPhotos)
                                    p.groups
                                        .flatMap { it.cards }
                                        .mapNotNull { it.photoId }
                                        .distinct()
                                        .forEach { id ->
                                            val bmp =
                                                app.photoCache.decodeMedia(
                                                    app.media,
                                                    active.space,
                                                    id,
                                                    PhotoSize.Thumbnail,
                                                    300,
                                                )
                                                    ?: app.photoCache.decodeMedia(
                                                        app.media,
                                                        active.space,
                                                        id,
                                                        PhotoSize.Full,
                                                        300,
                                                    )
                                            bmp?.let { b ->
                                                    withContext(Dispatchers.Default) {
                                                        imageData(b.asAndroidBitmap())
                                                    }
                                                }
                                                ?.let { images[id] = it }
                                        }
                                val html =
                                    withContext(Dispatchers.Default) {
                                        sitterHtml(p, words, images)
                                    }
                                previewChanged = !currentOutput() ||
                                    !printSitter(context, p.title, html, ::currentOutput)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                printFailed = true
                            } finally {
                                printing = false
                            }
                        }
                    }
                },
            )
            TextButton(
                enabled = current == null && currentOutput(),
                onClick = {
                    previewChanged = !currentOutput()
                    if (previewChanged) return@TextButton
                    printFailed = false
                    try {
                        context.startActivity(
                            Intent.createChooser(
                                Intent(Intent.ACTION_SEND)
                                    .setType("text/plain")
                                    .putExtra(Intent.EXTRA_TEXT, p.shareText(words)),
                                null,
                            )
                        )
                    } catch (_: Exception) {
                        printFailed = true
                    }
                },
            ) {
                Text(stringResource(R.string.wishes_wishlist_share_as_text))
            }
            if (previewChanged) Text(stringResource(R.string.print_preview_changed),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            else if (printFailed) Text(stringResource(R.string.sitter_sheet_share_failed))
            Text(p.title, style = MaterialTheme.typography.headlineSmall)
            Text(p.header)
            val visibleSheet = remember(p, words) { p.forSitter(words) }
            p.generalNote?.let { Text(it) }
            p.box.check.forEach { Text(it) }
            p.box.steps.forEach { (n, s) -> Text(listOfNotNull(n, s).joinToString(": ")) }
            p.box.topUp?.let { Text(it) }
            if (choices.layout == SitterLayout.Visits)
                visibleSheet.byVisit.forEach { v ->
                    Text(words.day(v.day, true), style = MaterialTheme.typography.titleMedium)
                    if (v.count == 0) Text(stringResource(R.string.sitter_sheet_nothing_to_check))
                    v.groups.forEach { g ->
                        Text(g.heading)
                        g.cards.forEach {
                            Text("□ " + it.label + it.spot?.let { s -> " (" + s + ")" }.orEmpty())
                        }
                    }
                }
            if (choices.layout == SitterLayout.Chart && p.hasDates)
                Text(stringResource(R.string.sitter_sheet_chart_key))
            visibleSheet.groups.forEach { g ->
                Text(g.heading, style = MaterialTheme.typography.titleMedium)
                g.cards.forEach { c ->
                    Panel {
                        Column(Modifier.padding(12.dp)) {
                            Text(c.label, style = MaterialTheme.typography.titleMedium)
                            if (p.showPhotos && c.photoId != null) {
                                val id = checkNotNull(c.photoId)
                                val bmp by
                                    produceState<ImageBitmap?>(null, active, id, view) {
                                        value =
                                            app.photoCache.decodeMedia(
                                                app.media,
                                                active.space,
                                                id,
                                                PhotoSize.Thumbnail,
                                                300,
                                            )
                                                ?: app.photoCache.decodeMedia(
                                                    app.media,
                                                    active.space,
                                                    id,
                                                    PhotoSize.Full,
                                                    300,
                                                )
                                    }
                                bmp?.let {
                                    Image(
                                        it,
                                        c.label,
                                        Modifier.sizeIn(maxWidth = 120.dp, maxHeight = 120.dp),
                                    )
                                }
                            }
                            listOfNotNull(
                                    c.species,
                                    c.place,
                                    c.how,
                                    c.water,
                                    c.meter,
                                    c.weight,
                                    c.pace,
                                    c.help,
                                    c.note,
                                    c.checkNote,
                                )
                                .forEach { Text(it) }
                            if (choices.layout == SitterLayout.Chart)
                                p.dates.forEach { day ->
                                    Text(
                                        words.day(day) +
                                            ": " +
                                            stringResource(
                                                if (day in c.visits)
                                                    R.string.sitter_sheet_chart_check_it
                                                else R.string.sitter_sheet_chart_no_check
                                            )
                                    )
                                }
                            else if (
                                choices.layout == SitterLayout.Labels &&
                                    c.checkNote == null &&
                                    c.visits.isNotEmpty()
                            )
                                Text(
                                    stringResource(
                                        R.string.sitter_sheet_text_check_on,
                                        c.visits.joinToString(", ") { words.day(it, true) },
                                    )
                                )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun methodLabel(v: String) =
    stringResource(
        when (v) {
            "Top" -> R.string.plant_form_method_top
            "Bottom" -> R.string.plant_form_method_bottom
            "Soak" -> R.string.plant_form_method_soak
            "own" -> R.string.sitter_sheet_own_words
            else -> R.string.sitter_sheet_not_said
        }
    )

internal class SitterQuestions : androidx.lifecycle.ViewModel() {
    private val prompt = FormQuestion()

    fun forToken(token: String): FormQuestion = prompt.apply { opened(token) }
}

private fun choiceText(value: String): Int? =
    when (value) {
        "true" -> R.string.newer_yes
        "false" -> R.string.newer_no
        "Labels" -> R.string.sitter_sheet_layout_labels
        "Visits" -> R.string.sitter_sheet_layout_visits
        "Chart" -> R.string.sitter_sheet_layout_chart
        "EveryDay" -> R.string.notify_every_day
        "EveryTwoDays" -> R.string.sitter_sheet_visits_every_two
        "EveryThreeDays" -> R.string.sitter_sheet_visits_every_three
        "TwiceAWeek" -> R.string.sitter_sheet_visits_twice_aweek
        "Weekly" -> R.string.sitter_sheet_visits_weekly
        "None" -> R.string.sitter_sheet_visits_none
        "Top" -> R.string.plant_form_method_top
        "Bottom" -> R.string.plant_form_method_bottom
        "Soak" -> R.string.plant_form_method_soak
        "own" -> R.string.sitter_sheet_own_words
        else -> null
    }

private const val BAD_DRAFT = "\u0000SITTER_UNREADABLE\u0000"
