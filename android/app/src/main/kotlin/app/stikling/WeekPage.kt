package app.stikling

import androidx.compose.runtime.Composable
import app.stikling.week.WeekRoute
import kotlinx.serialization.Serializable

@Serializable
internal data class WeekPage(val visit: String) : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = with(context) {
        WeekRoute(collection, active, flowers = false, visit, back, fromToday = rootFromToday,
            away = { open(MoreDestination.Away()) },
            intervals = { open(MoreDestination.CareIntervals) })
    }
}
