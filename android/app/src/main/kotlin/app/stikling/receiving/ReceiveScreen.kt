package app.stikling.receiving

import app.stikling.displayFormats
import app.stikling.LocalMenuLabel
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.stikling.core.receiving.SharedFrame
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.ActiveRecords
import app.stikling.Announced
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.model.NameQualifier
import app.stikling.core.model.Plant
import app.stikling.core.receiving.ShareCopy
import app.stikling.plantform.GuardForm
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.problems.*
import app.stikling.today.SubjectNames
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

@Composable
internal fun ReceiveScreen(
    app: StiklingApplication, active: ActiveRecords, initial: String?, back: () -> Unit,
    api: SharedCopies = remember { SharedCopies() }, unreadLink: String? = null, open: (String) -> Unit,
) {
    key(active.space.id, active.personId, initial, unreadLink) {
        LocalReceivePage(app, active, initial, back, api, unreadLink, open)
    }
}

@Composable
private fun LocalReceivePage(
    app: StiklingApplication, active: ActiveRecords, initial: String?, back: () -> Unit,
    api: SharedCopies, unreadLink: String?, open: (String) -> Unit,
) {
    var link by rememberSaveable {
        mutableStateOf(initial?.let { "https://stikling.app/received/$it" } ?: unreadLink.orEmpty())
    }
    var token by rememberSaveable { mutableStateOf(initial) }
    var interrupted by rememberSaveable { mutableStateOf(false) }
    var nickname by rememberSaveable { mutableStateOf("") }
    var giver by rememberSaveable { mutableStateOf("") }
    var location by rememberSaveable { mutableStateOf("") }
    var count by rememberSaveable { mutableStateOf("1") }
    val forms = LocalUnsavedForms.current
    val visit = rememberSaveable { UUID.randomUUID().toString() }
    val work = viewModel<ReceiveWork>(key = "receive|${active.space.id}|${active.personId}").page(visit, R.string.receive_invalid.takeIf { unreadLink != null })
    val busy = work.busy
    val shown = work.shown(active, token)
    val partial = shown?.takeIf { work.error == R.string.receive_partial && it.check.here && it.check.missing.isNotEmpty() }
    val dirty = shown?.check?.here != true && (nickname.isNotEmpty() || giver.isNotEmpty() || location.isNotEmpty() || count != "1")
    GuardForm(visit, active.space.id, null, dirty || busy, false, {}, saving = busy)
    fun close() {
        if (!busy) forms?.ask({ form, _ -> form.id == visit }, back) ?: back()
    }
    BackHandler { close() }
    val collection by app.collectionView.collectAsStateWithLifecycle()
    LaunchedEffect(active, token, work.attempt, busy, collection.revision) {
        val key = token ?: return@LaunchedEffect
        val before = work.shown(active, key)?.check
        work.load(app, active, key, api)
        val loaded = work.shown(active, key) ?: return@LaunchedEffect
        // The room that was picked has a new name or is gone, and saving would make it again.
        if (!busy && !loaded.check.here && loaded.check.lostLocation(before, location)) work.error = R.string.receive_changed
        if (interrupted && !work.started) {
            interrupted = false
            if (!loaded.check.here) work.error = R.string.receive_interrupted
        }
    }
    // Saved with the page, so it is still set if Android stops the app during a save.
    LaunchedEffect(busy) { if (work.started) interrupted = busy }

    Page {
        BackButton(stringResource(LocalMenuLabel.current), ::close, !busy)
        Title(stringResource(R.string.receive_title))
        Muted(stringResource(R.string.receive_intro))
        val key = token
        if (key == null || shown == null) {
            Field(stringResource(R.string.receive_link), link, { link = it.take(512); token = null; work.error = null })
            if (key != null && work.error == null) LinearProgressIndicator()
            else PrimaryButton(stringResource(R.string.receive_preview), true, {
                val value = receivedToken(link.trim())
                if (value == null) work.error = R.string.receive_invalid
                else { token = value; work.attempt++ }
            })
        } else {
            val loaded = shown.copy
            val state = shown.check
            Preview(loaded, key, api)
            fun arrive() {
                forms?.forget(visit)
                open((if (loaded.plant) "plant:" else "propagation:") + loaded.localId)
            }
            LaunchedEffect(work.arrived) {
                if (work.arrived) {
                    work.arrived = false
                    arrive()
                }
            }
            fun save() = work.save(app, active, ReceiveForm(nickname, giver, location, count.toIntOrNull() ?: 1), api)
            if (busy) {
                val (done, total) = work.progress
                if (total > 0) LinearProgressIndicator(progress = { (done.toFloat() / total).coerceIn(0f, 1f) })
                else LinearProgressIndicator()
            }
            Announced {
                val (done, total) = work.progress
                if (busy) Muted(when {
                    work.syncing -> stringResource(R.string.receive_syncing)
                    total > 0 -> stringResource(R.string.receive_progress, done, total)
                    else -> stringResource(R.string.receive_saving)
                })
                else if (state.here) Heading(stringResource(R.string.receive_here))
            }
            when {
                busy -> SecondaryButton(stringResource(R.string.cancel), !work.cancelling, work::cancel)
                state.here -> {
                    PrimaryButton(stringResource(if (partial == null) R.string.receive_open else R.string.received_open_anyway), true, ::arrive)
                    if (state.missing.isNotEmpty()) {
                        if (partial == null) Body(stringResource(R.string.receive_missing, state.missing.size))
                        if (active.canEdit) SecondaryButton(stringResource(R.string.receive_fetch), true, ::save)
                    }
                }
                active.canEdit -> {
                    val deleted = state.subject != null
                    Heading(stringResource(R.string.received_add_heading))
                    Body(stringResource(if (deleted) R.string.receive_deleted else R.string.receive_once))
                    Heading(stringResource(R.string.received_make_yours))
                    Field(stringResource(R.string.receive_name), nickname, { nickname = it },
                        placeholder = if (loaded.genus.isNullOrBlank()) loaded.name else stringResource(R.string.received_nickname_example),
                        hint = stringResource(R.string.received_nickname_hint))
                    Field(stringResource(R.string.receive_giver), giver, { giver = it },
                        placeholder = stringResource(R.string.received_giver_example), hint = stringResource(R.string.received_giver_hint))
                    if (!loaded.plant) Field(stringResource(R.string.receive_count), count, { count = it }, number = true)
                    Field(stringResource(R.string.receive_location), location, { location = it }, hint = stringResource(R.string.receive_hint))
                    Chips(state.locations.filter { it.contains(location, true) }.take(8).map { it to it },
                        { it == location }, { location = it })
                    PrimaryButton(stringResource(if (deleted) R.string.receive_restore else R.string.receive_add),
                        loaded.plant || (count.toIntOrNull() ?: 0) > 0, ::save)
                }
                else -> Muted(stringResource(R.string.receive_read_only))
            }
        }
        work.error?.let {
            if (partial == null) ErrorLine(stringResource(it)) else {
                val all = partial.copy.photos.size
                val missing = partial.check.missing.size
                ErrorLine(stringResource(R.string.received_partly, all - missing, all, missing))
            }
            if (it == R.string.receive_changed || it == R.string.receive_failed) {
                SecondaryButton(stringResource(R.string.receive_reload), !busy, { work.attempt++ })
            }
        }
    }
}

