package app.stikling

import androidx.compose.runtime.Composable
import app.stikling.week.WeekRoute
import kotlinx.serialization.Serializable

@Serializable
internal data object FloweringPage : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = with(context) {
        WeekRoute(collection, active, flowers = true, visit = "flowers", back = back, help = { open(HelpTopicPage("care", "flowering")) })
    }
}
