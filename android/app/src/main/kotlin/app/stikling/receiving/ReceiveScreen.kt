package app.stikling.receiving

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
import app.stikling.ActiveRecords
import app.stikling.core.storage.RecordKey
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.model.NameQualifier
import app.stikling.core.model.Plant
import app.stikling.core.receiving.ShareCopy
import app.stikling.plantform.GuardForm
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.problems.*
import app.stikling.today.SubjectNames
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

@Composable
internal fun ReceiveScreen(
    app: StiklingApplication, active: ActiveRecords, initial: String?, back: () -> Unit,
    api: SharedCopies = remember { SharedCopies() }, open: (String) -> Unit,
) {
    var link by rememberSaveable { mutableStateOf(initial?.let { "https://stikling.app/received/$it" }.orEmpty()) }
    var token by rememberSaveable { mutableStateOf(initial) }
    var attempt by remember { mutableIntStateOf(0) }
    var copy by remember(active, token) { mutableStateOf<ShareCopy?>(null) }
    var checked by remember(active, token) { mutableStateOf<ReceiveCheck?>(null) }
    var session by remember(active, token) { mutableStateOf<ReceiveSession?>(null) }
    var error by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var interrupted by rememberSaveable { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0 to 0) }
    var nickname by rememberSaveable { mutableStateOf("") }
    var giver by rememberSaveable { mutableStateOf("") }
    var location by rememberSaveable { mutableStateOf("") }
    var count by rememberSaveable { mutableStateOf("1") }
    val scope = rememberCoroutineScope()
    val forms = LocalUnsavedForms.current
    val visit = rememberSaveable { UUID.randomUUID().toString() }
    val dirty = checked?.here != true && (nickname.isNotEmpty() || giver.isNotEmpty() || location.isNotEmpty() || count != "1")
    GuardForm(visit, active.space.id, null, dirty || busy, false, {}, saving = busy)
    fun close() {
        if (!busy) forms?.ask({ form, _ -> form.id == visit }, back) ?: back()
    }
    BackHandler { close() }
    LaunchedEffect(active, token, attempt) {
        val key = token ?: return@LaunchedEffect
        error = null
        try {
            val loaded = copy ?: api.copy(key)
            val (service, state) = withContext(Dispatchers.IO) {
                val service = ReceiveSession(app.records.open(), app.media, active, { app.sync.state.value.active }) {
                    app.sync.localWrite(active)
                }
                service to service.checkCopy(loaded)
            }
            session = service
            checked = state
            copy = loaded
            if (interrupted && !busy) {
                interrupted = false
                if (!state.here) error = R.string.receive_interrupted
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = when ((e as? LinkFailure)?.problem) {
                LinkError.NotFound -> R.string.receive_not_found
                LinkError.Gone -> R.string.receive_gone
                else -> R.string.receive_offline
            }
        }
    }

    Page {
        BackButton(stringResource(R.string.more), ::close, !busy)
        Title(stringResource(R.string.receive_title))
        Muted(stringResource(R.string.receive_intro))
        val key = token
        val loaded = copy
        val state = checked
        val service = session
        if (key == null || loaded == null) {
            Field(stringResource(R.string.receive_link), link, { link = it.take(512); token = null; error = null })
            if (key != null && error == null) LinearProgressIndicator()
            else PrimaryButton(stringResource(R.string.receive_preview), true, {
                val value = receivedToken(link.trim())
                if (value == null) error = R.string.receive_invalid
                else { token = value; attempt++ }
            })
        } else if (state != null && service != null) {
            Preview(loaded, key, api)
            fun arrive() {
                forms?.forget(visit)
                open((if (loaded.plant) "plant:" else "propagation:") + loaded.localId)
            }
            fun save() {
                if (busy || !active.canEdit) return
                val form = ReceiveForm(nickname, giver, location, count.toIntOrNull() ?: 1)
                busy = true
                interrupted = true
                error = null
                progress = 0 to 0
                scope.launch {
                    try {
                        val after = withContext(Dispatchers.IO) {
                            val dir = File(app.cacheDir.resolve("received"), UUID.randomUUID().toString())
                            try {
                                check(dir.mkdirs())
                                val fetched = service.download(state, dir, { api.photo(key, it) }) { done, total ->
                                    progress = done to total
                                }
                                app.sync.commitReceived(active) {
                                    service.commit(loaded, state, form, dir, fetched)
                                }
                                service.checkCopy(loaded)
                            } finally {
                                dir.deleteRecursively()
                            }
                        }
                        checked = after
                        if (after.here && after.missing.isEmpty()) arrive()
                        else error = R.string.receive_partial
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (e is PendingImages) checked = state.copy(subject = withContext(Dispatchers.IO) {
                            app.records.open().find(RecordKey(active.space, loaded.kind, loaded.localId))
                        })
                        error = when (e) {
                            is PendingImages -> R.string.receive_pending
                            is ChangedCopy -> R.string.receive_changed
                            else -> R.string.receive_failed
                        }
                    } finally {
                        interrupted = false
                        busy = false
                    }
                }
            }
            when {
                busy -> {
                    LinearProgressIndicator()
                    if (progress.second > 0) Muted(stringResource(R.string.receive_progress, progress.first, progress.second))
                }
                state.here -> {
                    Heading(stringResource(R.string.receive_here))
                    PrimaryButton(stringResource(R.string.receive_open), true, ::arrive)
                    if (state.missing.isNotEmpty()) {
                        Body(stringResource(R.string.receive_missing, state.missing.size))
                        if (active.canEdit) SecondaryButton(stringResource(R.string.receive_fetch), true, ::save)
                    }
                }
                active.canEdit -> {
                    val deleted = state.subject != null
                    Body(stringResource(if (deleted) R.string.receive_deleted else R.string.receive_once))
                    Field(stringResource(R.string.receive_name), nickname, { nickname = it }, placeholder = loaded.name.takeIf { loaded.genus.isNullOrBlank() })
                    Field(stringResource(R.string.receive_giver), giver, { giver = it })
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
        error?.let {
            ErrorLine(stringResource(it))
            if (it == R.string.receive_changed || it == R.string.receive_failed) {
                SecondaryButton(stringResource(R.string.receive_reload), !busy, { attempt++ })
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
        val date = java.time.format.DateTimeFormatter.ofPattern(stringResource(R.string.all_photos_format_day),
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
