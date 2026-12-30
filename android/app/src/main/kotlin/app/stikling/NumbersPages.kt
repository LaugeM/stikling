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

@Serializable
internal data object YearDestination : MoreDestination.CollectionPage {
    @Composable override fun Content(context: MorePageContext) = with(context) {
        NumbersYearScreen(collection, onBack = back, onToday = back.takeIf { rootFromToday }, onAddPlant = addPlant)
    }
}