@Composable
private fun Preview(copy: ShareCopy, token: String, api: SharedCopies) {
    val slots = remember { Semaphore(2) }
    val name = SubjectNames(LocalResources.current).plant(Plant(copy.localId, genus = copy.genus,
        species = copy.species, cultivar = copy.cultivar, nameNote = copy.nameNote,
        nameQualifier = NameQualifier.entries.find { it.name == copy.nameQualifier }))
    Panel {
        copy.coverPhotoId?.let {
            PreviewImage(api, token, it, slots, Modifier.fillMaxWidth().height(220.dp), copy.name,
                copy.photos.firstOrNull { photo -> photo.id == it }?.frame)
        }
        Heading(copy.name)
        if (!copy.genus.isNullOrBlank() || !copy.nameNote.isNullOrBlank() || copy.nameQualifier == "Unknown") Muted(name.text)
        val notes = remember(copy) { copy.items.count { it.kind == "Note" } }
        if (copy.photos.isNotEmpty() || notes > 0) Body(stringResource(R.string.receive_counts, copy.photos.size, notes))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (photo in copy.photos.take(6)) PreviewImage(api, token, photo.id, slots, Modifier.weight(1f).aspectRatio(1f), null)
            repeat((6 - copy.photos.size).coerceIn(0, 5)) { Spacer(Modifier.weight(1f)) }
        }
        if (copy.photos.size > 6) Muted(stringResource(R.string.receive_more, copy.photos.size - 6))
        val date = displayFormats.date(stringResource(R.string.all_photos_format_day),
            LocalResources.current.configuration.locales[0])
        for (item in remember(copy) { copy.items.filter { it.kind == "Milestone" } }) {
            Body(item.text.orEmpty())
            Muted(listOfNotNull(date.format(java.time.LocalDate.parse(item.day)), item.dayCount).joinToString(" · "))
        }
    }
}

@Composable
private fun PreviewImage(api: SharedCopies, token: String, id: String, slots: Semaphore, modifier: Modifier, label: String?, frame: SharedFrame? = null) {
    val image by produceState<ImageBitmap?>(null, token, id) {
        try {
            value = withContext(Dispatchers.IO) {
                slots.withPermit {
                    val bytes = api.photo(token, id)
                    val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    require(options.outWidth in 1..4096 && options.outHeight in 1..4096)
                    options.inJustDecodeBounds = false
                    val side = if (label == null) 180 else 768
                    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > side * 2)
                        options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
                }
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { value = null }
    }
    val bitmap = image
    when {
        bitmap == null -> Spacer(modifier)
        frame == null -> Image(bitmap, label, modifier, contentScale = ContentScale.Crop)
        else -> Canvas(modifier.clipToBounds().semantics { contentDescription = label.orEmpty() }) {
            val scale = maxOf(size.width / bitmap.width, size.height / bitmap.height) * frame.zoom.coerceIn(1.0, 4.0)
            val width = (scale * bitmap.width).roundToInt()
            val height = (scale * bitmap.height).roundToInt()
            fun offset(side: Float, full: Int, focus: Double) =
                (side / 2 - focus.coerceIn(0.0, 1.0) * full).roundToInt().coerceIn(minOf(0, side.roundToInt() - full), 0)
            drawImage(bitmap, dstOffset = IntOffset(offset(size.width, width, frame.x), offset(size.height, height, frame.y)),
                dstSize = IntSize(width, height))
        }
    }
}
