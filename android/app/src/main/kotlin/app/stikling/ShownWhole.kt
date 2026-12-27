package app.stikling

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier

/**
 * For a question that opens where the button for it was, often at the bottom edge of the screen. The page scrolls so all of
 * it is seen.
 */
@Composable
internal fun ShownWhole(verticalArrangement: Arrangement.Vertical = Arrangement.Top, content: @Composable ColumnScope.() -> Unit) {
    val whole = remember { BringIntoViewRequester() }
    LaunchedEffect(whole) { whole.bringIntoView() }
    Column(Modifier.fillMaxWidth().bringIntoViewRequester(whole), verticalArrangement, content = content)
}
