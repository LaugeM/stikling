package app.stikling.round

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.stikling.Announced
import app.stikling.BricolageNarrow
import app.stikling.R
import app.stikling.largeText
import app.stikling.movedOn
import app.stikling.photos.PhotoMenuButton
import app.stikling.photos.PhotoResult
import app.stikling.photos.PhotoResultLines
import app.stikling.plants.DiaryText
import app.stikling.plants.NoteSheet
import app.stikling.plants.inForm
import app.stikling.takesFocus

/**
 * Just one plant: a day with little energy asks for one plant to look at, no list. It only lays out what
 * [OnePlantUi] already worked out and hands every tap to [actions].
 */
@Composable
internal fun OnePlantScreen(
    state: OnePlantUi, actions: OnePlantActions, onClose: () -> Unit, modifier: Modifier = Modifier,
    draft: OnePlantDraft = remember { OnePlantDraft() }, adding: OnePlantPhoto? = null,
    photo: ShowPhoto = { _, _, space -> Box(space) },
    /** What became of a photo for a plant that isn't on screen any more. */
    elsewhere: PhotoResult? = null,
) {
    BackHandler(onBack = onClose)
    val moved = movedOn(
        when (state) {
            is OnePlantUi.Showing -> state.key
            is OnePlantUi.Empty -> state.message
            else -> null
        },
    )
    val back = stringResource(R.string.round_back_today_button)
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = PageWidth).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 8.dp, end = 16.dp, top = 4.dp, bottom = 32.dp),
        ) {
            TextButton(
                onClick = onClose,
                modifier = Modifier.semantics { contentDescription = back },
                contentPadding = ButtonDefaults.TextButtonContentPadding,
            ) {
                Icon(painterResource(R.drawable.ic_chevron_left), contentDescription = null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.round_back_today))
            }
            Column(Modifier.padding(start = 8.dp)) {
                if (state != OnePlantUi.Loading) LeftBehind(draft.leftBehind((state as? OnePlantUi.Showing)?.key), elsewhere)
                when (state) {
                    OnePlantUi.Loading -> Unit
                    is OnePlantUi.Failed -> {
                        Title(stringResource(R.string.round_one))
                        Text(
                            stringResource(R.string.one_plant_failed),
                            Modifier.padding(top = 16.dp),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    is OnePlantUi.Empty -> {
                        Title(stringResource(R.string.round_one))
                        Text(
                            state.message,
                            Modifier.padding(top = 12.dp, bottom = 20.dp).takesFocus(moved),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(onClick = onClose, shape = Control) { Text(stringResource(R.string.round_back_today_button)) }
                    }
                    is OnePlantUi.Showing -> Showing(state, actions, onClose, moved, draft, adding, photo)
                }
            }
        }
    }
}

