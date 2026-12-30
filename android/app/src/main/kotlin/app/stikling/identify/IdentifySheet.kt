package app.stikling.identify

import android.Manifest
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.ActiveRecords
import app.stikling.FormSheet
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.account.SignIn
import app.stikling.core.care.SubjectType
import app.stikling.core.plants.PlantPicture
import app.stikling.core.storage.RawRecord
import app.stikling.edits.sheetOwner
import app.stikling.photos.*
import app.stikling.plants.PagePhotos
import java.io.File
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.*
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

internal val LocalIdentificationSignIn = staticCompositionLocalOf<SignIn?> { null }

internal typealias SaveSuggestion = suspend (ActiveRecords, RawRecord, Suggestion) -> Unit

@Composable
internal fun IdentifyButton(
    id: String, type: SubjectType,
    /** Where the photos of the form it is on wait until that is saved. */
    formPhotos: PhotoTarget? = null,
    save: SaveSuggestion? = null, fill: ((Suggestion) -> Unit)? = null,
) {
    identification(id, type, formPhotos, save, fill)?.invoke()
}

/**
 * A name from a photo for one plant or propagation. The sheet is composed here, so call it where it stays on the screen,
 * not in a list, or a turn of the phone closes it. Gives the button that opens it, or null for someone who can't use it.
 */
@Composable
internal fun identification(
    id: String, type: SubjectType, formPhotos: PhotoTarget? = null,
    save: SaveSuggestion? = null, fill: ((Suggestion) -> Unit)? = null,
): (@Composable () -> Unit)? {
    val app = LocalContext.current.applicationContext as? StiklingApplication ?: return null
    val status by app.sync.state.collectAsStateWithLifecycle()
    val active = status.active?.takeIf { it.canEdit } ?: return null
    return key(type, id) {
        // Saved with the screen, so the sheet and its photo come back when Android stopped the app behind the camera.
        // Both are only for the same plant or propagation, collection and person. The sign-in itself is a new object then.
        val owner = active.copy(role = null).sheetOwner
        var openFor by rememberSaveable { mutableStateOf<String?>(null) }
        var shot by rememberSaveable { mutableStateOf<String?>(null) }
        var taken by rememberSaveable { mutableStateOf<String?>(null) }
        var chosen by rememberSaveable { mutableStateOf<String?>(null) }
        // Outside the sheet, whose place in the screen is another one in each process
        val camera = rememberLauncherForActivityResult(TakeOnePicture()) { ok ->
            val file = shot?.let(::File) ?: return@rememberLauncherForActivityResult
            shot = null
            if (ok && openFor == owner) taken = file.path else file.delete()
        }
        fun capture(file: File) {
            shot = file.path
            camera.launch(FileProvider.getUriForFile(app, PhotoInbox.authority(app), file))
        }
        val permission = rememberLauncherForActivityResult(RequestPermission()) { granted ->
            val file = shot?.let(::File) ?: return@rememberLauncherForActivityResult
            if (granted && openFor == owner) {
                try {
                    capture(file)
                    return@rememberLauncherForActivityResult
                } catch (_: Exception) {
                    Toast.makeText(app, R.string.photos_no_app, Toast.LENGTH_LONG).show()
                }
            } else if (!granted) {
                Toast.makeText(app, R.string.camera_denied, Toast.LENGTH_LONG).show()
            }
            shot = null
            file.delete()
        }
        val gallery = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
            if (uri != null && openFor == owner) chosen = uri.toString()
        }
        if (openFor != null && openFor != owner) SideEffect { openFor = null }
        if (openFor == owner) {
            val target = PhotoTarget(active.space, type, id)
            val sources = PhotoSources(
                taken, chosen, received = { taken = null; chosen = null },
                take = { file ->
                    if (app.cameraAllowed()) capture(file) else {
                        shot = file.path
                        permission.launch(Manifest.permission.CAMERA)
                    }
                },
                choose = { gallery.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
            )
            key(target, active) {
                IdentifySheet(app, active, target, formPhotos, save, fill, sources) {
                    openFor = null
                    taken = null
                    chosen = null
                }
            }
        }
        val button: @Composable () -> Unit = {
            TextButton(onClick = { openFor = owner }) {
                Icon(painterResource(R.drawable.ic_camera), null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.identify_button))
            }
        }
        button
    }
}

