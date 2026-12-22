package app.stikling.round

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.stikling.Announced
import app.stikling.BricolageNarrow
import app.stikling.R
import app.stikling.movedOn
import app.stikling.takesFocus

/**
 * Just one plant: a day with little energy asks for one plant to look at, no list. It only lays out what
 * [OnePlantUi] already worked out and hands every tap to [actions].
 */
@Composable
fun OnePlantScreen(state: OnePlantUi, actions: OnePlantActions, onClose: () -> Unit, modifier: Modifier = Modifier) {
    BackHandler(onBack = onClose)
    val moved = movedOn(
        when (state) {
            is OnePlantUi.Showing -> state.key
            is OnePlantUi.Empty -> state.message
            else -> null
        },
    )
    val back = stringResource(R.string.round_back_today_button)
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = PageWidth).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 8.dp, end = 16.dp, top = 4.dp, bottom = 32.dp),
        ) {
            TextButton(
                onClick = onClose,
                modifier = Modifier.semantics { contentDescription = back },
                contentPadding = ButtonDefaults.TextButtonContentPadding,
            ) {
                Icon(painterResource(R.drawable.ic_chevron_left), contentDescription = null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.round_back_today))
            }
            Column(Modifier.padding(start = 8.dp)) {
                when (state) {
                    OnePlantUi.Loading -> Unit
                    is OnePlantUi.Failed -> {
                        Title(stringResource(R.string.round_one))
                        Text(
                            stringResource(R.string.one_plant_failed),
                            Modifier.padding(top = 16.dp),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    is OnePlantUi.Empty -> {
                        Title(stringResource(R.string.round_one))
                        Text(
                            state.message,
                            Modifier.padding(top = 12.dp, bottom = 20.dp).takesFocus(moved),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(onClick = onClose, shape = Control) { Text(stringResource(R.string.round_back_today_button)) }
                    }
                    is OnePlantUi.Showing -> Showing(state, actions, onClose, moved)
                }
            }
        }
    }
}

@Composable
private fun Showing(state: OnePlantUi.Showing, actions: OnePlantActions, onClose: () -> Unit, moved: Boolean) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Title(stringResource(R.string.round_one))
    Text(
        stringResource(R.string.one_plant_lead),
        Modifier.padding(top = 4.dp, bottom = 16.dp),
        style = MaterialTheme.typography.bodyLarge,
        color = colors.onSurfaceVariant,
    )
    Column(Modifier.fillMaxWidth().clip(shape).background(colors.surface).border(1.dp, colors.outlineVariant, shape)) {
        // Where the photo goes: there are no photos on the phone yet, so it shows the tile's drawing.
        Box(
            Modifier.fillMaxWidth().heightIn(min = 112.dp).background(colors.tertiaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(R.drawable.ic_sprout), contentDescription = null, Modifier.size(56.dp), tint = colors.tertiary)
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // One sentence for a screen reader, and where focus goes when One more brings up another plant
            key(state.key) {
              Column(
                  Modifier.fillMaxWidth().takesFocus(moved)
                      .clearAndSetSemantics { contentDescription = state.description },
                  verticalArrangement = Arrangement.spacedBy(4.dp),
              ) {
                  Text(
                      state.name,
                      style = if (state.italicName) {
                          // Bricolage has no italic, so a botanical name is set in the system font.
                          MaterialTheme.typography.titleLarge.copy(
                              fontFamily = null, fontStyle = FontStyle.Italic, fontWeight = FontWeight.SemiBold,
                          )
                      } else {
                          MaterialTheme.typography.titleLarge.copy(fontFamily = BricolageNarrow, fontSize = 26.sp, lineHeight = 30.sp)
                      },
                      color = colors.onSurface,
                  )
                  state.species?.let {
                      Text(it, style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic), color = colors.onSurfaceVariant)
                  }
                  state.place?.let {
                      Text(it, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp), color = colors.onSurfaceVariant)
                  }
                  state.flag?.let {
                      Text(
                          "${stringResource(R.string.today_needs_attention)} $it".trim(),
                          style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                          color = colors.onSurface,
                      )
                  }
              }
            }
            Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.canLookOver) Button(
                    onClick = actions::lookedOver,
                    enabled = !state.busy && !state.lookedOver,
                    shape = Control,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .semantics { toggleableState = ToggleableState(state.lookedOver) },
                ) { Answer(stringResource(R.string.round_looked_over), state.lookedOver) }
                OutlinedButton(
                    // Green text, as the web's outline buttons: the Material default here is a muted grey
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.primary),
                    onClick = actions::water,
                    enabled = !state.busy && !state.watered,
                    shape = Control,
                    border = BorderStroke(1.dp, if (state.busy || state.watered) colors.outlineVariant else colors.primary),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .semantics { toggleableState = ToggleableState(state.watered) },
                ) { Answer(state.waterLabel, state.watered) }
            }
            Announced {
                state.status?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.error) }
            }
        }
    }
    Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.primary),
            onClick = onClose,
            shape = Control,
            border = BorderStroke(1.dp, colors.primary),
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        ) { Text(stringResource(R.string.one_plant_enough), style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp)) }
        OutlinedButton(
            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.primary),
            onClick = actions::oneMore,
            enabled = !state.busy,
            shape = Control,
            border = BorderStroke(1.dp, if (state.busy) colors.outlineVariant else colors.primary),
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        ) { Text(stringResource(R.string.one_plant_more), style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp)) }
    }
}
