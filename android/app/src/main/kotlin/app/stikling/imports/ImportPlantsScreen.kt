package app.stikling.imports

import androidx.compose.runtime.Composable
import app.stikling.CollectionView
import app.stikling.core.imports.ImportKind

/** Open from Plants → Import. No URI, network permission, or preselected collection data is required. */
@Composable internal fun ImportPlantsScreen(collection:CollectionView,onBack:()->Unit) =
    ImportScreen(collection,ImportKind.Plants,onBack)