/** The camera and the gallery as the sheet sees them, with what one of them came back with until the sheet has it. */
private class PhotoSources(
    val taken: String?, val chosen: String?, val received: () -> Unit, val take: (File) -> Unit, val choose: () -> Unit,
)

/** A rotation must not cost a second request. No image or response goes into saved state. */
internal class IdentificationSession : ViewModel() {
    val busy = mutableStateOf(false)
    val answer = mutableStateOf<Answer?>(null)
    val opened = mutableStateOf<RawRecord?>(null)
    /** The new photo the answer is about. Its file goes with it. */
    val fresh = mutableStateOf<OriginalPhoto?>(null)
    val keep = mutableStateOf(false)
    /** What went wrong with a chosen name, said over the answer, which stays. */
    val trouble = mutableStateOf<Int?>(null)
    val saving = mutableStateOf(false)
    /** What was chosen, once everything about it is saved and the sheet can close. */
    val picked = mutableStateOf<Suggestion?>(null)
    var request: Job? = null
    /** Counts the times the sheet was closed, so what ends after that doesn't change the next opening. */
    var closings = 0
        private set

    fun forgetPhoto() {
        fresh.value?.file?.delete()
        fresh.value = null
    }

    override fun onCleared() = discard()

    fun discard() {
        closings++
        request?.cancel()
        request = null
        saving.value = false
        picked.value = null
        trouble.value = null
        busy.value = false
        answer.value = null
        opened.value = null
        forgetPhoto()
        keep.value = false
    }
}

