package app.stikling.crosses

import androidx.compose.runtime.Composable
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication

/** Entry point for SeedLotEdit. Navigation stays with the host; onOpen receives a local Stikling route, never an external URL. */
@Composable
internal fun SeedLotEdit(app: StiklingApplication, active: ActiveRecords, revision: Long, id: String? = null, cross: String? = null, another: Boolean = false,
    onOpen: (String) -> Unit, onBack: () -> Unit) =
    BreedingPage(app, active, revision, BreedingRoute("lotEdit", id = id, cross = cross, another = another), onOpen, onBack)
