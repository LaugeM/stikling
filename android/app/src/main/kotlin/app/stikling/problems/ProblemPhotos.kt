package app.stikling.problems

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.plants.PlantPicture
import app.stikling.photos.AddPhotoButton
import app.stikling.photos.PhotoTarget
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.plantform.WaitingPhotoTile
import app.stikling.plants.DiaryText
import app.stikling.plants.PagePhotos
import app.stikling.plants.PhotoViewer
import kotlinx.datetime.LocalDate

/** The photos on the lines of a problem, and the ones that wait on its forms until Save. */
internal class ProblemPhotos(private val app: StiklingApplication, private val collection: CollectionView) {
    private val pages = PagePhotos(app.media, collection.space) { app.sync.fetchFullPhoto(collection.space, it) }

    /** What the photos on the form on [page] wait for, or null when that page takes none. */
    fun target(page: String) =
        Pages.form(page)?.let { PhotoTarget(collection.space, SubjectType.Plant, it, draft = true) }

    /** The form on [page] was left without saving. */
    fun drop(page: String) {
        target(page)?.let { app.photos.drop(it) }
    }

    /** Whether photos wait for the form, or are on their way to it. */
    @Composable
    fun waitFor(target: PhotoTarget): Boolean {
        LaunchedEffect(target) { app.photos.load() }
        val state by app.photos.state.collectAsStateWithLifecycle()
        return state.waiting.orEmpty().any { it.draft == target.id } || target in state.busy || target in state.later ||
            (state.waiting == null && LocalUnsavedForms.current?.hasPhotos(target.id) == true)
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    fun OnForm(nav: ProblemNav, target: PhotoTarget) {
        val state by app.photos.state.collectAsStateWithLifecycle()
        val waiting = state.waiting.orEmpty().filter { it.draft == target.id }
        val busy = target in state.busy
        Label(nav.words.text(R.string.plant_form_photos))
        if (waiting.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (photo in waiting) key(photo.id) {
                    WaitingPhotoTile(
                        photo, nav.enabled && !busy, { app.photos.drop(target, listOf(photo.id)) }, R.string.problems_photo_to_add,
                    )
                }
            }
        }
        val launchers = (LocalActivity.current as? MainActivity)?.photoLaunchers ?: return
        AddPhotoButton(
            busy, state.button?.takeIf { it.target == target }, { launchers.takePhoto(target) }, { launchers.chooseFromGallery(target) },
            enabled = nav.enabled, missing = state.missingFor(target), onMissingSeen = app.photos::missingSeen,
        )
    }

    /** The photos with [ids] on a line, small. A tap shows them over the whole screen. */
    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    fun OnLine(ids: List<String>, name: String, today: LocalDate) {
        if (ids.isEmpty()) return
        val resources = LocalResources.current
        val text = remember(resources) { DiaryText(resources, resources.getString(R.string.today_language)) }
        val row = remember(ids) { ids.map { PlantPicture(it, null, null) } }
        var open by rememberSaveable { mutableStateOf<String?>(null) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (photo in row) key(photo.id) { pages.Show(photo, name, Modifier.size(88.dp)) { open = photo.id } }
        }
        open?.takeIf { it in ids }?.let { PhotoViewer(row, it, name, text, today, pages) { open = null } }
    }
}