@Composable
private fun IdentifySheet(
    app: StiklingApplication, active: ActiveRecords, target: PhotoTarget, formPhotos: PhotoTarget?,
    save: SaveSuggestion?, fill: ((Suggestion) -> Unit)?, sources: PhotoSources, close: () -> Unit,
) {
    val login = active.login
    val language = stringResource(R.string.today_language)
    val activity = LocalActivity.current
    val session: IdentificationSession = viewModel(key = "identify|$target|${active.hashCode()}")
    DisposableEffect(session) {
        onDispose { if (activity?.isChangingConfigurations != true) session.discard() }
    }
    var busy by session.busy
    var saving by session.saving
    var answer by session.answer
    var opened by session.opened
    val fresh by session.fresh
    var keep by session.keep
    var trouble by session.trouble
    // The form of a propagation has no such choice, as on the web
    val keepOn = if (fill == null) target else formPhotos?.takeIf { it.type == SubjectType.Plant }
    val current = { app.sync.state.value.active == active }
    fun failed(problem: Problem = Problem.Failed) {
        answer = Answer(problem = problem)
        session.forgetPhoto()
    }
    // [file] is this sheet's own copy of a new photo. It is gone afterwards unless the photo can be kept.
    fun send(file: File?, read: suspend () -> ReadPhoto?) {
        if (busy || saving || login == null || !current()) {
            file?.delete()
            return
        }
        answer = null
        session.forgetPhoto()
        keep = false
        trouble = null
        identificationLimits.reached(login)?.let {
            file?.delete()
            return failed(it)
        }
        busy = true
        session.request = session.viewModelScope.launch {
            try {
                if (fill == null) opened = checkNotNull(app.records.open().find(target.key))
                val photo = withContext(Dispatchers.IO) { read() } ?: return@launch failed(Problem.Missing)
                val result = identify(photo.jpeg, language, unauthorized = { token, retried -> app.account.unauthorized(login, token, retried) }) {
                    if (current()) app.account.accessToken(login) else null
                }
                identificationLimits.note(login, result)
                ensureActive()
                if (result.suggestions.isEmpty()) answer = result else {
                    val names = app.names.dictionary()
                    val everyday = app.names.everyday(language)
                    answer = Answer(result.suggestions.map {
                        val (g, s) = names.current(it.genus, it.species)
                        val common = everyday.of(g, s, null)
                        it.copy(genus = g ?: it.genus, species = s ?: it.species,
                            commonNames = common?.let(::listOf) ?: it.commonNames)
                    })
                    if (keepOn != null) session.fresh.value = photo.original
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) {
                failed()
            } finally { if (isActive) busy = false }
        }.also { job -> job.invokeOnCompletion { if (session.fresh.value?.file != file) file?.delete() } }
    }
    LaunchedEffect(sources.taken, sources.chosen) {
        val file = sources.taken?.let(::File)
        val uri = sources.chosen?.let(Uri::parse)
        if (file == null && uri == null) return@LaunchedEffect
        sources.received()
        if (file != null) send(file) { takenPhoto(file) }
        else if (uri != null) try {
            val copy = cameraFile(app.cacheDir)
            send(copy) { app.galleryPhoto(uri, copy) }
        } catch (_: Exception) { failed() }
    }
    fun pick(suggestion: Suggestion) {
        if (busy || saving || !current()) return
        saving = true
        trouble = null
        val photo = fresh
        val kept = photo.takeIf { keep }
        val row = opened
        session.fresh.value = null
        val opening = session.closings
        // The name and its photo are saved together, also when the page behind the sheet is drawn anew or left meanwhile
        session.viewModelScope.launch {
            withContext(NonCancellable) {
                var failure = false
                var lost: Int? = null
                var stored = row
                try {
                    if (fill == null) checkNotNull(save)(active, checkNotNull(row), suggestion)
                    if (kept != null && keepOn != null) lost = when (app.photos.keepIdentification(kept, keepOn)) {
                        KeptPhoto.Added -> null
                        KeptPhoto.Later -> R.string.identify_keep_later
                        KeptPhoto.No -> R.string.identify_keep_failed
                    }
                } catch (_: Exception) {
                    failure = true
                    // A synced change of the name is one reason, and the next tap goes by what is stored by then
                    stored = try { row?.let { app.records.open().find(it.key) } ?: row } catch (_: Exception) { row }
                }
                if (session.closings != opening) {
                    photo?.file?.delete()
                    return@withContext
                }
                saving = false
                if (failure) {
                    // The answer and the photo stay, so the name can be tapped again without a new request
                    session.fresh.value = photo
                    opened = stored
                    trouble = R.string.identify_save
                    return@withContext
                }
                photo?.file?.delete()
                keep = false
                // The form shows nothing about a photo that wasn't kept, so the name is chosen again without it. A page says it itself.
                if (lost != null && fill != null) trouble = lost else session.picked.value = suggestion
            }
        }
    }
    val picked by session.picked
    LaunchedEffect(picked) {
        picked?.let {
            fill?.invoke(it)
            close()
        }
    }
    FormSheet(close, saving = saving) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.identify_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            if (login == null || answer?.problem == Problem.Account) {
                Text(stringResource(R.string.identify_account))
                LocalIdentificationSignIn.current?.let {
                    Button(it.start, enabled = !it.busy) { Text(stringResource(R.string.sign_in)) }
                    if (it.failed) Text(stringResource(R.string.sign_in_failed))
                }
            } else {
                Text(stringResource(R.string.identify_consent))
                if (busy) Status(R.string.identify_busy)
                trouble?.let { Status(it) }
                answer?.let { result ->
                    IdentificationResults(result, fresh != null, keep, { keep = it }, !saving, ::pick)
                }
                if (!busy && !saving) {
                    Button({
                        var file: File? = null
                        try {
                            file = cameraShot(app.cacheDir)
                            sources.take(file)
                        } catch (_: Exception) {
                            file?.delete()
                            failed()
                        }
                    }) { Text(stringResource(R.string.identify_take)) }
                    OutlineButton({
                        try { sources.choose() }
                        catch (_: Exception) { failed() }
                    }) { Text(stringResource(R.string.identify_choose)) }
                    ExistingPictures(app, target, formPhotos) { read -> send(null) { read()?.let { ReadPhoto(it) } } }
                }
            }
            val uri = androidx.compose.ui.platform.LocalUriHandler.current
            TextButton({ runCatching { uri.openUri("https://plantnet.org") } }) {
                Text(stringResource(R.string.identify_credit))
            }
        }
    }
}

