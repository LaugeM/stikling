package app.stikling.share

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.stikling.Announced
import app.stikling.R
import app.stikling.problems.ErrorLine
import app.stikling.problems.Muted
import app.stikling.problems.SecondaryButton

/** Available in either picture mode, independent of photo readiness, link publication and file creation. */
@Composable
internal fun CardPasteEditor(paste: CardPaste, name: String, space: String, visible: Boolean, checkOwner: () -> Unit) {
    var open by rememberSaveable(space, paste.subject) { mutableStateOf(false) }
    var edit by rememberSaveable(space, paste.subject) { mutableStateOf<String?>(null) }
    if (!visible) return
    if (!open) {
        SecondaryButton(stringResource(R.string.card_paste_open), true, { open = true })
        return
    }
    val context = LocalContext.current
    val original = paste.line(name, context.cardText())
    val line = edit ?: original
    var copied by remember(line, paste.subject, space) { mutableStateOf<Boolean?>(null) }
    OutlinedTextField(line, { edit = it.take(280); copied = null }, Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.card_paste_label)) }, minLines = 2)
    if (edit != null && line.trim() != original) {
        SecondaryButton(stringResource(R.string.card_paste_reset), true, { edit = null; copied = null })
    }
    SecondaryButton(stringResource(R.string.card_paste_copy), true, {
        copied = try {
            checkOwner()
            val clip = ClipData.newPlainText(null, line.trim())
            // The person can add their own words. Do not preview those in Android's clipboard overlay.
            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
            checkNotNull(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(clip)
            true
        } catch (_: RuntimeException) { false }
    })
    Announced {
        when (copied) {
            true -> Muted(stringResource(R.string.card_paste_copied))
            false -> ErrorLine(stringResource(R.string.card_paste_failed))
            null -> Unit
        }
    }
}
