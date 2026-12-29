package app.stikling.crosses

import androidx.compose.runtime.Composable
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication

/** Entry point for SeedLots. Navigation stays with the host; onOpen receives a local Stikling route, never an external URL. */
@Composable
internal fun SeedLots(app: StiklingApplication, active: ActiveRecords, revision: Long, onOpen: (String) -> Unit, onBack: () -> Unit) =
    BreedingPage(app, active, revision, BreedingRoute("lots"), onOpen, onBack)