@Composable
private fun Showing(
    state: OnePlantUi.Showing, actions: OnePlantActions, onClose: () -> Unit, moved: Boolean, draft: OnePlantDraft,
    adding: OnePlantPhoto?, photo: ShowPhoto,
) {
    val note = draft.of(state.key)
    val writing = note != null && draft.open
    val waits = state.busy || adding?.busy == true
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Title(stringResource(R.string.round_one))
    Text(
        stringResource(R.string.one_plant_lead),
        Modifier.padding(top = 4.dp, bottom = 16.dp),
        style = MaterialTheme.typography.bodyLarge,
        color = colors.onSurfaceVariant,
    )
    Column(Modifier.fillMaxWidth().clip(shape).background(colors.surface).border(1.dp, colors.outlineVariant, shape)) {
        CardPhoto(state.photoId, state.name, isPropagation = false, photo)
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // One sentence for a screen reader, and where focus goes when One more brings up another plant
            key(state.key) {
              Column(
                  Modifier.fillMaxWidth().takesFocus(moved)
                      .clearAndSetSemantics { contentDescription = state.description },
                  verticalArrangement = Arrangement.spacedBy(4.dp),
              ) {
                  Text(
                      state.name,
                      style = if (state.italicName) {
                          // Bricolage has no italic, so a botanical name is set in the system font.
                          MaterialTheme.typography.titleLarge.copy(
                              fontFamily = null, fontStyle = FontStyle.Italic, fontWeight = FontWeight.SemiBold,
                          )
                      } else {
                          MaterialTheme.typography.titleLarge.copy(fontFamily = BricolageNarrow, fontSize = 26.sp, lineHeight = 30.sp)
                      },
                      color = colors.onSurface,
                  )
                  state.species?.let {
                      Text(it, style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic), color = colors.onSurfaceVariant)
                  }
                  state.place?.let {
                      Text(it, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp), color = colors.onSurfaceVariant)
                  }
                  state.flag?.let {
                      Text(
                          "${stringResource(R.string.today_needs_attention)} $it".trim(),
                          style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                          color = colors.onSurface,
                      )
                  }
              }
            }
            Column(Modifier.padding(top = 16.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.canLookOver) Button(
                    onClick = actions::lookedOver,
                    enabled = !state.busy && !state.lookedOver,
                    shape = Control,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .semantics { toggleableState = ToggleableState(state.lookedOver) },
                ) { Answer(stringResource(R.string.round_looked_over), state.lookedOver) }
                OutlinedButton(
                    // Green text, as the web's outline buttons: the Material default here is a muted grey
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.primary),
                    onClick = actions::water,
                    enabled = !state.busy && !state.watered,
                    shape = Control,
                    border = BorderStroke(1.dp, if (state.busy || state.watered) colors.outlineVariant else colors.primary),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .semantics { toggleableState = ToggleableState(state.watered) },
                ) { Answer(state.waterLabel, state.watered) }
                // Side by side as on the web, and under each other when the text is large
                val open = { draft.start(state.key) }
                if (largeText()) {
                    NoteButton(open, !state.busy, Modifier.fillMaxWidth())
                    adding?.let { PhotoButton(it, !state.busy, Modifier.fillMaxWidth()) }
                } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NoteButton(open, !state.busy, Modifier.weight(1f))
                    adding?.let { PhotoButton(it, !state.busy, Modifier.weight(1f)) }
                }
            }
            Announced {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    state.status?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.error) }
                    // An open sheet says it itself
                    state.noteProblem?.takeIf { !writing }?.let {
                        Text(stringResource(it.inForm), style = MaterialTheme.typography.bodyMedium, color = colors.error)
                    }
                    if (state.noted) Text(stringResource(R.string.plant_page_saved_note), style = MaterialTheme.typography.bodyMedium)
                    if (adding?.busy == true) Text(stringResource(R.string.photos_adding), style = MaterialTheme.typography.bodyMedium)
                }
            }
            adding?.result?.let { PhotoResultLines(it, name = null, collection = null, waitingHere = false) }
        }
    }
    Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.primary),
            onClick = onClose,
            shape = Control,
            border = BorderStroke(1.dp, colors.primary),
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        ) { Text(stringResource(R.string.one_plant_enough), style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp)) }
        OutlinedButton(
            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.primary),
            onClick = actions::oneMore,
            // A photo on its way stays with this plant on screen, so what became of it is seen
            enabled = !waits,
            shape = Control,
            border = BorderStroke(1.dp, if (waits) colors.outlineVariant else colors.primary),
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        ) { Text(stringResource(R.string.one_plant_more), style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp)) }
    }
    if (note != null && draft.open) {
        val resources = LocalResources.current
        val language = stringResource(R.string.today_language)
        val words = remember(resources, language) { DiaryText(resources, language) }
        NoteSheet(
            note.text, note.day, state.today, words, state.busy, state.noteProblem,
            // Nothing typed while it is being saved would be in what is saved
            change = { text, day -> if (!state.busy) draft.note = note.copy(text = text, day = day) },
            close = { draft.open = false },
        ) { actions.addNote(note) }
    }
}

/** What was meant for a plant that is no longer on screen: a note that can still be copied, and a photo that wasn't added. */
@Composable
private fun LeftBehind(note: String?, result: PhotoResult?) {
    // Photos that were added are on their own plant, and saying so here would look like they went on this one
    val photo = result?.copy(added = 0, undated = 0)?.takeIf { it != PhotoResult(it.target, id = it.id) }
    if (note == null && photo == null) return
    Column(Modifier.padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        note?.let {
            Text(stringResource(R.string.one_plant_note_left), color = MaterialTheme.colorScheme.error)
            SelectionContainer { Text(it) }
        }
        photo?.let { PhotoResultLines(it, name = null, collection = null, waitingHere = false) }
    }
}

@Composable
private fun NoteButton(onClick: () -> Unit, enabled: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    OutlinedButton(
        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.primary),
        onClick = onClick,
        enabled = enabled,
        shape = Control,
        border = BorderStroke(1.dp, if (enabled) colors.primary else colors.outlineVariant),
        modifier = modifier.heightIn(min = 52.dp),
    ) {
        Icon(painterResource(R.drawable.ic_note), contentDescription = null, Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.plant_page_note), style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp))
    }
}

@Composable
private fun PhotoButton(adding: OnePlantPhoto, enabled: Boolean, modifier: Modifier) = PhotoMenuButton(
    stringResource(R.string.one_plant_photo), enabled && !adding.busy, adding.onTake, adding.onChoose, modifier,
    Modifier.fillMaxWidth().heightIn(min = 52.dp), Control, MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp),
)
