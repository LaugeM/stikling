package app.stikling.round

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.photos.PhotoTarget
import app.stikling.today.OnTimePassing
import app.stikling.plants.PagePhotos

@Composable
internal fun RoundRoute(
    visit: RoundVisit, request: RoundRequest, active: ActiveRecords, onOnePlant: () -> Unit, onClose: () -> Unit,
) {
    val round: RoundViewModel = viewModel(key = "${visit.key}|${active.role}", factory = RoundViewModel.factory(request, active, visit.saved))
    SideEffect { visit.model = round }
    if (round.finishedBeforeRestore) {
        LaunchedEffect(round) { onClose() }
        return
    }
    OnTimePassing(round, checkOnStart = true, tick = round::refreshIfNewDay)
    val state by round.state.collectAsStateWithLifecycle()
    val photo = cardPhotos(LocalActivity.current?.application as StiklingApplication, active)
    val camera = roundCameraActions(visit.key, active, state, round::photosAdded)
    Surface(Modifier.fillMaxSize()) {
        RoundScreen(
            state, round, onClose, Modifier.windowInsetsPadding(WindowInsets.safeDrawing), onOnePlant, photo,
            origin = (request as? RoundRequest.Room)?.origin ?: RoomRoundOrigin.Other, camera = camera,
        )
    }
}

/** Both navigation and the route observe the same visit, including when Add photos covers it. */
@Composable
internal fun rememberOnePlantModel(key: String, active: ActiveRecords): OnePlantViewModel =
    viewModel(key = "one-plant-$key", factory = OnePlantViewModel.factory(active))

@Composable
internal fun OnePlantRoute(key: String, active: ActiveRecords, onClose: () -> Unit) {
    val activity = LocalActivity.current as MainActivity
    val app = activity.application as StiklingApplication
    val one = rememberOnePlantModel(key, active)
    OnTimePassing(one, checkOnStart = true, tick = one::refreshIfNewDay)
    val state by one.state.collectAsStateWithLifecycle()
    val photos by app.photos.state.collectAsStateWithLifecycle()
    val result = photos.button?.takeIf { it.id != one.earlierPhotos }
    val key = (state as? OnePlantUi.Showing)?.key
    SideEffect { if (result != null && result.target?.id == key) one.toldPhotos = result.id }
    // A photo can come back from the camera for a plant that was deleted while the app was stopped
    val elsewhere = result?.takeIf {
        state != OnePlantUi.Loading && it.target?.id != key && it.target?.space == active.space && it.id != one.toldPhotos
    }
    val adding = (state as? OnePlantUi.Showing)?.let { shown ->
        val target = PhotoTarget(active.space, SubjectType.Plant, shown.key)
        OnePlantPhoto(
            busy = target in photos.busy,
            result = result?.takeIf { it.target == target },
            onTake = { activity.photoLaunchers.takePhoto(target) },
            onChoose = { activity.photoLaunchers.chooseFromGallery(target) },
        )
    }
    Surface(Modifier.fillMaxSize()) {
        OnePlantScreen(
            state, one, onClose, Modifier.windowInsetsPadding(WindowInsets.safeDrawing), one.draft, adding, cardPhotos(app, active),
            elsewhere,
        )
    }
}

@Composable
private fun cardPhotos(app: StiklingApplication, active: ActiveRecords): ShowPhoto = remember(app, active) {
    PagePhotos(app.media, active.space) { app.sync.fetchFullPhoto(active.space, it) }.onCards()
}
