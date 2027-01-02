package app.stikling.photos

import android.content.res.Resources
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.MainActivity
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType

/**
 * A button that adds photos to one plant or propagation, from the camera or the gallery, and says under itself how it
 * went. A plant or propagation offers the editor a draft before saving. Someone who can't add photos doesn't see it, and nor does
 * a page that shows another collection than the open one.
 */
@Composable
internal fun AddPhoto(target: PhotoTarget, modifier: Modifier = Modifier) {
    if (!target.draft && target.type in setOf(SubjectType.Plant, SubjectType.Propagation)) {
        subjectPhotoButton(target)(modifier)
        return
    }
    val activity = LocalActivity.current as? MainActivity ?: return
    val app = activity.application as StiklingApplication
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val photos by app.photos.state.collectAsStateWithLifecycle()
    val active = sync.active
    if (active == null || active.space != target.space) return
    if (!active.canLog) return
    AddPhotoButton(
        busy = target in photos.busy,
        result = photos.button?.takeIf { it.target == target },
        onTake = { activity.photoLaunchers.takePhoto(target) },
        onChoose = { activity.photoLaunchers.chooseFromGallery(target) },
        modifier,
        missing = photos.missingFor(target),
        onMissingSeen = app.photos::missingSeen,
    )
}

/** Call at the profile level. Only the returned button belongs in a scrolling list. */
@Composable
internal fun subjectPhotoButton(target: PhotoTarget): @Composable (Modifier) -> Unit {
    val activity = LocalActivity.current as? MainActivity ?: return {}
    val app = activity.application as StiklingApplication
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val photos by app.photos.state.collectAsStateWithLifecycle()
    val active = sync.active?.takeIf { it.space == target.space }
    return key(target.space.id, target.type.name, target.id) {
        subjectPhotoEntry(target, app, activity.photoLaunchers, photos, active?.canEdit == true, active?.canLog == true)
    }
}

@Composable
internal fun AddPhotoButton(
    busy: Boolean, result: PhotoResult?, onTake: () -> Unit, onChoose: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, missing: List<MissingPhotos> = emptyList(), onMissingSeen: (List<MissingPhotos>) -> Unit = {},
    sameAngle: (() -> Unit)? = null,
    /** A label of its own makes a button that goes straight to the gallery, for a form that starts from old photos. */
    @StringRes gallery: Int? = null,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (gallery != null) OutlineButton(onChoose, Modifier.heightIn(min = 48.dp), enabled = enabled && !busy, shape = PhotoControl) {
            Text(stringResource(if (busy) R.string.photos_adding else gallery), style = MaterialTheme.typography.labelLarge)
        }
        else PhotoMenuButton(stringResource(if (busy) R.string.photos_adding else R.string.photos_add_one), enabled && !busy, onTake, onChoose, sameAngle = sameAngle)
        if (result != null) PhotoResultLines(result, name = null, collection = null, waitingHere = false)
        MissingPhotosLine(missing, waitingHere = false, onMissingSeen)
    }
}

/** What went wrong with photos when the app was stopped. The line stays, also after a new start, until it is closed. */
@Composable
internal fun MissingPhotosLine(missing: List<MissingPhotos>, waitingHere: Boolean, onSeen: (List<MissingPhotos>) -> Unit) {
    if (missing.isEmpty()) return
    val text = missingPhotosText(missing, waitingHere)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text,
            Modifier.weight(1f, fill = false).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
        )
        TextButton({ onSeen(missing) }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.act_close)) }
    }
}

/**
 * How many didn't come along, that there may be more when a note about some couldn't be read, and why others wait under
 * Add photos.
 */
@Composable
internal fun missingPhotosText(missing: List<MissingPhotos>, waitingHere: Boolean): String {
    val resources = LocalResources.current
    val count = missing.sumOf { it.count ?: 0 }
    val failures = missing.mapNotNull { it.failure }.distinct().map { resources.photoFailure(it, collection = null, waitingHere) }
    return (listOfNotNull(
        if (count > 0) pluralStringResource(R.plurals.photos_missing, count, count) else null,
        if (missing.any { it.count == null }) stringResource(R.string.photos_missing_unknown) else null,
        if (missing.any { it.again }) stringResource(R.string.photos_missing_again) else null,
    ) + failures).joinToString("\n")
}

