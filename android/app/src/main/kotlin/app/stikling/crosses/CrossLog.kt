package app.stikling.crosses

import androidx.compose.runtime.Composable
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication

/** Entry point for CrossLog. Navigation stays with the host; onOpen receives a local Stikling route, never an external URL. */
@Composable
internal fun CrossLog(app: StiklingApplication, active: ActiveRecords, revision: Long, onOpen: (String) -> Unit, onBack: () -> Unit) =
    BreedingPage(app, active, revision, BreedingRoute("crosses"), onOpen, onBack)