@Composable
private fun ExistingPictures(app: StiklingApplication, target: PhotoTarget, formPhotos: PhotoTarget?, choose: (suspend () -> ByteArray?) -> Unit) {
    val photos by app.photos.state.collectAsStateWithLifecycle()
    val waiting = photos.waiting.orEmpty().filter { formPhotos != null && it.draft == formPhotos.id && it.draftType == formPhotos.type }
    val saved by produceState(emptyList<PlantPicture>(), target) {
        try { value = app.savedPictures(target) }
        catch (e: CancellationException) { throw e } catch (_: Exception) { value = emptyList() }
    }
    if (waiting.isEmpty() && saved.isEmpty()) return
    val pages = remember(target) { PagePhotos(app.media, target.space) { false } }
    val zone = TimeZone.currentSystemDefault()
    val now = Clock.System.now()
    val several = waiting.size + saved.size > 1
    @Composable
    fun label(number: Int, takenAt: Instant) = if (!several) stringResource(R.string.identify_alt) else stringResource(
        R.string.photos_tile, number,
        takenText(takenAt.toLocalDateTime(zone).date, now, zone).replaceFirstChar { it.lowercase() },
    )
    Text(stringResource(R.string.identify_existing))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        waiting.asReversed().forEachIndexed { index, photo ->
            val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, photo.id) {
                value = app.photoCache.decodeFile(photo.thumbnail, 360)
            }
            bitmap?.let {
                ExistingPicture(label(index + 1, photo.photo.taken(now, zone).first.instant), { choose { PhotoConverter.identification(photo.full) } }) {
                    Image(it, null, Modifier.fillMaxSize())
                }
            }
        }
        saved.forEachIndexed { index, photo ->
            ExistingPicture(label(waiting.size + index + 1, checkNotNull(photo.takenAt)), { choose { app.savedJpeg(target, photo.id) } }) {
                pages.Show(photo, "", Modifier.fillMaxSize())
            }
        }
    }
}

/** One thing to a screen reader, read as [label], whatever is drawn inside. */
@Composable
private fun ExistingPicture(label: String, choose: () -> Unit, picture: @Composable () -> Unit) {
    Box(Modifier.size(80.dp).clickable(role = Role.Button, onClick = choose).semantics { contentDescription = label }) {
        Box(Modifier.matchParentSize().clearAndSetSemantics {}) { picture() }
    }
}

@Composable
private fun Status(message: Int) = Text(stringResource(message), Modifier.semantics { liveRegion = LiveRegionMode.Polite })

@Composable
internal fun IdentificationResults(
    answer: Answer, canKeep: Boolean, keep: Boolean, setKeep: (Boolean) -> Unit, enabled: Boolean, pick: (Suggestion) -> Unit,
) {
    if (answer.suggestions.isEmpty()) {
        Status(when (answer.problem) {
            null -> R.string.identify_no_match
            Problem.Offline -> R.string.identify_offline
            Problem.Person -> R.string.identify_person
            Problem.Total -> R.string.identify_total
            Problem.Account -> R.string.identify_account
            Problem.Unavailable -> R.string.identify_unavailable
            Problem.Missing -> R.string.identify_missing
            Problem.Failed -> R.string.identify_failed
        })
        return
    }
    Status(R.string.identify_results)
    if (canKeep) Row(Modifier.fillMaxWidth().toggleable(keep, enabled = enabled, role = Role.Checkbox, onValueChange = setKeep),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Checkbox(keep, null)
        Text(stringResource(R.string.identify_keep))
    }
    for (name in answer.suggestions) {
        OutlineButton({ pick(name) }, Modifier.fillMaxWidth(), enabled = enabled) {
            Column {
                name.commonNames.firstOrNull()?.let { Text(it) }
                Text("${name.genus} ${name.species}", fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)
                Text(stringResource(when {
                    name.score >= 0.5 -> R.string.identify_good
                    name.score >= 0.15 -> R.string.identify_possible
                    else -> R.string.identify_long
                }))
            }
        }
    }
    Text(stringResource(R.string.identify_species))
}
