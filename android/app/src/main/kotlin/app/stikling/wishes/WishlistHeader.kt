package app.stikling.wishes

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.problems.BackButton
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Title

@Composable
internal fun WishlistHeader(backLabel: Int, back: () -> Unit, mayAdd: Boolean, add: () -> Unit) {
    BackButton(stringResource(backLabel), back)
    Title(stringResource(R.string.wishes_wishlist_title))
    Muted(stringResource(R.string.wishes_wishlist_text_heading))
    if (mayAdd) PrimaryButton(stringResource(R.string.wishes_wishlist_add), true, add)
}

/** The row is an edit action only for editors; links inside are independent actions for readers too. */
@Composable
internal fun WishPanel(open: (() -> Unit)?, content: @Composable () -> Unit) {
    if (open == null) Panel { content() }
    else Box(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
        .clickable(role = Role.Button, onClick = open).heightIn(min = 48.dp)) {
        Panel { content() }
    }
}
