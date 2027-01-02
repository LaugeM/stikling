package app.stikling

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import app.stikling.labels.LabelsPage
import kotlinx.serialization.Serializable

/** When all labels have been left out, either list can be opened. Close the source
 * inside the ordinary tab-change guard so Back never exposes a discarded draft. */
internal val LocalLabelLists = compositionLocalOf<((Boolean, () -> Unit) -> Unit)?> { null }

@Serializable
internal data object LabelsMenuPage : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) {
        LabelsPage(null, null, backLabel = LocalMenuLabel.current) { context.back() }
    }
}
