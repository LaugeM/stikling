package app.stikling

import androidx.compose.runtime.Composable
import app.stikling.core.imports.ImportKind
import app.stikling.imports.ImportScreen
import kotlinx.serialization.Serializable

/** The normal import form, on top of Backup so Back returns to the page that opened it. */
@Serializable
internal data object BackupImportPlantsPage : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = with(context) {
        ImportScreen(collection, ImportKind.Plants, back, backLabel = R.string.backup_title)
    }
}
