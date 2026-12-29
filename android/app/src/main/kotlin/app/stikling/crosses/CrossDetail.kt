package app.stikling.crosses

import androidx.compose.runtime.Composable
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication

/** Entry point for CrossDetail. Navigation stays with the host; onOpen receives a local Stikling route, never an external URL. */
@Composable
internal fun CrossDetail(app: StiklingApplication, active: ActiveRecords, revision: Long, id: String,
    onOpen: (String) -> Unit, onBack: () -> Unit) =
    BreedingPage(app, active, revision, BreedingRoute("cross", id = id), onOpen, onBack)
