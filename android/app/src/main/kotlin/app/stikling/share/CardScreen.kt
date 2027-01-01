package app.stikling.share

import android.animation.ValueAnimator
import android.content.Intent
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.ActiveRecords
import app.stikling.Announced
import app.stikling.Loading
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.plants.PlantPicture
import app.stikling.core.stats.YearCardFormat
import app.stikling.numbers.*
import app.stikling.plants.LocalPhoto
import app.stikling.problems.*
import kotlinx.coroutines.*

/** Today opens the same editor as a plant, with the two photos actually shown in its memory. */
internal data class CardPairStart(val before: String, val after: String, val line: String)

@Composable
internal fun CardScreen(active: ActiveRecords, id: String, propagation: Boolean, link: (() -> Unit)?, close: () -> Unit,
    start: CardPairStart? = null) {
    val context = LocalContext.current
    val app = context.applicationContext as StiklingApplication
    val media = remember(app, active) { YearMediaAccess(app, active) { app.sync.state.value.active } }
    val activity = LocalActivity.current
    val export: CardExport = viewModel(key = "card|${active.hashCode()}|$propagation|$id")
    DisposableEffect(export) {
        onDispose { if (activity?.isChangingConfigurations != true) export.leave() }
    }
    val revision by app.collectionView.collectAsStateWithLifecycle()
    val save = rememberYearSaveController(media.ownerIdentity, revision.revision)
    var source by remember(media, id, propagation) { mutableStateOf(export.source) }
    var loaded by remember { mutableStateOf<Long?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(media, id, propagation, revision) {
        try {
            source = withContext(Dispatchers.IO) { readCard(context, media, active, id, propagation) }
            export.source = source
            loaded = revision.revision
            failed = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            save.unavailable()
            source = null
            export.leave()
            failed = true
        }
    }
    Page {
        BackButton(stringResource(R.string.back), close)
        Title(stringResource(R.string.publish_share))
        if (link != null) SecondaryButton(stringResource(R.string.publish_link), !export.busy && !save.busy, link)
        Muted(stringResource(R.string.share_card_offline))
        val data = source
        when {
            failed -> ErrorLine(stringResource(R.string.link_screen_load_failed))
            data == null -> Loading()
            else -> key(media.ownerIdentity, id, propagation) { CardEditor(data, media, active, export, save, loaded, start) }
        }
    }
}

@Composable
internal fun CardEditor(data: CardSource, media: YearMediaAccess, active: ActiveRecords, export: CardExport,
    save: YearSaveController, revision: Long?, start: CardPairStart? = null) {
    val prefs = remember { media.app.getSharedPreferences("share-card", 0) }
    var mode by rememberSaveable { mutableStateOf(if (start == null) CardMode.Picture else CardMode.Pair) }
    var name by rememberSaveable { mutableStateOf(data.name) }
    var caption by rememberSaveable { mutableStateOf(data.words.line.orEmpty()) }
    var pairCaption by rememberSaveable { mutableStateOf<String?>(null) }
    // Null follows the photos as they are now, until some are picked
    var methodIds by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var how by rememberSaveable { mutableStateOf(data.method?.how.orEmpty()) }
    var medium by rememberSaveable { mutableStateOf(data.method?.medium.orEmpty()) }
    var playing by rememberSaveable { mutableStateOf(ValueAnimator.areAnimatorsEnabled()) }
    var single by rememberSaveable { mutableStateOf<String?>(null) }
    var noPhoto by rememberSaveable { mutableStateOf(false) }
    var pair by rememberSaveable { mutableStateOf(start?.let { listOf(it.before, it.after) }) }
    var video by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var pictureSize by rememberSaveable { mutableStateOf(prefs.getString("picture", null) ?: "1:1") }
    var videoSize by rememberSaveable { mutableStateOf(prefs.getString("video", null) ?: "9:16") }
    var speed by rememberSaveable {
        mutableStateOf(Speed.entries.find { it.name == prefs.getString("speed", null) } ?: Speed.Normal)
    }
    val photos = data.photos
    val options = buildList {
        add(CardMode.Picture to stringResource(R.string.share_card_picture))
        if (photos.size >= 2 || start != null && mode == CardMode.Pair) add(CardMode.Pair to stringResource(R.string.share_card_pair))
        if (photos.size >= 3) add(CardMode.Video to stringResource(R.string.share_card_video))
    }
    val current = mode.takeIf { m -> options.any { it.first == m } } ?: CardMode.Picture
    val movie = current == CardMode.Video
    val size = if (movie) videoSize else pictureSize
    val keys = remember(photos) { photos.mapTo(hashSetOf()) { it.id } }
    val method = current == CardMode.Picture && size == "2:3" && data.method != null
    val kind = if (method) CardMode.Method else current
    val picked = when (kind) {
        CardMode.Method -> methodIds?.filter { it in keys } ?: data.methodPhotos()
        CardMode.Picture -> listOfNotNull((single ?: data.cover)?.takeIf { it in keys && !noPhoto })
        CardMode.Pair -> pair?.filter { it in keys } ?: listOfNotNull(photos.firstOrNull()?.id, photos.lastOrNull()?.id).distinct()
        CardMode.Video -> video?.filter { it in keys } ?: spread(photos)
    }
    val context = LocalContext.current
    val line = when (kind) {
        CardMode.Pair -> pairCaption ?: start?.takeIf { it.before in picked && it.after in picked }?.line ?: remember(photos, picked) {
            val chosen = photos.filter { it.id in picked }
            apart(chosen.firstOrNull()?.day, chosen.lastOrNull()?.day, context.cardText())
        }
        CardMode.Method -> listOfNotNull(how.trim().ifBlank { null }, medium.trim().ifBlank { null }).joinToString("\n")
        else -> caption
    }
    val valid = current == CardMode.Picture || picked.size >= 2
    val plan = remember(data, current, size, speed, name, line, picked) {
        if (valid) data.plan(kind, size, speed, name, line, picked) else null
    }
    LaunchedEffect(plan) {
        if (export.isNew(plan)) save.forget()
        export.follow(plan)
    }
    val enabled = !export.busy && !save.busy
    if (options.size > 1) Chips(options, { it == current }, { mode = it }, enabled)
    if (plan != null) CardPreview(plan, media, enabled, movie && playing) { playing = !playing }
    if (export.changed) ErrorLine(stringResource(R.string.share_card_changed))
    if (data.missing > 0 || start != null && current == CardMode.Pair && !valid) Muted(stringResource(R.string.share_card_missing))
    if (photos.any { it.small && it.id in picked }) Muted(stringResource(R.string.share_card_small))
    if (photos.isNotEmpty() && kind == CardMode.Picture) {
        Chips(listOf(true to stringResource(R.string.share_card_none)), { picked.isEmpty() }, {
            noPhoto = picked.isNotEmpty()
            single = null
        }, enabled)
    }
    if (photos.size > 1 || method && photos.isNotEmpty()) {
        if (method) Text(stringResource(R.string.share_card_three))
        if (movie) Text(stringResource(R.string.share_card_selected, picked.size, photos.size))
        if (current == CardMode.Pair) Text(stringResource(R.string.share_card_two))
        PhotoChoices(photos, picked, active, media, enabled, kind) { id ->
            when (kind) {
                CardMode.Method -> methodIds = if (id in picked) picked - id else picked + id
                CardMode.Picture -> { single = id; noPhoto = false }
                CardMode.Pair -> pair = if (id in picked) picked - id else (picked + id).takeLast(2)
                CardMode.Video -> video = togglePhoto(picked, id)
            }
        }
    }
    Text(stringResource(R.string.numbers_year_size))
    val sizes = YearCardFormat.entries.map { it.label } + if (movie) emptyList() else listOf("2:3")
    Chips(sizes.map { it to it }, { it == size }, {
        if (movie) videoSize = it else pictureSize = it
        prefs.edit().putString(if (movie) "video" else "picture", it).apply()
    }, enabled)
    if (movie) {
        Text(stringResource(R.string.share_card_speed))
        Chips(listOf(Speed.Slow to stringResource(R.string.share_card_slow),
            Speed.Normal to stringResource(R.string.share_card_normal), Speed.Fast to stringResource(R.string.share_card_fast)),
            { it == speed }, { speed = it; prefs.edit().putString("speed", it.name).apply() }, enabled)
    }
    OutlinedTextField(name, { name = it.take(80) }, Modifier.fillMaxWidth(), enabled = enabled,
        label = { Text(stringResource(R.string.share_card_name)) }, singleLine = true)
    if (method) {
        OutlinedTextField(how, { how = it.take(80) }, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
            label = { Text(stringResource(R.string.share_card_how)) })
        OutlinedTextField(medium, { medium = it.take(80) }, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
            label = { Text(stringResource(R.string.share_card_medium)) })
    } else {
        OutlinedTextField(line, {
            val edit = it.take(200).replace('\n', ' ')
            if (current == CardMode.Pair) pairCaption = edit else caption = edit
        }, Modifier.fillMaxWidth(), enabled = enabled, label = { Text(stringResource(R.string.share_card_line)) })
    }
    ExportActions(plan, media, export, save, revision) {
        // A photo that syncs in later must not change a card that is made, or a save waiting for its place fails
        when (kind) {
            CardMode.Method -> methodIds = picked
            CardMode.Picture -> { single = picked.firstOrNull(); noPhoto = picked.isEmpty() }
            CardMode.Pair -> pair = picked
            CardMode.Video -> video = picked
        }
    }
    data.paste?.let { paste ->
        CardPasteEditor(paste, name.trim().ifEmpty { data.name }, active.space.id, visible = !movie,
            checkOwner = media::checkOwner)
    }
}

@Composable
private fun PhotoChoices(photos: List<CardPhoto>, picked: List<String>, active: ActiveRecords,
    media: YearMediaAccess, enabled: Boolean, mode: CardMode, pick: (String) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(photos, key = { _, photo -> photo.id }) { index, photo ->
            val selected = photo.id in picked
            val label = stringResource(R.string.share_card_pick, index + 1, photo.date)
            val canTap = enabled && when (mode) {
                CardMode.Video -> if (selected) picked.size > 2 else picked.size < MAX_PHOTOS
                CardMode.Method -> selected || picked.size < 3
                else -> true
            }
            Box(Modifier.size(76.dp).semantics { contentDescription = label }
                .toggleable(selected, canTap, Role.Checkbox) { pick(photo.id) }) {
                LocalPhoto(media.app.media, active.space, PlantPicture(photo.id, null, null), "", Modifier.fillMaxSize(), inRow = true)
                if (selected) {
                    Box(Modifier.fillMaxSize().border(3.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.medium))
                    Surface(color = MaterialTheme.colorScheme.primary, shape = MaterialTheme.shapes.small) {
                        Icon(painterResource(R.drawable.ic_check), null)
                    }
                }
            }
        }
    }
}

