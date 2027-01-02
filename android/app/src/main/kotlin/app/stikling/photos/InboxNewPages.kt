package app.stikling.photos

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.plantform.KeepPage
import app.stikling.plants.OpenPages
import kotlin.uuid.Uuid

@Composable
internal fun InboxNewPages(app: StiklingApplication, view: CollectionView,
                          /** The page of a plant or propagation a round of adding photos went to. Null when the caller has none. */
                          subjectPage: ((SubjectType, String) -> String)? = null,
                          inbox: @Composable ((SubjectType, List<String>) -> Unit, openSubject: (SubjectType, String) -> Unit) -> Unit) {
    var pages by rememberSaveable(view.space.id) { mutableStateOf(arrayListOf<String>()) }
    val kept = rememberSaveableStateHolder()
    fun openSubject(type: SubjectType, id: String) {
        if (pages.isEmpty()) subjectPage?.let { page -> pages = arrayListOf(page(type, id)) }
    }
    if (pages.isNotEmpty()) Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        OpenPages(app, view, pages, R.string.photos_title, show = { pages = ArrayList(it) })
    }
    else kept.KeepPage("inbox:" + view.space.id) {
        inbox({ type, selected ->
            if (pages.isEmpty() && selected.isNotEmpty()) {
                val kind = if (type == SubjectType.Plant) "inboxplant" else "inboxbatch"
                pages = arrayListOf("$kind:" + selected.joinToString(",") + "|" + Uuid.random())
            }
        }, ::openSubject)
    }
}

@Composable
internal fun InboxNewButtons(enabled: Boolean, start: (SubjectType) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for ((type, label) in listOf(SubjectType.Plant to R.string.more_photos_new_plant, SubjectType.Propagation to R.string.more_photos_new_batch))
            OutlinedButton({ start(type) }, Modifier.heightIn(min = 48.dp), enabled = enabled) { Text(stringResource(label)) }
    }
}
