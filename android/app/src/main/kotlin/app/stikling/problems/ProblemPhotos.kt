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
import androidx.compose.runtime.produceState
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
import app.stikling.core.model.Plant
import app.stikling.core.plants.PlantPicture
import app.stikling.core.problems.CasePhoto
import app.stikling.core.photos.PhotoAlbum
import app.stikling.core.photos.PhotoMark
import app.stikling.core.storage.RecordKey
import app.stikling.core.sync.CollectionRole
import app.stikling.core.storage.isDeleted
import app.stikling.core.storage.webField
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonPrimitive
import app.stikling.photos.AddPhotoButton
import app.stikling.photos.PhotoTarget
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.plantform.PickField
import app.stikling.plantform.PickSheet
import app.stikling.plantform.WaitingPhotoTile
import app.stikling.plants.DiaryText
import app.stikling.plants.PagePhotos
import app.stikling.plants.PhotoViewer

/** The photos on the lines of a problem or a case, and the ones that wait on their forms until Save. */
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

    /** True only after the inbox has been loaded. A restored form must not close with unseen photos. */
    @Composable
    fun inboxLoaded(): Boolean {
        val state by app.photos.state.collectAsStateWithLifecycle()
        return state.waiting != null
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

    /**
     * PestPhotoPick.razor: the photos on a form of a case, and which of the [plants] they are of, the ones in [seen] first.
     * The first is picked until another one is. Returns the id of the picked plant, or null with no plants to pick from.
     * [marksSeen] is whether saving marks that plant as one the pest was seen on.
     */
    @Composable
    fun onCaseForm(
        nav: ProblemNav, target: PhotoTarget, waiting: Boolean, plants: List<Plant>, seen: List<String>, marksSeen: Boolean,
    ): String? {
        var picked by rememberSaveable { mutableStateOf<String?>(null) }
        var open by rememberSaveable { mutableStateOf(false) }
        val order = remember(plants, seen) { plants.sortedBy { if (it.id in seen) 0 else 1 } }
        val plant = order.firstOrNull { it.id == picked } ?: order.firstOrNull()
        if (plant == null && !waiting) return null
        OnForm(nav, target)
        if (plant == null || !waiting) return plant?.id
        val words = nav.words
        val label = words.text(R.string.problems_photo_plant)
        val here = words.text(R.string.problems_case_seen_here)
        PickField(
            label, words.name(plant).text,
            help = if (marksSeen && plant.id !in seen) words.text(R.string.problems_photo_marks_seen) else null,
        ) { if (nav.enabled) open = true }
        if (open) {
            PickSheet(
                label, null, order.map { it.id to words.joined(words.name(it).text, here.takeIf { _ -> it.id in seen }) },
                plant.id, { open = false },
            ) {
                picked = it
                open = false
            }
        }
        return plant.id
    }

    /** Read the dates together only when the viewer opens. Keep the line order and case captions. */
    internal suspend fun dated(row: List<PlantPicture>): List<PlantPicture> {
        val zone = TimeZone.currentSystemDefault()
        val records = app.records.open().findReadable(collection.space, RecordKinds.photos.name, row.mapNotNull { guid(it.id) })
        val dates = records.filterNot { it.isDeleted() }.associate {
            it.key.id to timestamp((it.data.webField("takenAt") as? JsonPrimitive)?.content, zone)
        }
        return row.map { it.copy(takenAt = dates[guid(it.id)] ?: it.takenAt) }
    }

    /** This viewer may read existing marks; it is not the owning plant profile and cannot change photos. */
    internal suspend fun readMarks(photo: String): List<PhotoMark> {
        val id = guid(photo) ?: return emptyList()
        val store = app.records.open()
        val raw = store.find(RecordKey(collection.space, RecordKinds.photos.name, id)) ?: return emptyList()
        val plant = guid((raw.data.webField("subjectId") as? JsonPrimitive)?.content) ?: return emptyList()
        if (raw.isDeleted()) return emptyList()
        val owner = RecordKey(collection.space, RecordKinds.plants.name, plant)
        return PhotoAlbum(store, owner, CollectionRole.Viewer, null).details(id).marks
    }

    /** The photos with [ids] on a line of the plant called [name], small. A tap shows them over the whole screen. */
    @Composable
    fun OnLine(ids: List<String>, name: String, journal: List<PlantPicture>) {
        val shown = remember(ids, journal) {
            val available = journal.mapTo(hashSetOf()) { it.id }
            ids.mapNotNull(::guid).filter { it in available }.distinct()
        }
        Small(shown, journal, { name }, datedInJournal = true)
    }

    /** Some of the photos of a case. A tap shows [all] of them over the whole screen, each with the plant it is of. */
    @Composable
    fun OfCase(nav: ProblemNav, some: List<CasePhoto>, all: List<CasePhoto>) {
        val names = remember(all, nav.words) { all.associate { it.id to nav.words.name(it.plant).text } }
        val row = remember(all, names) { all.map { it.picture(names.getValue(it.id)) } }
        Small(some.map { it.id }, row, { names[it].orEmpty() })
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun Small(ids: List<String>, row: List<PlantPicture>, name: (String) -> String, datedInJournal: Boolean = false) {
        if (ids.isEmpty()) return
        val resources = LocalResources.current
        val text = remember(resources) { DiaryText(resources, resources.getString(R.string.today_language)) }
        var open by rememberSaveable { mutableStateOf<String?>(null) }
        val byId = remember(row) { row.associateBy { it.id } }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (id in ids) key(id) {
                pages.Show(byId.getValue(id), name(id), Modifier.size(88.dp)) { open = id }
            }
        }
        open?.takeIf { id -> row.any { it.id == id } }?.let { id ->
            key(collection, row) {
                val pictures = if (datedInJournal) row else produceState(row) { value = dated(row) }.value
                PhotoViewer(pictures, id, name(id), text, pages, readOnlyMarks = ::readMarks) { open = null }
            }
        }
    }
}
