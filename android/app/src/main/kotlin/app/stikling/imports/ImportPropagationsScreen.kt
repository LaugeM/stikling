package app.stikling.imports

import androidx.compose.runtime.Composable
import app.stikling.CollectionView
import app.stikling.core.imports.ImportKind

/** Open from Propagations → Import. Parent matching stays on this device. */
@Composable internal fun ImportPropagationsScreen(collection:CollectionView,onBack:()->Unit) =
    ImportScreen(collection,ImportKind.Propagations,onBack)