@Composable
private fun CardPreview(plan: CardPlan, media: YearMediaAccess, enabled: Boolean, playing: Boolean, toggle: () -> Unit) {
    var drawn by remember { mutableStateOf<DrawnYearArtwork?>(null) }
    var failed by remember { mutableStateOf(false) }
    var index by remember(plan.cards.map { it.photos }) { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(plan, media, playing, enabled, lifecycle) {
        failed = false
        try {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                do {
                    val card = plan.cards[index]
                    drawn = withContext(Dispatchers.IO) { drawYearArtwork(card, 432, media::photo) }
                    if (!playing || !enabled) break
                    delay(plan.shots[index].holdMillis)
                    index = (index + 1) % plan.cards.size
                } while (isActive)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    val card = plan.cards.first()
    val ratio = if (card.pin) 2f / 3 else card.format.width.toFloat() / card.format.height
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Crossfade(drawn, Modifier.widthIn(max = 280.dp).fillMaxWidth().aspectRatio(ratio),
            animationSpec = tween(if (plan.video) plan.speed.fade.toInt() else 0), label = "card") {
            if (it != null) Image(it.bitmap.asImageBitmap(), plan.cards[index].card.spoken, Modifier.fillMaxSize())
        }
    }
    if (failed) ErrorLine(stringResource(R.string.numbers_year_export_failed))
    if (plan.video) SecondaryButton(stringResource(if (playing) R.string.share_card_stop else R.string.share_card_play),
        enabled, toggle)
}

@Composable
private fun ExportActions(plan: CardPlan?, media: YearMediaAccess, export: CardExport,
    save: YearSaveController, revision: Long?, holdPhotos: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snapshot = plan?.let { YearSaveSnapshot(0, it.cards, media, revision, it.speed.name) }
    SideEffect { if (snapshot == null) save.unavailable() else save.publish(snapshot) }
    var preparing by remember { mutableStateOf(false) }
    YearSaveMessage(save)
    val file = plan?.let(export::file)
    val currentPlan by rememberUpdatedState(plan)
    fun useFile(action: suspend () -> Unit) {
        if (preparing || plan == null) return
        preparing = true
        scope.launch {
            try {
                export.checkReady(plan, media)
                check(currentPlan == plan)
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                export.clear()
                export.failed = true
            } finally {
                preparing = false
            }
        }
    }
    Announced {
        if (export.failed) ErrorLine(stringResource(R.string.share_card_failed))
    }
    when {
        export.busy -> {
            LinearProgressIndicator(progress = { export.progress }, modifier = Modifier.fillMaxWidth())
            SecondaryButton(stringResource(R.string.cancel), true, export::clear)
        }
        save.busy || preparing -> Loading()
        plan == null -> Unit
        file != null -> Buttons {
            PrimaryButton(stringResource(R.string.publish_share), true, {
                useFile {
                    val intent = yearShareIntent(context, listOf(file), plan.mime)
                    context.startActivity(Intent.createChooser(intent, null))
                    export.shared()
                }
            })
            SecondaryButton(stringResource(R.string.numbers_year_save), true, {
                useFile { save.save(file, plan.mime, checkNotNull(snapshot)) }
            })
        }
        plan.video && !remember(plan.cards.first().format) { yearVideoAvailable(plan.cards.first()) } ->
            Muted(stringResource(R.string.numbers_year_video_unsupported))
        else -> PrimaryButton(stringResource(if (plan.video) R.string.numbers_year_make_video else R.string.share_card_make),
            true, {
                save.forget()
                holdPhotos()
                export.make(plan, media)
            })
    }
}
