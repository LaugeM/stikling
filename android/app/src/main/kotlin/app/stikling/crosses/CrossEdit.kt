package app.stikling.crosses

import androidx.compose.runtime.Composable
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication

/** Entry point for CrossEdit. Navigation stays with the host; onOpen receives a local Stikling route, never an external URL. */
@Composable
internal fun CrossEdit(app: StiklingApplication, active: ActiveRecords, revision: Long, id: String? = null, pod: String? = null, donor: String? = null, stored: String? = null,
    onOpen: (String) -> Unit, onBack: () -> Unit) =
    BreedingPage(app, active, revision, BreedingRoute("crossEdit", id = id, pod = pod, donor = donor, stored = stored), onOpen, onBack)