/** A button that asks where the photo comes from. [button] sizes the button inside [modifier]. */
@Composable
internal fun PhotoMenuButton(
    label: String, enabled: Boolean, onTake: () -> Unit, onChoose: () -> Unit, modifier: Modifier = Modifier,
    button: Modifier = Modifier.heightIn(min = 48.dp), shape: Shape = PhotoControl,
    style: TextStyle = MaterialTheme.typography.labelLarge, sameAngle: (() -> Unit)? = null,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlineButton(
            onClick = { open = true },
            enabled = enabled,
            shape = shape,
            modifier = button,
        ) {
            Icon(painterResource(R.drawable.ic_camera), contentDescription = null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(label, style = style)
        }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.photos_take), style = MaterialTheme.typography.bodyLarge) },
                onClick = { open = false; onTake() },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.photos_choose), style = MaterialTheme.typography.bodyLarge) },
                onClick = { open = false; onChoose() },
            )
            sameAngle?.let { aim ->
                ProfileAngleMenuItem { open = false; aim() }
            }
        }
    }
}

internal val PhotoControl = RoundedCornerShape(12.dp)

/** What a round of adding photos ended with, read out when it changes. With [open] the name it was added to is a link. */
@Composable
internal fun PhotoResultLines(
    result: PhotoResult, name: String?, collection: String?, waitingHere: Boolean, modifier: Modifier = Modifier,
    open: (() -> Unit)? = null,
) {
    val resources = LocalResources.current
    val (done, wrong) = remember(result, name, collection, resources) {
        resources.photoDone(result, name) to resources.photoTrouble(result, collection, waitingHere)
    }
    if (done.isEmpty() && wrong.isEmpty()) return
    Column(modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val currentOpen by rememberUpdatedState(open)
        val colors = MaterialTheme.colorScheme
        val receipt = if (open != null && name != null && result.added > 0) done.firstOrNull() else null
        if (receipt == null || name == null) {
            for (line in done) Text(line, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
        } else {
            val text = remember(receipt, name, colors.secondary) {
                buildAnnotatedString {
                    append(receipt)
                    val start = receipt.lastIndexOf(name)
                    if (start >= 0) addLink(LinkAnnotation.Clickable("photos-subject",
                        TextLinkStyles(style = SpanStyle(color = colors.secondary, textDecoration = TextDecoration.Underline))) { currentOpen?.invoke() },
                        start, start + name.length)
                }
            }
            Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
            for (line in done.drop(1)) Text(line, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
        }
        for (line in wrong) Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    }
}

internal fun Resources.photoDone(result: PhotoResult, name: String?): List<String> = buildList {
    if (result.added > 0) add(
        if (name == null) getQuantityString(R.plurals.photos_added_here, result.added, result.added)
        else getQuantityString(R.plurals.photos_added, result.added, result.added, name),
    )
    if (result.undated > 0) add(getQuantityString(R.plurals.photos_undated, result.undated, result.undated))
}

internal fun Resources.photoTrouble(result: PhotoResult, collection: String?, waitingHere: Boolean): List<String> = buildList {
    for ((problem, count) in result.problems) {
        if (problem == PhotoProblem.Full && result.keptByCamera) add(getString(R.string.photos_kept_by_camera))
        else add(getQuantityString(
            when (problem) {
                PhotoProblem.Full -> R.plurals.photos_full
                PhotoProblem.Unreadable -> R.plurals.photos_unreadable
                PhotoProblem.Unsupported -> R.plurals.photos_unsupported
                PhotoProblem.Gone -> R.plurals.photos_gone
            },
            count, count,
        ))
    }
    result.failure?.let { add(photoFailure(it, collection, waitingHere)) }
    if (result.notDiscarded) add(getString(R.string.photos_discard_failed))
    if (result.noApp) add(getString(R.string.photos_no_app))
    if (result.noRoom) add(getString(R.string.photos_no_room))
}

private fun Resources.photoFailure(failure: PhotoFailure, collection: String?, waitingHere: Boolean): String {
    val why = when (failure) {
        PhotoFailure.NotAllowed -> getString(R.string.photos_not_allowed, collection ?: getString(R.string.photos_this_collection))
        PhotoFailure.OtherCollection -> getString(R.string.photos_other_collection)
        PhotoFailure.SubjectGone -> getString(R.string.photos_subject_gone)
        PhotoFailure.NoSpace -> getString(R.string.photos_no_space)
        PhotoFailure.NotSaved -> getString(R.string.photos_not_saved)
    }
    return "$why ${getString(if (waitingHere) R.string.photos_still_waiting else R.string.photos_waiting_in_more)}"
}
