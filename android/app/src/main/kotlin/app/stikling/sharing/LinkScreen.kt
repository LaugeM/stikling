package app.stikling.sharing

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.ActiveRecords
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.media.MediaStore
import app.stikling.core.plants.PlantPicture
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.plants.LocalPhoto
import app.stikling.plantform.SwitchRow
import app.stikling.rooms.Hint
import app.stikling.rooms.LinkButton
import app.stikling.rooms.MainButton
import app.stikling.rooms.Message
import app.stikling.rooms.SectionLabel
import kotlinx.datetime.TimeZone

/**
 * The Link tab for one plant or propagation. Called only when the link's status is confirmed:
 * [link] is null when sharing is off. The parent blocks input while a call is running and keeps
 * this composition on errors, so the drafts here survive a failed save.
 */
@Composable
internal fun LinkScreen(
    store: RecordStore,
    active: ActiveRecords,
    language: String,
    subjectId: String,
    propagation: Boolean,
    link: ShareLink?,
    onCreate: (Boolean) -> Unit,
    onSave: (ShareLink) -> Unit,
    onDelete: () -> Unit,
) {
    val space = active.space
    val canEdit = active.canEdit
    val app = LocalContext.current.applicationContext as StiklingApplication
    val media: MediaStore = app.media
    val revision by app.collectionView.collectAsStateWithLifecycle()
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val unnamed = stringResource(
        if (propagation) R.string.link_screen_unnamed_propagation else R.string.link_screen_unnamed_plant
    )
    val nameUnknown = stringResource(R.string.link_screen_name_unknown)

    // The preview is read from the device, so it can be shown before anything is published
    var preview by remember(space, subjectId, propagation) { mutableStateOf<LinkPreview?>(null) }
    var loadFailed by remember(space, subjectId, propagation) { mutableStateOf(false) }
    LaunchedEffect(store, space, subjectId, propagation, language, link, unnamed, nameUnknown, revision) {
        loadFailed = false
        try {
            preview = loadLinkPreview(
                store, space, subjectId, propagation, TimeZone.currentSystemDefault(), unnamed, nameUnknown
            )
            loadFailed = preview == null
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            loadFailed = true
        }
    }

    var uploading by remember(space, subjectId, propagation) { mutableIntStateOf(0) }
    LaunchedEffect(media, space, preview, sync.pending, sync.running) {
        uploading = try {
            preview?.let { waitingPhotos(media, space, it) } ?: 0
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            0
        }
    }

    // Drafts are keyed to the link, so another link starts fresh and a failed save keeps them
    val linkId = link?.id
    var showNotes by rememberSaveable(linkId) { mutableStateOf(link?.showNotes ?: false) }
    var leftOut by rememberSaveable(linkId) { mutableStateOf(link?.leftOutPhotoIds ?: emptyList()) }
    var nameDraft by rememberSaveable(linkId) { mutableStateOf<String?>(link?.name) }
    var lineDraft by rememberSaveable(linkId) { mutableStateOf<String?>(link?.line) }
    var confirmingCreate by rememberSaveable(linkId) { mutableStateOf(false) }
    var confirmingOff by rememberSaveable(linkId) { mutableStateOf(false) }

    val page = preview
    val leftOutSet = leftOut.toSet()
    val shown = page?.shownPhotos(leftOutSet) ?: emptyList()
    val cardName = cleanLinkText(nameDraft) ?: page?.name

    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (loadFailed) {
            Message(stringResource(R.string.link_screen_load_failed), error = true)
        }
        if (page != null && cardName != null) {
            LinkPreviewCard(
                name = cardName,
                latin = page.latin,
                cultivar = page.cultivar,
                line = cleanLinkText(lineDraft),
                cover = page.coverPhoto(leftOutSet),
                photoCount = shown.size,
                media = media,
                space = space,
            )
        }

        if (link == null) {
            if (canEdit) {
                Hint(stringResource(
                    if (propagation) R.string.link_screen_note_propagation else R.string.link_screen_note_plant
                ))
                SwitchRow(stringResource(R.string.link_screen_show_notes), showNotes) { showNotes = it }
                Hint(stringResource(R.string.publish_individual_hint))
                if (shown.isNotEmpty()) {
                    Text(
                        pluralStringResource(R.plurals.link_screen_publish_warning, shown.size, shown.size),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                UploadingNote(uploading)
                if (confirmingCreate && page != null) {
                    ConfirmCard(
                        text = stringResource(
                            if (propagation) R.string.link_screen_create_confirm_propagation
                            else R.string.link_screen_create_confirm_plant
                        ),
                        confirmText = stringResource(R.string.link_screen_make_link),
                        onConfirm = { confirmingCreate = false; onCreate(showNotes) },
                        onCancel = { confirmingCreate = false },
                    )
                } else {
                    MainButton(
                        stringResource(R.string.link_screen_make_link),
                        onClick = { confirmingCreate = true },
                        enabled = page != null,
                    )
                }
            } else {
                Hint(stringResource(R.string.link_screen_only_editor))
            }
        } else {
            SectionLabel(stringResource(R.string.link_screen_the_link))
            LinkActions(link.url)

            if (canEdit) {
                SwitchRow(stringResource(R.string.link_screen_show_notes), showNotes) { showNotes = it }

                if (page != null) {
                    SectionLabel(stringResource(R.string.link_screen_photos_on_page))
                    PhotoGrid(page, leftOutSet, media, space) { id -> leftOut = toggleLeftOut(leftOut, id) }
                    Text(
                        stringResource(R.string.link_screen_on_page, shown.size, page.photos.size),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    UploadingNote(uploading)
                }

                OutlinedTextField(
                    value = nameDraft ?: page?.name ?: "",
                    onValueChange = { if (it.length <= LINK_NAME_MAX) nameDraft = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.link_screen_name)) },
                )
                OutlinedTextField(
                    value = lineDraft ?: "",
                    onValueChange = { if (it.length <= LINK_LINE_MAX) lineDraft = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    label = { Text(stringResource(R.string.link_screen_line)) },
                )
                if (ownLinkWords(nameDraft, page?.name) != null || cleanLinkText(lineDraft) != null) {
                    LinkButton(stringResource(R.string.link_screen_use_app_words), onClick = {
                        nameDraft = null
                        lineDraft = null
                    })
                }

                val savedName = ownLinkWords(nameDraft, page?.name)
                val savedLine = cleanLinkText(lineDraft)
                val changed = showNotes != link.showNotes ||
                    leftOutSet != link.leftOutPhotoIds.toSet() ||
                    savedName != link.name || savedLine != link.line
                if (changed) {
                    MainButton(stringResource(R.string.page_form_save), onClick = {
                        onSave(ShareLink(
                            id = link.id,
                            subjectId = link.subjectId,
                            subjectType = link.subjectType,
                            url = link.url,
                            showNotes = showNotes,
                            name = savedName,
                            line = savedLine,
                            leftOutPhotoIds = leftOut,
                        ))
                        // An empty field means the app's words, so show them again after saving
                        if (savedName == null) nameDraft = null
                        if (savedLine == null) lineDraft = null
                    })
                }

                if (confirmingOff) {
                    ConfirmCard(
                        text = stringResource(R.string.link_screen_confirm_off),
                        confirmText = stringResource(R.string.link_screen_turn_off),
                        onConfirm = { confirmingOff = false; onDelete() },
                        onCancel = { confirmingOff = false },
                        danger = true,
                    )
                } else {
                    LinkButton(stringResource(R.string.link_screen_turn_off_link), onClick = { confirmingOff = true })
                }
            }
        }
    }
}

/** The page can't show a photo before the server has it. */
@Composable
private fun UploadingNote(count: Int) {
    if (count > 0) Hint(pluralStringResource(R.plurals.link_screen_uploading, count, count))
}

/** What the public page would show: cover, name, the link's own line and the photo count. */
@Composable
private fun LinkPreviewCard(
    name: String,
    latin: String?,
    cultivar: String?,
    line: String?,
    cover: LinkPhoto?,
    photoCount: Int,
    media: MediaStore?,
    space: RecordSpace,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            if (cover != null && media != null) {
                LocalPhoto(
                    media, space, PlantPicture(cover.id, cover.takenAt, cover.description), name,
                    Modifier.fillMaxWidth().aspectRatio(1.5f),
                )
            }
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(name, style = MaterialTheme.typography.titleMedium)
                if (latin != null || cultivar != null) {
                    Text(
                        buildAnnotatedString {
                            if (latin != null) {
                                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(latin) }
                            }
                            if (cultivar != null) {
                                if (latin != null) append(" ")
                                append('\'')
                                append(cultivar)
                                append('\'')
                            }
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (line != null) {
                    Text(line, style = MaterialTheme.typography.bodyMedium)
                }
                Text(
                    pluralStringResource(R.plurals.link_screen_photos, photoCount, photoCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** The subject's photos; tap one to leave it off the page. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhotoGrid(
    page: LinkPreview,
    leftOut: Set<String>,
    media: MediaStore?,
    space: RecordSpace,
    toggle: (String) -> Unit,
) {
    if (media == null) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((index, photo) in page.photos.withIndex()) {
            val included = photo.id !in leftOut
            LocalPhoto(
                media, space, PlantPicture(photo.id, photo.takenAt, photo.description), stringResource(R.string.publish_photo, index + 1),
                Modifier.size(72.dp)
                    .alpha(if (included) 1f else 0.4f)
                    .toggleable(included, role = Role.Checkbox, onValueChange = { toggle(photo.id) }),
                shape = MaterialTheme.shapes.small,
                over = {
                    if (included) {
                        Icon(
                            painterResource(R.drawable.ic_check),
                            contentDescription = null,
                            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                },
            )
        }
    }
}

/** A question that must be answered before a call that publishes or removes something. */
@Composable
private fun ConfirmCard(
    text: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    danger: Boolean = false,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (danger) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surface,
        border = if (danger) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(text, style = MaterialTheme.typography.bodyLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (danger) {
                    OutlineButton(onClick = onConfirm, color = MaterialTheme.colorScheme.error) { Text(confirmText) }
                } else {
                    MainButton(confirmText, onConfirm)
                }
                LinkButton(stringResource(R.string.cancel), onCancel)
            }
        }
    }
}
