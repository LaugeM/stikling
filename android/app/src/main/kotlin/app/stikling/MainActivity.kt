package app.stikling

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            StiklingTheme { StiklingApp() }
        }
    }
}

private enum class Tab(val label: Int, val icon: Int, val title: Int, val text: Int) {
    Today(R.string.today, R.drawable.ic_today, R.string.today_title, R.string.today_text),
    Plants(R.string.plants, R.drawable.ic_plants, R.string.plants_title, R.string.plants_text),
    Propagate(R.string.propagate, R.drawable.ic_propagate, R.string.propagate_title, R.string.propagate_text),
    More(R.string.more, R.drawable.ic_more, R.string.more_title, R.string.more_text),
}

@Composable
private fun StiklingApp() {
    var current by rememberSaveable { mutableStateOf(Tab.Today) }
    BackHandler(enabled = current != Tab.Today) { current = Tab.Today }
    Scaffold(
        bottomBar = { BottomNavigation(current) { current = it } },
    ) { insets ->
        Column(
            modifier = Modifier.fillMaxSize().padding(insets),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        painterResource(R.drawable.ic_sprout), contentDescription = null,
                        modifier = Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            HorizontalDivider()
            key(current) { EmptyPage(current) }
        }
    }
}

@Composable
private fun BottomNavigation(current: Tab, select: (Tab) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column {
        HorizontalDivider()
        NavigationBar(containerColor = colors.surface) {
            for (tab in Tab.entries) {
                val selected = current == tab
                NavigationBarItem(
                    selected = selected,
                    onClick = { select(tab) },
                    icon = { Icon(painterResource(tab.icon), contentDescription = null) },
                    label = {
                        Text(
                            stringResource(tab.label),
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            style = MaterialTheme.typography.labelMedium,
                            textAlign = TextAlign.Center,
                        )
                    },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = colors.onPrimaryContainer,
                        selectedTextColor = colors.onPrimaryContainer,
                        indicatorColor = colors.primaryContainer,
                        unselectedIconColor = colors.onSurfaceVariant,
                        unselectedTextColor = colors.onSurfaceVariant,
                    ),
                )
            }
        }
    }
}

@Composable
private fun EmptyPage(tab: Tab) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.widthIn(max = 560.dp).fillMaxWidth()
            .verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(tab.label),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineLarge,
        )
        Surface(
            modifier = Modifier.drawWithCache {
                val border = if (tab == Tab.More) colors.outlineVariant else colors.primary
                val radius = CornerRadius(12.dp.toPx())
                val stroke = Stroke(
                    width = 2.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())),
                )
                onDrawWithContent {
                    drawContent()
                    drawRoundRect(border, cornerRadius = radius, style = stroke)
                }
            },
            shape = MaterialTheme.shapes.medium,
            color = if (tab == Tab.More) colors.surface else colors.primaryContainer,
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (tab) {
                    Tab.Today, Tab.Plants -> PlantDrawing()
                    Tab.Propagate -> CuttingDrawing()
                    Tab.More -> Icon(painterResource(tab.icon), contentDescription = null)
                }
                Text(
                    stringResource(tab.title),
                    style = MaterialTheme.typography.titleLarge,
                    textAlign = TextAlign.Center,
                )
                Text(
                    stringResource(tab.text),
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (tab == Tab.More) colors.onSurfaceVariant else colors.onBackground,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
