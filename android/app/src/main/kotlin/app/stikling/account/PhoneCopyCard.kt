package app.stikling.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.Announced
import app.stikling.OutlineButton
import app.stikling.PhoneCopy
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.SyncStatus
import app.stikling.collectionName
import app.stikling.failureMessage
import kotlinx.coroutines.launch

@Composable
internal fun PhoneCopyCard(sync: SyncStatus) {
    val copy = sync.phoneCopy ?: return
    val app = LocalContext.current.applicationContext as? StiklingApplication
    val actions = rememberCoroutineScope()
    PhoneCopyOptions(copy, sync.phoneAnswerFailed, sync.running, sync.failureMessage) { combine ->
        actions.launch { app?.sync?.answerPhoneCopy(copy, combine) }
    }
}

/** Full-width buttons wrap onto multiple lines, including at the largest text size. */
@Composable
internal fun PhoneCopyOptions(copy: PhoneCopy, failed: Boolean, busy: Boolean, failure: Int, answer: (Boolean) -> Unit) {
    val name = collectionName(copy.destination)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Announced {
            if (copy.keptApart) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (copy.hasAnonymous) Text(stringResource(R.string.phone_copy_kept))
                if (copy.hasFormer) Text(stringResource(R.string.phone_copy_kept_former))
            } else Text(stringResource(R.string.phone_copy_question, name))
        }
        Text(stringResource(if (copy.hasAnonymous && !copy.keptApart) R.string.phone_copy_hint else R.string.phone_copy_audience), style = MaterialTheme.typography.bodyMedium)
        if (copy.hasFormer && !copy.keptApart) Text(stringResource(R.string.phone_copy_former_hint), style = MaterialTheme.typography.bodyMedium)
        OutlineButton(stringResource(R.string.phone_copy_combine, name), { answer(true) }, Modifier.fillMaxWidth(), !busy)
        if (!copy.keptApart) {
            OutlineButton(stringResource(R.string.phone_copy_apart, name), { answer(false) }, Modifier.fillMaxWidth(), !busy)
        }
        if (failed) Announced { Text(stringResource(failure)) }
    }
}
