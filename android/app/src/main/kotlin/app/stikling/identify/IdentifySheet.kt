package app.stikling.identify

import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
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
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.account.SignIn
import app.stikling.core.care.SubjectType
import app.stikling.core.plants.PlantPicture
import app.stikling.core.storage.RawRecord
import app.stikling.photos.*
import app.stikling.plants.PagePhotos
import java.io.File
import kotlinx.coroutines.*

internal val LocalIdentificationSignIn = staticCompositionLocalOf<SignIn?> { null }

internal typealias SaveSuggestion = suspend (ActiveRecords, RawRecord, Suggestion) -> Unit

@Composable
internal fun IdentifyButton(
    id: String, type: SubjectType, draft: Boolean = false,
    save: SaveSuggestion? = null, fill: ((Suggestion) -> Unit)? = null,
) {
    val app = LocalContext.current.applicationContext as? StiklingApplication ?: return
    val status by app.sync.state.collectAsStateWithLifecycle()
    val active = status.active?.takeIf { it.canEdit } ?: return
    val target = PhotoTarget(active.space, type, id, draft)
    var open by rememberSaveable(id, active.space.id) { mutableStateOf(false) }
    TextButton(onClick = { open = true }) {
        Icon(painterResource(R.drawable.ic_camera), null, Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.identify_button))
    }
    if (open) key(target, active) {
        IdentifySheet(app, active, target, save, fill) { open = false }
    }
}

/** A rotation must not cost a second request. No image or response goes into saved state. */
internal class IdentificationSession : ViewModel() {
    val busy = mutableStateOf(false)
    val answer = mutableStateOf<Answer?>(null)
    val opened = mutableStateOf<RawRecord?>(null)
    val fresh = mutableStateOf<ByteArray?>(null)
    val keep = mutableStateOf(false)
    var request: Job? = null

    fun discard() {
        request?.cancel()
        request = null
        busy.value = false
        answer.value = null
        opened.value = null
        fresh.value = null
        keep.value = false
    }
}

@Composable
private fun IdentifySheet(
    app: StiklingApplication, active: ActiveRecords, target: PhotoTarget,
    save: SaveSuggestion?, fill: ((Suggestion) -> Unit)?, close: () -> Unit,
) {
    val login = active.login
    val scope = rememberCoroutineScope()
    val language = stringResource(R.string.today_language)
    val activity = LocalActivity.current
    val session: IdentificationSession = viewModel(key = "identify|$target|${active.hashCode()}")
    DisposableEffect(session) {
        onDispose { if (activity?.isChangingConfigurations != true) session.discard() }
    }
    var busy by session.busy
    var saving by remember { mutableStateOf(false) }
    var answer by session.answer
    var opened by session.opened
    var fresh by session.fresh
    var keep by session.keep
    var camera by rememberSaveable { mutableStateOf<String?>(null) }
    val current = { app.sync.state.value.active == active }
    fun failed(problem: Problem = Problem.Failed) {
        answer = Answer(problem = problem)
        fresh = null
    }
    fun send(new: Boolean, cleanup: () -> Unit = {}, read: suspend () -> ByteArray?) {
        if (busy || saving || login == null || !current()) return cleanup()
        busy = true
        answer = null
        fresh = null
        keep = false
        session.request = session.viewModelScope.launch {
            try {
                if (fill == null) opened = checkNotNull(app.records.open().find(target.key))
                val jpeg = withContext(Dispatchers.IO) { read() }
                if (jpeg == null) return@launch failed(Problem.Missing)
                val result = identify(jpeg, language) { if (current()) app.account.accessToken(login) else null }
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
                    if (new && (fill == null || target.type == SubjectType.Plant)) fresh = jpeg
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) {
                failed()
            } finally { if (isActive) busy = false }
        }.also { job -> job.invokeOnCompletion { cleanup() } }
    }
    val take = rememberLauncherForActivityResult(TakeOnePicture()) { ok ->
        val file = camera?.let(::File) ?: return@rememberLauncherForActivityResult
        camera = null
        if (!ok || !current()) file.delete() else send(true, { file.delete() }) {
            try { PhotoConverter.identification(file) } finally { file.delete() }
        }
    }
    val gallery = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) send(true) { app.galleryJpeg(uri) }
    }
    fun pick(suggestion: Suggestion) {
        if (busy || saving || !current()) return
        saving = true
        scope.launch {
            try {
                if (fill != null) fill(suggestion) else {
                    checkNotNull(save)(active, checkNotNull(opened), suggestion)
                }
                fresh?.takeIf { keep }?.let { jpeg ->
                    app.photos.keepIdentification(jpeg, target)
                }
                close()
            } catch (e: CancellationException) { throw e } catch (_: Exception) {
                failed(Problem.Save)
            } finally { saving = false }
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
                answer?.let { result ->
                    IdentificationResults(result, fresh != null, keep, { keep = it }, !saving, ::pick)
                }
                if (!busy && !saving) {
                    Button({
                        try {
                            val file = cameraFile(app.cacheDir)
                            camera = file.path
                            take.launch(FileProvider.getUriForFile(app, PhotoInbox.authority(app), file))
                        } catch (_: Exception) {
                            camera?.let { File(it).delete() }
                            camera = null
                            failed()
                        }
                    }) { Text(stringResource(R.string.identify_take)) }
                    OutlinedButton({
                        try { gallery.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
                        catch (_: Exception) { failed() }
                    }) { Text(stringResource(R.string.identify_choose)) }
                    ExistingPictures(app, target) { read -> send(false, read = read) }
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
private fun ExistingPictures(app: StiklingApplication, target: PhotoTarget, choose: (suspend () -> ByteArray?) -> Unit) {
    val photos by app.photos.state.collectAsStateWithLifecycle()
    val waiting = photos.waiting.orEmpty().filter { target.draft && it.draft == target.id && it.draftType == target.type }
    val saved by produceState(emptyList<PlantPicture>(), target) {
        if (!target.draft) try { value = app.savedPictures(target) }
        catch (e: CancellationException) { throw e } catch (_: Exception) { value = emptyList() }
    }
    if (waiting.isEmpty() && saved.isEmpty()) return
    val pages = remember(target) { PagePhotos(app.media, target.space) { false } }
    Text(stringResource(R.string.identify_existing))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (photo in waiting.asReversed()) {
            val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, photo.id) {
                value = app.photoCache.decodeFile(photo.thumbnail, 360)
            }
            bitmap?.let {
                Image(it, stringResource(R.string.identify_alt), Modifier.size(80.dp).clickable(role = Role.Button) {
                    choose { PhotoConverter.identification(photo.full) }
                })
            }
        }
        for (photo in saved) pages.Show(photo, stringResource(R.string.identify_alt), Modifier.size(80.dp)) {
            choose { app.savedJpeg(target, photo.id) }
        }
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
            Problem.Save -> R.string.identify_save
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
        OutlinedButton({ pick(name) }, Modifier.fillMaxWidth(), enabled = enabled) {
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
