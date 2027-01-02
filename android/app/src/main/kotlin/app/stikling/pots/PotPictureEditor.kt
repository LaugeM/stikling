package app.stikling.pots

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.stikling.Loading
import app.stikling.R
import app.stikling.core.edits.EditUnit
import app.stikling.core.photos.Crop
import app.stikling.core.photos.photoCrop
import app.stikling.core.plants.PlantPicture
import app.stikling.core.pots.PotPictureEdits
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import app.stikling.edits.EditWords
import app.stikling.edits.FormQuestion
import app.stikling.edits.NewerVersion
import app.stikling.plants.FramePhoto
import app.stikling.plants.PagePhotos
import app.stikling.rooms.Message
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.text.NumberFormat

/** Holds the values that the editor actually showed, also while the pot library reloads after process death. */
@Serializable
internal data class PotPictureForm(val pot: String, val photo: String, val name: String, val opened: JsonObject) {
    val frame get() = "frame" in opened
    val key get() = "$pot|$photo|${opened.keys.single()}"
}

@Composable
internal fun PotPictureEditor(form: PotPictureForm, picture: PlantPicture?, pages: PagePhotos,
                             canEdit: Boolean?, gone: Boolean, failed: Boolean, busy: Boolean, question: FormQuestion,
                             close: () -> Unit, save: (JsonObject) -> Unit) {
    val res = LocalResources.current
    val label = stringResource(if (form.frame) R.string.viewer_frame else R.string.pot_photo_description)
    val words = remember(res, label) { object : EditWords {
        override fun heading(unit: EditUnit) = label
        override fun value(unit: EditUnit, values: JsonObject): String? {
            if (!form.frame) return (values["description"] as? JsonPrimitive)?.contentOrNull
            val crop = values.photoCrop() ?: Crop()
            val n = NumberFormat.getNumberInstance(res.configuration.locales[0])
            return listOf(R.string.viewer_horizontal to crop.x, R.string.viewer_vertical to crop.y, R.string.viewer_zoom to crop.zoom)
                .joinToString(" · ") { (id, value) -> "${res.getString(id)}: ${n.format(value)}" }
        }
        override fun reason(reason: Any) = res.getString(R.string.act_save_failed)
    } }
    var caption by rememberSaveable(pages.space.id, form.key) { mutableStateOf((form.opened["description"] as? JsonPrimitive)?.contentOrNull.orEmpty()) }
    // Keep the frame sliders while the protected photo is not on screen. Never expose it just to keep its draft.
    val frameDraft = rememberSaveableStateHolder()
    Dialog({ if (!busy) close() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().imePadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(label, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                TextButton(close, enabled = !busy) { Text(stringResource(R.string.rooms_cancel)) }
                if (canEdit == null) {
                    Loading()
                } else if (!canEdit) {
                    Message(stringResource(R.string.pots_draft_held), error = false)
                } else if (gone) {
                    Message(stringResource(if (form.frame) R.string.pots_gone else R.string.viewer_describe_gone), error = true)
                    if (!form.frame) SelectionContainer { Text(caption) }
                } else {
                    if (failed) Message(stringResource(R.string.act_save_failed), error = true)
                    Column(Modifier.fillMaxWidth().heightIn(max = 200.dp).verticalScroll(rememberScrollState())) {
                        NewerVersion(question, words, !busy, onBringBack = {}, onLeave = close)
                    }
                    if (form.frame) {
                        if (picture == null) Loading() else frameDraft.SaveableStateProvider("${pages.space.id}|${form.key}") {
                            FramePhoto(picture, form.name, pages, form.opened.photoCrop() ?: Crop(), null, !busy, R.string.rooms_save) {
                                save(PotPictureEdits.frame(it))
                            }
                        }
                    } else {
                        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedTextField(caption, { caption = it.take(200) }, Modifier.fillMaxWidth(),
                                label = { Text(label) }, placeholder = { Text(stringResource(R.string.pot_photo_example)) }, enabled = !busy)
                            Button({ save(PotPictureEdits.caption(caption)) }, enabled = picture != null && !busy) { Text(stringResource(R.string.rooms_save)) }
                        }
                    }
                }
            }
        }
    }
}
