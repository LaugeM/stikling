package app.stikling.orders

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.orders.Parcel
import app.stikling.problems.Title

/** The order is still readable when only the old name survives. Never link to another seller by guessing a name. */
@Composable
internal fun OrderSellerTitle(order: Parcel, open: (String) -> Unit) {
    val name = order.sellerName.orEmpty()
    val title = stringResource(R.string.orders_detail_title, name)
    val seller = order.sellerId
    if (seller == null || name.isBlank()) {
        Title(title)
        return
    }
    val color = MaterialTheme.colorScheme.primary
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = stringResource(R.string.wishes_wishlist_see_label, name)) {
            open("order-seller:$seller")
        }.semantics(mergeDescendants = true) { heading() }.heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), color = color, style = MaterialTheme.typography.headlineLarge)
        Icon(painterResource(R.drawable.ic_chevron_right), null, Modifier.size(20.dp), tint = color)
    }
}
