package app.stikling.photos

import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.ActiveRecords
import app.stikling.Announced
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.photos.ProfileAngleDraft
import app.stikling.core.photos.canOfferProfileAngle
import app.stikling.measures.DraftMeasurements
import app.stikling.measures.MeasureFields
import app.stikling.measures.rememberMeasureBoxes
import java.util.UUID
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json

internal typealias ProfilePhotoButton = @Composable (Modifier) -> Unit

/** The dialog belongs to this visit, not to the lazy-list item that opens it. */
@Composable
internal fun profilePhoto(subject: PhotoTarget): ProfilePhotoButton {
    val activity = LocalActivity.current as? MainActivity ?: return {}
    val app = activity.application as StiklingApplication
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val active = sync.active ?: return {}
    if (subject.draft || active.space != subject.space) return {}
    return key(saveTarget(subject), active.person.id) { profileCamera(app, activity.photoLaunchers, active, subject) }
}

@Composable
private fun profileCamera(app: StiklingApplication, launchers: PhotoLaunchers, active: ActiveRecords, subject: PhotoTarget): ProfilePhotoButton {
    val device = remember(app) { app.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    val view by app.collectionView.collectAsStateWithLifecycle()
    val photos by app.photos.state.collectAsStateWithLifecycle()
    val here = { app.sync.state.value.active == active && subject.space == active.space && active.canLog }
    val subjectKey = saveTarget(subject)
    val saver = remember(subjectKey) {
        Saver<ProfileAngleDraft, String>(
            save = { Json.encodeToString(it) },
            restore = { runCatching { Json.decodeFromString<ProfileAngleDraft>(it) }.getOrNull()?.takeIf { it.subject == subjectKey } },
        )
    }
    var draft by rememberSaveable(subjectKey, stateSaver = saver) { mutableStateOf(ProfileAngleDraft(subjectKey)) }
    val target = { token: String -> subject.copy(id = token, draft = true) }
    val next = draft.next?.let(target)
    val kept = draft.kept?.let(target)
    fun own(id: String?) = if (id == null) emptyList() else photos.waiting.orEmpty().filter { it.draft == id && it.draftType == subject.type }
    val files = own(draft.kept)
    val incoming = own(draft.next)
    val busy = (next != null && next in photos.busy) || (kept != null && kept in photos.busy) || null in photos.busy

    val added = photos.button?.takeIf { it.target == subject && it.added > 0 }?.id
    val page = profileReferences(app, active, subject, device && active.canLog, view.revision, added)
    val offer = canOfferProfileAngle(here(), device, !page?.photos.isNullOrEmpty())
    var recovered by remember(subjectKey, draft.open) { mutableStateOf(false) }
    val ready = recovered && photos.waiting != null && !photos.readFailed
    val shown = draft
    fun aim() {
        if (here() && offer && draft == shown && app.photos.state.value.canAim(draft, kept, recovered)) {
            draft = draft.aim(UUID.randomUUID().toString())
        }
    }

    val button = subjectPhotoEntry(subject, app, launchers, photos, active.canEdit, active.canLog,
        sameAngle = if (offer && !draft.open) ::aim else null)
    if (!draft.open) return button
    val choices = rememberSaveable(subjectKey, saver = PhotoChoices.Saver) { PhotoChoices() }
    val kinds = if (active.canEdit && view.space == subject.space) photoMeasureKinds(app, view) else emptyList()
    val boxes = rememberMeasureBoxes(kinds.forDraft(choices.measures), emptyList(), choices.measures) { choices.measures = it }
    val deferred = next?.takeIf { it in photos.later }
    LaunchedEffect(subjectKey) { app.photos.load().join(); recovered = true }
    // Dropping the previous shot clears the shared button receipt. Keep the warning with the form.
    var skipped by rememberSaveable { mutableStateOf(hashMapOf<PhotoProblem, Int>()) }
    val token = draft.next
    fun available() = draft == shown && next != null && app.photos.state.value.canStartAngle(next, kept, recovered)
    fun canCapture() = here() && draft.camera && available()

    // Android can return the picker result before the restored inbox has been read.
    // Wait for that read, including on cancellation, so an incoming photo wins.
    var selection by key(token) { rememberSaveable { mutableStateOf<ArrayList<Uri>?>(null) } }
    val picker = key(token) {
        rememberLauncherForActivityResult(PickMultipleVisualMedia()) { uris ->
            if (token != null && draft.next == token && draft.picking) selection = ArrayList(uris)
        }
    }
    LaunchedEffect(token, selection, photos, recovered, active, draft) {
        val uris = selection ?: return@LaunchedEffect
        if (next == null || !draft.picking || !available()) return@LaunchedEffect
        selection = null
        if (uris.isEmpty() || !here()) draft = draft.cancelCamera { app.photos.drop(next) }
        else {
            app.photos.add(uris, next)
            draft = draft.captured()
        }
    }
    LaunchedEffect(token, draft.camera, draft.picking, photos, recovered, active) {
        val before = draft
        if (token != before.next || !here()) return@LaunchedEffect
        val inbox = app.photos.state.value
        val after = inbox.restoreAngleCandidate(subject, before, recovered)
        if (before != after) {
            draft = after
            if (before.kept != after.kept) {
                skipped = HashMap(inbox.button?.takeIf { it.target == next }?.problems.orEmpty())
                before.kept?.let { app.photos.drop(target(it)) }
            }
        }
    }

    val sent = choices.submittedIds
    val receipt = photos.button?.takeIf {
        sent.isNotEmpty() && it.target == subject && it.sourceDraft == draft.kept && it.measureReceipt == choices.submittedReceipt
    }
    LaunchedEffect(sent, receipt?.id, ready, busy, files.map { it.id }, active) {
        if (!ready || busy || sent.isEmpty() || !here() || !choices.sameEntry || choices.submittedTo != subjectKey)
            return@LaunchedEffect
        val measures = choices.submittedMeasures ?: return@LaunchedEffect
        val proof = choices.submittedReceipt
        if (receipt?.added == sent.size || (files.none { it.id in sent } &&
                savedOnSubject(app, sent, subject, measures, proof))) {
            if (here() && choices.submittedIds == sent && choices.submittedReceipt == proof && choices.sameEntry)
                draft = ProfileAngleDraft(subjectKey)
        }
    }
    // Back must stay in the draft until we know whether the camera can reopen.
    if (draft.camera && next != null && device && active.canLog && !photos.readFailed && (page == null || !recovered)) {
        AlertDialog(onDismissRequest = {}, confirmButton = {},
            title = { Text(stringResource(R.string.profile_angle_title)) },
            text = { Announced { Text(stringResource(R.string.photos_loading)) } })
    } else if (draft.camera && next != null && offer && page != null && deferred == null && !photos.readFailed) {
        ProfileAngleCamera(app, active, subject, next, page, view.revision, busy || !ready || incoming.isNotEmpty(),
            canCapture = ::canCapture, picker = {
                if (canCapture()) {
                    draft = draft.usePicker()
                    try {
                        picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                    } catch (_: ActivityNotFoundException) {
                        draft = draft.captured()
                        app.photos.noApp(next)
                    }
                }
            }, close = {
                // A live shutter can still be cancelled across rotation, until it delivers its JPEG.
                val closing = app.photos.awaitingShutter(next)
                if (draft == shown && draft.camera && app.photos.state.value.canStartAngle(next, kept, recovered, closing))
                    draft = draft.cancelCamera { app.photos.drop(next) }
            },
            onCaptured = { if (draft.next == token) draft = draft.captured() })
    } else {
        val attempted = next ?: draft.failed?.let(target)
        val result = photos.button?.takeIf { attempted != null && it.target == attempted }
            ?: if (attempted == null && kept != null && skipped.isNotEmpty()) PhotoResult(kept, problems = skipped) else null
        val missing = photos.angleMissing(kept, attempted)
        val failedWithoutReceipt = next == null && draft.failed != null && missing.none { it.target == attempted } &&
            result?.let { it.problems.isNotEmpty() || it.failure != null || it.noApp || it.noRoom } != true
        // A camera or its last eligible reference may have disappeared while the app was stopped.
        LaunchedEffect(offer, ready, busy, token) {
            if (draft.camera && here() && !offer && ready && !busy && incoming.isEmpty()) draft = draft.captured()
        }
        val allowed = here() && (active.canEdit || !choices.measures.hasInput)
        val canSave = draft.maySave(allowed, ready, busy, files.size)
        AnglePhotoReview(choices, files, busy, ready, photos.readFailed, allowed, canRemove = next == null,
            missing = missing, onMissingSeen = app.photos::missingSeen,
            measurements = {
                if (active.canEdit) MeasureFields(boxes, subject.space, !busy)
                else DraftMeasurements(choices.measures)
            },
            retryImport = deferred?.takeIf { ready }?.let { form -> {
                if (here() && draft == shown && allowed && app.photos.state.value.canResolve(form, kept))
                    app.photos.retryEntry(form)
            } },
            keepOriginal = deferred?.takeIf { ready && files.isNotEmpty() && kept != null }?.let { form -> {
                if (here() && allowed && draft == shown) draft = app.photos.keepOriginal(draft, form)
            } },
            reload = { app.photos.load() }, canSave = canSave, captured = result, failedWithoutReceipt = failedWithoutReceipt, saved = receipt,
            remove = { file ->
                if (ready && !busy && kept != null && here() && draft == shown && draft.next == null)
                    app.photos.drop(kept, listOf(file.id))
            },
            retry = if (offer && photos.canAim(draft, kept, recovered)) ::aim else null,
            save = {
                if (canSave && draft == shown && here() && kept != null && choices.submittedIds == sent && boxes.check()) {
                    val ids = files.map { it.id }
                    val proof = if (choices.measures.hasInput) UUID.randomUUID().toString() else null
                    if (app.photos.placeEntry(ids, subject, choices.note.ifBlank { null },
                            choices.day?.let(LocalDate::fromEpochDays), choices.measures, kept, proof, active) != null)
                        choices.submitPhotos(ids, subject, proof)
                }
            },
            discard = { confirmedReadFailure ->
                val inbox = app.photos.state.value
                // A failed read requires explicit confirmation, even when no files are visible.
                val mayDiscard = if (inbox.readFailed) confirmedReadFailure
                    else next == null || deferred != null && inbox.canResolve(next, kept) || available()
                if (!busy && draft == shown && inbox.idle(next, kept) && mayDiscard) {
                    next?.let { app.photos.drop(it) }
                    kept?.let { app.photos.drop(it) }
                    draft = ProfileAngleDraft(subjectKey)
                }
            })
    }
    return button
}

/** An unopened or still recovering inbox is not evidence that an attempted replacement failed. */
internal fun PhotosState.restoreAngleCandidate(subject: PhotoTarget, draft: ProfileAngleDraft, recovered: Boolean): ProfileAngleDraft {
    val token = draft.next ?: return draft
    val attempt = subject.copy(id = token, draft = true)
    return draft.afterInbox(token, recovered = recovered && waiting != null && !readFailed, busy = attempt in busy,
        later = attempt in later, hasPhoto = waiting.orEmpty().any { it.draft == token && it.draftType == subject.type })
}

private fun PhotosState.idle(next: PhotoTarget?, kept: PhotoTarget?) =
    null !in busy && next !in busy && kept !in busy

internal fun PhotosState.canStartAngle(
    next: PhotoTarget, kept: PhotoTarget?, recovered: Boolean, closingShutter: Boolean = false,
) = recovered && !readFailed && waiting != null && idle(if (closingShutter) null else next, kept) && next !in later &&
    waiting.none { it.draft == next.id && it.draftType == next.type }

internal fun PhotosState.angleMissing(kept: PhotoTarget?, attempted: PhotoTarget?) = missing.filter {
    !it.again && it.target != null && (it.target == kept || it.target == attempted)
}

internal fun PhotosState.canAim(draft: ProfileAngleDraft, kept: PhotoTarget?, recovered: Boolean): Boolean {
    if (draft.next != null || draft.picking || !idle(null, kept)) return false
    if (!draft.open) return true
    if (!recovered || readFailed || waiting == null) return false
    val files = waiting.filter { kept != null && it.draft == kept.id && it.draftType == kept.type }
    return files.isEmpty() || files.any { it.taken }
}

private fun PhotosState.canResolve(form: PhotoTarget, kept: PhotoTarget?) =
    waiting != null && !readFailed && form in later && idle(form, kept)

// Share retryEntry's lock so a retry cannot start between checking the token and leaving it.
internal fun Photos.keepOriginal(draft: ProfileAngleDraft, form: PhotoTarget): ProfileAngleDraft = synchronized(this) {
    val original = draft.kept ?: return@synchronized draft
    val kept = form.copy(id = original)
    val inbox = state.value
    if (!form.draft || draft.next != form.id || !inbox.canResolve(form, kept) ||
        inbox.waiting.orEmpty().none { it.draft == kept.id && it.draftType == kept.type }) return@synchronized draft
    draft.cancelCamera { drop(form) }
}
