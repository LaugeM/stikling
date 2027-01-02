package app.stikling.photos

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.measurements.MeasurementForm
import app.stikling.core.measurements.OwnKindChoice
import app.stikling.core.photos.photoEntryNeedsConfirmation
import app.stikling.core.photos.photoEntrySaved
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.webField
import app.stikling.core.sync.RecordKinds
import app.stikling.measures.DraftMeasurements
import app.stikling.measures.MeasureFields
import app.stikling.measures.rememberMeasureBoxes
import app.stikling.plants.Sheet
import app.stikling.rememberPhotoCache
import java.util.UUID
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonPrimitive

@Composable
internal fun photoMeasureKinds(app: StiklingApplication, view: CollectionView): List<OwnKindChoice> {
    val danish = stringResource(R.string.today_language) == "da"
    // A read failure must not discard the typed draft. The write always validates freshly under the pull lock.
    val kinds by produceState(emptyList<OwnKindChoice>(), view, danish) {
        try {
            value = withContext(Dispatchers.IO) {
                MeasurementForm.ownKinds(app.records.open().list(view.space, RecordKinds.ownMeasureKinds.name), danish)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            value = emptyList()
        }
    }
    return kinds
}

// If a kind changed from a length to a count, keep the old label and ask for the reading again.
internal fun List<OwnKindChoice>.forDraft(draft: MeasureDraft) = filter { kind ->
    draft.kinds[kind.id]?.let { it.length == kind.length } ?: true
}

/** Evidence for a submit whose answer didn't reach the screen before the process was stopped. */
internal suspend fun savedOnSubject(
    app: StiklingApplication, ids: List<String>, target: PhotoTarget, draft: MeasureDraft, receipt: String?,
) = withContext(Dispatchers.IO) {
    try {
        val store = app.records.open()
        val photos = ids.mapNotNull { store.find(RecordKey(target.space, RecordKinds.photos.name, it)) }
        val measurements = if (draft.hasInput) store.list(target.space, RecordKinds.measurements.name) else emptyList()
        val entryId = if (!draft.hasInput) receipt else
            (measurements.firstOrNull { it.key.id == receipt }?.data?.webField("entryId") as? JsonPrimitive)?.content
        val entry = entryId?.let { store.find(RecordKey(target.space, RecordKinds.timeline.name, it)) }
        photoEntrySaved(target.space, target.type, target.id, ids, draft, receipt, photos,
            listOfNotNull(entry), measurements, TimeZone.currentSystemDefault())
    } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
}

/** EntryComposer on a plant/propagation. Existing helper photo actions stay available without an editor-only reading. */
@Composable
internal fun subjectPhotoEntry(
    target: PhotoTarget, app: StiklingApplication, launchers: PhotoLaunchers, state: PhotosState,
    canMeasure: Boolean, canLog: Boolean, sameAngle: (() -> Unit)? = null,
): @Composable (Modifier) -> Unit {
    var draftId by rememberSaveable(target.space.id, target.type.name, target.id) { mutableStateOf<String?>(null) }
    fun pick(camera: Boolean) {
        val dest = if (canMeasure) {
            val token = draftId ?: UUID.randomUUID().toString().also { draftId = it }
            target.copy(id = token, draft = true)
        } else target
        if (camera) launchers.takePhoto(dest) else launchers.chooseFromGallery(dest)
    }
    val button: @Composable (Modifier) -> Unit = { modifier ->
        if (canLog) AddPhotoButton(target in state.busy, state.button?.takeIf { it.target == target },
            { pick(true) }, { pick(false) }, modifier, enabled = draftId == null,
            missing = state.missingFor(target), onMissingSeen = app.photos::missingSeen, sameAngle = sameAngle)
    }
    val token = draftId ?: return button
    key(target.space.id, target.type.name, target.id, token) {
        val form = target.copy(id = token, draft = true)
        val choices = rememberSaveable(target.space.id, token, saver = PhotoChoices.Saver) { PhotoChoices() }
        val view by app.collectionView.collectAsStateWithLifecycle()
        val own = if (canMeasure && view.space == target.space) photoMeasureKinds(app, view) else emptyList()
        val boxes = rememberMeasureBoxes(own.forDraft(choices.measures), emptyList(), choices.measures) { choices.measures = it }
        val waiting = state.waiting.orEmpty().filter { it.draft == token && it.draftType == target.type }
        val busy = form in state.busy
        val question = rememberSaveable { mutableStateOf(false) }
        var leaveRequested by rememberSaveable { mutableStateOf(false) }
        var submitJob by remember { mutableStateOf<Job?>(null) }
        val deferred = form in state.later
        val hasPhotos = waiting.isNotEmpty() || deferred
        val canSave = waiting.isNotEmpty() && canMeasure && !state.readFailed && !deferred
        val needsConfirmation = photoEntryNeedsConfirmation(state.waiting != null, state.readFailed, hasPhotos, choices.any)
        val submitted = choices.submittedIds
        val answer = state.button?.takeIf { it.sourceDraft == token && it.measureReceipt == choices.submittedReceipt }
        LaunchedEffect(token) { app.photos.load() }
        LaunchedEffect(answer?.id, submitted, state.waiting, state.readFailed, busy) {
            if (answer != null && answer.added > 0 && choices.sameEntry) {
                draftId = null
            } else if (submitted.isNotEmpty() && !busy && state.waiting != null && !state.readFailed && waiting.isEmpty()) {
                // A process stop after the transaction, before the screen saw the answer. Close only with proof
                // for this exact set of photos and this typed destination, never merely because the inbox is empty.
                val draft = choices.submittedMeasures ?: return@LaunchedEffect
                val receipt = choices.submittedReceipt
                val recorded = savedOnSubject(app, submitted, target, draft, receipt)
                if (recorded && choices.submittedReceipt == receipt && choices.sameEntry) draftId = null
            }
        }
        LaunchedEffect(launchers.cancelledPick, state.waiting, state.readFailed, hasPhotos, busy) {
            if (launchers.cancelledPick == form && state.waiting != null && !state.readFailed &&
                !hasPhotos && !busy && !choices.any && submitted.isEmpty()) draftId = null
        }
        fun discard() {
            if (!busy && form !in app.photos.state.value.busy) {
                app.photos.drop(form)
                draftId = null
            }
        }
        // Receiving a photo also sets busy. Keep one Back until the sheet sees the result, but never interrupt a write.
        val requestLeave = { if (!question.value && submitJob?.isActive != true) leaveRequested = true }
        LaunchedEffect(leaveRequested, question.value, state, needsConfirmation) {
            if ((!leaveRequested && !question.value) || busy) return@LaunchedEffect
            val latest = app.photos.state.value
            if (form in latest.busy) return@LaunchedEffect
            // The picker or the first inbox read can finish before the sheet has drawn its result.
            // Neither discard an unseen photo nor consume Back on an obsolete "unknown" inbox.
            val latestNeedsConfirmation = photoEntryNeedsConfirmation(latest.waiting != null, latest.readFailed,
                form in latest.later || latest.waiting.orEmpty().any { it.draft == token && it.draftType == target.type },
                choices.any)
            if (needsConfirmation != latestNeedsConfirmation) return@LaunchedEffect
            leaveRequested = false
            if (needsConfirmation) question.value = true else {
                question.value = false
                discard()
            }
        }
        val zone = TimeZone.currentSystemDefault()
        val now = Clock.System.now()
        Sheet(stringResource(R.string.photos_add_one), stringResource(R.string.photo_entry_keep),
            canSave, busy, problem = null,
            close = ::discard, requestBack = requestLeave,
            submit = {
                if (canSave && !busy && boxes.check()) {
                    val ids = waiting.map { it.id }
                    val receipt = if (choices.measures.hasInput) UUID.randomUUID().toString() else null
                    app.photos.placeEntry(ids, target, choices.note.ifBlank { null },
                        choices.day?.let(LocalDate::fromEpochDays), choices.measures, form, receipt)?.let { job ->
                        submitJob = job
                        choices.submitPhotos(ids, target, receipt)
                    }
                }
            },
            changed = needsConfirmation, holds = true, question = question,
            photos = state.waiting == null || state.readFailed || hasPhotos,
        ) {
            val cache = rememberPhotoCache()
            if (waiting.size > 3) Text(pluralStringResource(R.plurals.photos_waiting, waiting.size, waiting.size))
            for ((index, photo) in waiting.take(3).withIndex()) key(photo.id) {
                val (fileKey, cached) = cache.peekFile(photo.thumbnail, 192)
                val image by produceState(cached, photo.id, fileKey) { value = cached ?: cache.decodeFile(photo.thumbnail, 192) }
                // The space is there before the picture is read, so nothing below moves under a finger
                Box(Modifier.size(96.dp)) {
                    image?.let { Image(it, stringResource(R.string.photos_tile, index + 1,
                        takenText(photo.photo.taken(now, zone).first.instant.toLocalDateTime(zone).date, now, zone)),
                        Modifier.fillMaxSize()) }
                }
            }
            if (waiting.isNotEmpty()) NoteAndDay(waiting, choices, busy || !canMeasure, now, zone)
            if (canMeasure) {
                PhotoMenuButton(stringResource(R.string.photo_entry_more), !busy,
                    { launchers.takePhoto(form) }, { launchers.chooseFromGallery(form) })
                MeasureFields(boxes, target.space, !busy)
            } else {
                DraftMeasurements(choices.measures)
                Text(stringResource(R.string.photos_not_allowed, stringResource(R.string.photos_this_collection)),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
            }
            val trouble = answer ?: state.button?.takeIf { it.target == form }
            MissingPhotosLine(state.missingFor(form).filterNot { it.again }, waitingHere = true, onSeen = app.photos::missingSeen)
            if (deferred) {
                Text(stringResource(R.string.photos_missing_again))
                TextButton({ app.photos.retryEntry(form) }, enabled = canMeasure && !busy) {
                    Text(stringResource(R.string.photos_retry))
                }
            }
            if (state.readFailed) ErrorLine(stringResource(R.string.photos_read_failed)) { app.photos.load() }
            if (trouble != null && trouble.added == 0) PhotoResultLines(trouble, null, null, waitingHere = true)
            if (waiting.isEmpty() && choices.measures.hasInput && !busy && state.waiting != null && !state.readFailed)
                Text(stringResource(R.string.photos_not_saved), color = MaterialTheme.colorScheme.error)
            TextButton(requestLeave, enabled = !busy) {
                Text(stringResource(R.string.cancel))
            }
        }
    }
    return button
}
