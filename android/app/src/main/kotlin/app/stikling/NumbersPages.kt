package app.stikling

import androidx.compose.runtime.Composable
import app.stikling.numbers.NumbersMoneyScreen
import app.stikling.numbers.NumbersResultsScreen
import app.stikling.numbers.NumbersYearScreen
import kotlinx.serialization.Serializable

@Serializable
internal data object MoneyDestination : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = with(context) {
        NumbersMoneyScreen(collection, onBack = back)
    }
}

@Serializable
internal data object PropagationResultsDestination : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = with(context) {
        NumbersResultsScreen(collection, onBack = back, onAddPlant = addPlant, onAddBatch = addBatch)
    }
}

/** A promotion in early January links to last year's deck, unlike the year-so-far link. */
@Serializable
internal data class SeasonYearDestination(val season: Int) : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = with(context) {
        NumbersYearScreen(collection, onBack = back, onToday = back, onAddPlant = addPlant, initialYear = season)
    }
}

@Serializable
internal data object YearDestination : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = with(context) {
        NumbersYearScreen(collection, onBack = back, onToday = back.takeIf { rootFromToday }, onAddPlant = addPlant)
    }
}
