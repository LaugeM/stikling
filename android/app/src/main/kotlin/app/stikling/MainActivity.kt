package app.stikling

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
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
import app.stikling.account.AccountSession
import app.stikling.account.Accounts
import app.stikling.plants.PlantsScreen
import app.stikling.propagations.PropagationRoute
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.round.RoundRequest
import app.stikling.round.RoundScreen
import app.stikling.round.RoundViewModel
import app.stikling.reminders.ReminderNotification
import app.stikling.rooms.RoomsScreen
import app.stikling.today.TodayScreen
import app.stikling.today.TodayUi
import app.stikling.today.TodayViewModel
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    // Counts taps on the daily notification, so each one brings Today to the front.
    private val openToday = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Open the record store early, off the main thread, so it is ready when a screen asks.
        lifecycleScope.launch { (application as StiklingApplication).records.open() }
        // Only the first start: a recreated activity keeps the tab the person was on.
        if (savedInstanceState == null && opensToday(intent)) openToday.intValue++
        val appearance = DeviceAppearancePreferences(applicationContext)
        val account = Accounts.session(applicationContext)
        setContent {
            LaunchedEffect(account) { account.load() }
            var systemColours by remember { mutableStateOf(appearance.systemColours) }
            val today: TodayViewModel = viewModel(factory = TodayViewModel.Factory)
            val todayState by today.state.collectAsStateWithLifecycle()
            val notifications: NotificationSettingsViewModel = viewModel()
            val notificationState by notifications.state.collectAsStateWithLifecycle()
            var allowed by remember { mutableStateOf(notificationsAllowed(applicationContext)) }
            // Read the records again each time the app comes to the front, so Today is never a day old.
            LifecycleEventEffect(Lifecycle.Event.ON_START) { today.refresh() }
            // Notifications may have been allowed or blocked in Android's settings in the meantime.
            LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
                allowed = notificationsAllowed(applicationContext)
                notifications.refresh()
            }
            StiklingTheme(dynamicColor = systemColours) {
                val plants = rememberSaveableStateHolder()
                // The open round, saved as text so it survives the activity being recreated. The number makes
                // each start a fresh view model, so a round opened again reads the records again.
                var round by rememberSaveable { mutableStateOf<String?>(null) }
                val open = round?.substringAfter('|')?.let(RoundRequest::restore)
                if (open != null) {
                    RoundRoute(round!!, open) {
                        round = null
                        today.refresh()
                    }
                } else {
                    StiklingApp(
                        account,
                        todayState,
                        plants = {
                            val app = application as StiklingApplication
                            val view by app.collectionView.collectAsStateWithLifecycle()
                            plants.SaveableStateProvider(view.space.id) { PlantsScreen(app, view) }
                        },
                        onStartRound = { round = "${System.nanoTime()}|${it.save()}" },
                        systemColours = systemColours,
                        systemColoursAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
                        onSystemColoursChanged = { enabled ->
                            appearance.systemColours = enabled
                            systemColours = enabled
                        },
                        openToday = openToday.intValue,
                    ) {
                        notificationState?.let { state ->
                            NotificationSettings(
                                state, allowed,
                                onTurnOn = notifications::turnOn,
                                onTurnOff = notifications::turnOff,
                                onTime = notifications::setTime,
                                onDays = notifications::setDays,
                                onWeekdays = notifications::setWeekdays,
                                onAllowedChanged = { allowed = notificationsAllowed(applicationContext) },
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (opensToday(intent)) openToday.intValue++
    }

    private fun opensToday(intent: Intent?) =
        intent?.getBooleanExtra(ReminderNotification.EXTRA_OPEN_TODAY, false) == true
}

private enum class Tab(val label: Int, val icon: Int, val emptyTitle: Int? = null, val emptyText: Int? = null) {
    Today(R.string.today, R.drawable.ic_today, R.string.today_title, R.string.today_text),
    Plants(R.string.plants, R.drawable.ic_plants, R.string.plants_title, R.string.plants_text),
    Propagate(R.string.propagate, R.drawable.ic_propagate, R.string.propagate_title, R.string.propagate_text),
    More(R.string.more, R.drawable.ic_more),
}

@Composable
private fun RoundRoute(key: String, request: RoundRequest, onClose: () -> Unit) {
    val round: RoundViewModel = viewModel(key = key, factory = RoundViewModel.factory(request))
    val state by round.state.collectAsStateWithLifecycle()
    Surface(Modifier.fillMaxSize()) {
        RoundScreen(state, round, onClose, Modifier.windowInsetsPadding(WindowInsets.safeDrawing))
    }
}

@Composable
private fun StiklingApp(
    account: AccountSession,
    todayState: TodayUi,
    plants: @Composable () -> Unit,
    onStartRound: (RoundRequest) -> Unit,
    systemColours: Boolean,
    systemColoursAvailable: Boolean,
    onSystemColoursChanged: (Boolean) -> Unit,
    openToday: Int = 0,
    notificationSettings: @Composable () -> Unit = {},
) {
    var current by rememberSaveable { mutableStateOf(Tab.Today) }
    var roomsOpen by rememberSaveable { mutableStateOf(false) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(openToday) {
        if (openToday > 0) {
            roomsOpen = false
            settingsOpen = false
            current = Tab.Today
        }
    }
    BackHandler(enabled = current != Tab.Today) {
        when {
            roomsOpen -> roomsOpen = false
            settingsOpen -> settingsOpen = false
            else -> current = Tab.Today
        }
    }
    Scaffold(
        topBar = {
            Surface {
                Row(
                    Modifier.fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.statusBars)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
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
        },
        bottomBar = {
            BottomNavigation(current) {
                roomsOpen = false
                settingsOpen = false
                current = it
            }
        },
    ) { insets ->
        Column(
            modifier = Modifier.fillMaxSize().padding(insets),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            HorizontalDivider()
            key(current) {
                when {
                    current == Tab.Today -> TodayScreen(todayState, onStartRound)
                    current == Tab.Plants -> plants()
                    current == Tab.Propagate -> PropagationRoute { EmptyPage(current) }
                    current != Tab.More -> EmptyPage(current)
                    roomsOpen -> RoomsScreen(onBack = { roomsOpen = false })
                    settingsOpen -> AppearanceSettings(
                        systemColours,
                        systemColoursAvailable,
                        onSystemColoursChanged,
                        onBack = { settingsOpen = false },
                        notifications = notificationSettings,
                    )
                    else -> MorePage(
                        account,
                        onOpenRooms = { roomsOpen = true },
                        onOpenSettings = { settingsOpen = true },
                    )
                }
            }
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
    val title = requireNotNull(tab.emptyTitle)
    val text = requireNotNull(tab.emptyText)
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
        FirstRunCard(stringResource(title), stringResource(text)) {
            when (tab) {
                Tab.Today, Tab.Plants -> PlantDrawing()
                Tab.Propagate -> CuttingDrawing()
                Tab.More -> Unit
            }
        }
    }
}
