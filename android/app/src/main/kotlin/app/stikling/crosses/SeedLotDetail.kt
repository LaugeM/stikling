package app.stikling.crosses

import androidx.compose.runtime.Composable
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication

/** Entry point for SeedLotDetail. Navigation stays with the host; onOpen receives a local Stikling route, never an external URL. */
@Composable
internal fun SeedLotDetail(app: StiklingApplication, active: ActiveRecords, revision: Long, id: String,
    onOpen: (String) -> Unit, onBack: () -> Unit) =
    BreedingPage(app, active, revision, BreedingRoute("lot", id = id), onOpen, onBack)
