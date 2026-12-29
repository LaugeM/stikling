package app.stikling.crosses

import androidx.compose.runtime.Composable
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication

/** Entry point for CrossCompare. Navigation stays with the host; onOpen receives a local Stikling route, never an external URL. */
@Composable
internal fun CrossCompare(app: StiklingApplication, active: ActiveRecords, revision: Long, id: String, ids: String?,
    onOpen: (String) -> Unit, onBack: () -> Unit) =
    BreedingPage(app, active, revision, BreedingRoute("compare", id = id, ids = ids), onOpen, onBack)
