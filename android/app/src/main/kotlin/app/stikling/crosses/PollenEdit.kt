package app.stikling.crosses

import androidx.compose.runtime.Composable
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication

/** Entry point for PollenEdit. Navigation stays with the host; onOpen receives a local Stikling route, never an external URL. */
@Composable
internal fun PollenEdit(app: StiklingApplication, active: ActiveRecords, revision: Long, id: String? = null, plant: String? = null,
    onOpen: (String) -> Unit, onBack: () -> Unit) =
    BreedingPage(app, active, revision, BreedingRoute("pollenEdit", id = id, pod = plant), onOpen, onBack)
