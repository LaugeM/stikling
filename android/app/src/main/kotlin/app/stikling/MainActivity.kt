package app.stikling

import app.stikling.core.today.GoodMonthKind
import android.content.Intent
import app.stikling.receiving.ReceiveActivity
import app.stikling.receiving.receivedToken
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.serialization.json.Json
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.core.tour.ColeusFamily
import app.stikling.core.tour.TourStop
import app.stikling.tour.*
import app.stikling.account.AccountSession
import app.stikling.account.AccountState
import app.stikling.account.RemoveFromPhone
import app.stikling.account.rememberSignIn
import app.stikling.careintervals.DoneCareAction
import app.stikling.today.rememberTodayButtons
import app.stikling.today.rememberTodayMoves
import app.stikling.careintervals.TodayCareActions
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.photos.AddPhotosRoute
import app.stikling.photos.AddPhotosRow
import app.stikling.photos.MissingPhotosCard
import app.stikling.photos.PhotoLaunchers
import app.stikling.photos.PhotoTarget
import app.stikling.photos.ShareActivity
import app.stikling.plants.ControlShape
import app.stikling.plants.newPhotosPlantPage
import app.stikling.plants.OpenPages
import app.stikling.plants.InitialGoodMonth
import app.stikling.plants.PlantsScreen
import app.stikling.plantform.ExternalFormExit
import app.stikling.plantform.UnsavedForm
import app.stikling.plantform.UnsavedForms
import app.stikling.edits.sheetOwner
import app.stikling.plantform.FormPlace
import app.stikling.plantform.KeepPage
import app.stikling.plantform.LocalFormPlace
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.plantform.UnsavedFormsDialog
import app.stikling.plantform.rememberUnsavedForms
import app.stikling.problems.LocalOpenProblem
import app.stikling.problems.LocalReportProblem
import app.stikling.problems.Pages as ProblemPages
import app.stikling.problems.PestsRow
import app.stikling.problems.ProblemsRoute
import app.stikling.propagations.ImportLink
import app.stikling.propagations.PropagationRoute
import app.stikling.propagations.rememberPropagationVisit
import app.stikling.reminders.ReminderNotification
import app.stikling.round.OnePlantRoute
import app.stikling.round.OnePlantUi
import app.stikling.round.rememberOnePlantModel
import app.stikling.maps.LocalMapRound
import app.stikling.round.RoundRequest
import app.stikling.round.RoundRoute
import app.stikling.round.RoundVisit
import app.stikling.search.SearchScreen
import app.stikling.core.tidy.TidyUpRules
import app.stikling.settings.CollectionNumberSetting
import app.stikling.settings.LocalUnits
import app.stikling.settings.PersonalSetting
import app.stikling.settings.PersonalSettings
import app.stikling.settings.PersonalSettingsViewModel
import app.stikling.settings.SettingsHeading
import app.stikling.settings.unitsOf
import app.stikling.today.ComingBackUi
import app.stikling.today.EasyDay
import app.stikling.today.FirstCollectionLink
import app.stikling.today.LocalRowPhotos
import app.stikling.today.OnTimePassing
import app.stikling.today.TodayAwayActions
import app.stikling.today.TodayAwayState
import app.stikling.today.TodayComingBackActions
import app.stikling.today.TodayComingBackState
import app.stikling.today.TodayScreen
import app.stikling.today.TodayUi
import app.stikling.today.TodayViewModel
import app.stikling.today.rowPhotos
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.delay

class MainActivity : StiklingActivity() {
    internal var compareSession: app.stikling.compare.CompareSession? = null
        private set

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Android can deny clipboard reads when a session ends in the background.
        if (hasFocus) (application as StiklingApplication).calendarClipboard.onFocus()
    }

    // A tapped link that hasn't been opened yet, also one that can't be read.
    private var received by mutableStateOf<String?>(null)

    private fun receiveLink(intent: Intent) {
        // Opening the app from recent apps can bring the same link again.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        intent.getStringExtra(ReceiveActivity.EXTRA_LINK)?.let { received = it }
    }

    // Counts taps on the daily notification or widget, so each one brings Today to the front.
    private val openToday = mutableIntStateOf(0)

    // The same for photos sent here from the share menu, which open Add photos.
    private val openPhotos = mutableIntStateOf(0)

    private var round by mutableStateOf<RoundVisit?>(null)

    internal val photoLaunchers = PhotoLaunchers(this)

    /**
     * When an install screen or a tool started the app, a tap on its icon starts it once more on top of what is
     * open. Closing this one shows the first one as it was left. Without a new task the one below can be another
     * app, and closing would leave nothing open.
     */
    private fun startedOnTop() = !isTaskRoot && intent.action == Intent.ACTION_MAIN &&
        intent.hasCategory(Intent.CATEGORY_LAUNCHER) && intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && startedOnTop()) return finish()
        enableEdgeToEdge()
        val app = application as StiklingApplication
        compareSession = app.comparisonDrafts.start(savedInstanceState?.getBundle("compareVisits"))
        if (savedInstanceState == null) app.clearLeftIdentificationPhotos()
        // The counts survive the process ending, so a tap after that is not lost against seenToday.
        if (savedInstanceState != null) {
            round = RoundVisit.restore(savedInstanceState.getBundle(KEY_ROUND))
            openToday.intValue = savedInstanceState.getInt(KEY_OPEN_TODAY, 0)
            openPhotos.intValue = savedInstanceState.getInt(KEY_OPEN_PHOTOS, 0)
        }
        // Only the first start: a recreated activity keeps the tab the person was on.
        if (savedInstanceState == null && opensToday(intent)) openToday.intValue++
        if (savedInstanceState == null && opensPhotos(intent)) openPhotos.intValue++
        if (savedInstanceState == null) receiveLink(intent) else received = savedInstanceState.getString("received")
        val appearance = DeviceAppearancePreferences(applicationContext)
        val account = app.account
        setContent {
            val status by app.sync.state.collectAsStateWithLifecycle()
            val view by app.collectionView.collectAsStateWithLifecycle()
            // The two flows can arrive in different frames during an account change.
            val sync = if (status.active?.space == view.space) status else status.copy(
                active = null,
                localLoaded = status.active == null && status.localLoaded,
            )
            // If sync arrives first, the initial view can still be the startup placeholder.
            // A later change of view while sync stays put is a switch away from that collection.
            val initialSpace = remember(status.active?.space) { view.space }
            val collectionPending = sync.active == null && !sync.localLoaded &&
                (status.active == null || view.space == initialSpace)
            val active = sync.active
            val scope = active?.space?.id
            var systemColours by remember { mutableStateOf(appearance.systemColours) }
            val today: TodayViewModel = viewModel(key = "today-$scope", factory = TodayViewModel.Factory)
            val todayState by key(scope) { today.state.collectAsStateWithLifecycle() }
            val todayCareState by key(scope) { today.careState.collectAsStateWithLifecycle() }
            val todayAwayState by key(scope) { today.awayState.collectAsStateWithLifecycle() }
            val todayComingBackState by key(scope) { today.comingBackState.collectAsStateWithLifecycle() }
            val todayCareActions = active?.let { owner ->
                object : TodayCareActions {
                    override val canLog = owner.canLog
                    override val careState = todayCareState
                    override fun logCare(group: app.stikling.today.CareGroupUi, items: List<app.stikling.today.CareItemUi>, all: Boolean) =
                        today.logCare(owner, group, items, all)
                    override fun undoCare(action: DoneCareAction) = today.undoCare(owner, action)
                    override fun careFocused(id: String) = today.careFocused(id)
                }
            }
            val notifications = active?.takeIf { sync.settingsReady }?.let {
                viewModel<NotificationSettingsViewModel>(key = "notifications-$scope-${it.hashCode()}") {
                    NotificationSettingsViewModel(app, it)
                }
            }
            val personal = active?.takeIf { sync.settingsReady }?.let {
                viewModel<PersonalSettingsViewModel>(key = "settings-${System.identityHashCode(it.login)}-${it.personId}") {
                    PersonalSettingsViewModel(app, it)
                }
            }
            val personalSettings = personal?.let { model ->
                val ui by key(model) { model.state.collectAsStateWithLifecycle() }
                PersonalSettings(ui, model::choose, model::forget)
            }
            val units by produceState(PlantFormUnits(), view, active) { if (active != null) value = app.unitsOf(active) }
            LaunchedEffect(view, active) {
                if (active != null) today.refresh(active)
                notifications?.refresh()
                if (active != null) personal?.refresh(active)
            }
            var allowed by remember { mutableStateOf(notificationsAllowed(applicationContext)) }
            // Read the records again each time the app comes to the front, so Today is never a day old.
            LifecycleEventEffect(Lifecycle.Event.ON_START) { if (active != null) today.refresh(active) }
            // The day can pass while the app stays in front, so a tick from the system reads it again.
            if (active != null) OnTimePassing(active) { today.refreshIfNewDay(active) }
            // Notifications may have been allowed or blocked in Android's settings in the meantime.
            LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
                allowed = notificationsAllowed(applicationContext)
                notifications?.refresh()
            }
            LaunchedEffect(active, personalSettings?.ui) {
                if (active != null) app.look.follow(active, personalSettings?.ui)
            }
            StiklingTheme(dynamicColor = systemColours) { CompositionLocalProvider(
                LocalUnits provides units,
                LocalKeepScreenOn provides (personalSettings?.ui?.page?.keepScreenOn ?: true),
            ) {
                var interrupted by remember { mutableStateOf(app.pickedCopies.interrupted) }
                if (interrupted) {
                    fun dismiss() {
                        app.pickedCopies.acknowledge()
                        interrupted = false
                    }
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = ::dismiss,
                        text = { Text(stringResource(R.string.backup_copy_interrupted)) },
                        confirmButton = { Button(onClick = ::dismiss) { Text(stringResource(android.R.string.ok)) } },
                    )
                }
                val plants = rememberSaveableStateHolder()
                // Keeps the open tab while a page covers it, so Add photos goes back to More
                val tabs = rememberSaveableStateHolder()
                val visit = round
                val open = visit?.request(active)
                LaunchedEffect(active, visit, sync.failed) {
                    if (open == null && (active != null || sync.signedIn && sync.failed)) round = null
                }
                // Just one plant is a screen of its own, opened the same way
                var onePlant by rememberSaveable { mutableStateOf<String?>(null) }
                var addPhotos by rememberSaveable { mutableStateOf(false) }
                // The counts come back when the activity is recreated, so only one that has grown is a new tap
                var seenToday by rememberSaveable { mutableIntStateOf(0) }
                var seenPhotos by rememberSaveable { mutableIntStateOf(0) }
                val unsaved = rememberUnsavedForms()
                var external by rememberSaveable(stateSaver = ExternalFormExit.saver) { mutableStateOf(ExternalFormExit()) }
                var photosChosen by rememberSaveable(addPhotos) { mutableStateOf(false) }
                val onePlantOpen = onePlant?.takeIf { active?.canLog == true && it.startsWith("$scope|") }
                // Read the same draft and submission even when Add photos is on top of Just one plant.
                val one = onePlantOpen?.let { rememberOnePlantModel(it, checkNotNull(active)) }
                val oneState = one?.state?.collectAsStateWithLifecycle()?.value
                val photoState = if (one != null || addPhotos) app.photos.state.collectAsStateWithLifecycle().value else null
                fun writing(state: OnePlantUi?, busyPhotos: Set<PhotoTarget?>): Boolean {
                    val plant = state as? OnePlantUi.Showing
                    return unsaved.isSaving || addPhotos && null in busyPhotos || plant?.busy == true ||
                        plant != null && busyPhotos.any { it?.space == active?.space && it?.id == plant.key }
                }
                val saving = writing(oneState, photoState?.busy?.keys.orEmpty())
                fun savingNow() = writing(one?.state?.value, app.photos.state.value.busy.keys)
                val noteTyped = one?.draft?.leftBehind(null) != null
                val hasCover = addPhotos || onePlant != null || visit != null
                fun lost() = unsaved.remaining(external.tabs, view.space.id, received != null) +
                    (if (addPhotos) unsaved.photoForms(view.space.id) else emptyList())
                fun beforeCover() {
                    // Capture the tab while its actual forms are still drawn, not after a Scaffold subcomposition is disposed.
                    unsaved.beforeCover?.invoke()?.let { external = external.copy(tabs = it) }
                }
                // Only the count, so a photo on its way doesn't draw the whole app again
                val waitingPhotos by remember { app.photos.state.map { it.toSort }.distinctUntilChanged() }
                    .collectAsStateWithLifecycle(0)
                LaunchedEffect(Unit) { app.photos.load() }
                fun showPhotos() {
                    beforeCover()
                    addPhotos = true
                }
                fun uncover() {
                    round = null
                    onePlant = null
                    if (addPhotos) {
                        app.photos.pageClosed()
                        unsaved.photoForms(view.space.id).forEach { unsaved.close(it.id) }
                    }
                    addPhotos = false
                }
                fun tapped() {
                    val dirty = hasCover && (noteTyped || photosChosen || lost().isNotEmpty())
                    external = external.tap(view.space.id, received, dirty, savingNow(), ::uncover)
                }
                val ready = active != null || sync.localLoaded && onePlant == null && visit == null
                LaunchedEffect(openToday.intValue, ready) {
                    if (ready && openToday.intValue != seenToday) {
                        seenToday = openToday.intValue
                        tapped()
                    }
                }
                // Links wait for a write. Widget taps during a write don't abandon its result or run later.
                LaunchedEffect(received, active, saving) {
                    if (received != null && active != null && hasCover && !saving) tapped()
                }
                LaunchedEffect(openPhotos.intValue) {
                    if (openPhotos.intValue != seenPhotos) {
                        seenPhotos = openPhotos.intValue
                        // Shared files still wait in the inbox if the form must stay to hear how its save went.
                        if (!savingNow() && unsaved.asked.isEmpty()) showPhotos()
                    }
                }
                LaunchedEffect(active, external.questionIn) {
                    if (active != null && external.questionIn != null && external.questionIn != active.space.id) {
                        external = external.stay()
                        received = null
                    }
                }
                LaunchedEffect(active) {
                    if (onePlantOpen == null && (active != null || sync.signedIn && sync.failed)) onePlant = null
                }
                val startOnePlant = { beforeCover(); onePlant = "$scope|${System.nanoTime()}" }
                if (addPhotos) {
                    CompositionLocalProvider(LocalUnsavedForms provides unsaved, LocalFormPlace provides FormPlace.PhotoInbox) {
                        AddPhotosRoute(app, sync, view, photoLaunchers, { photosChosen = it }, onToday = {
                            // Use the ordinary Today route, including its guard for any forms under the inbox.
                            tapped()
                        }) { addPhotos = false }
                    }
                } else if (open != null) {
                    RoundRoute(checkNotNull(visit), open, checkNotNull(active), onOnePlant = {
                        round = null
                        startOnePlant()
                    }) {
                        round = null
                        today.refresh(active)
                    }
                } else if (onePlantOpen != null) {
                    OnePlantRoute(onePlantOpen, checkNotNull(active)) {
                        onePlant = null
                        today.refresh(active)
                    }
                } else if (onePlant != null || visit != null) {
                    // Its collection isn't ready yet. Do not mount the covered tabs and replace their saved exit information.
                    CollectionUnavailable(sync)
                } else tabs.KeepPage("tabs") {
                    StiklingApp(
                        account,
                        if (active == null) TodayUi.Loading else todayState,
                        sync,
                        app.sync::refresh,
                        collection = view,
                        collectionPending = collectionPending,
                        plants = { addPlant, onAdded ->
                            plants.KeepPage(view.space.id) { PlantsScreen(app, view, addPlant, onAdded) }
                        },
                        forgetPlants = { plants.removeState(view.space.id) },
                        loadTourExample = app::openColeusExample,
                        removeTourExample = app::removeColeusExample,
                        onStartRound = { beforeCover(); round = RoundVisit(checkNotNull(scope), it) },
                        onOnePlant = startOnePlant,
                        todayButtons = rememberTodayButtons(app, active, photoLaunchers) { today.refresh(active) },
                        todayMoves = rememberTodayMoves(app, active) { today.refresh(active) },
                        careActions = todayCareActions,
                        awayState = todayAwayState,
                        onImBack = { owner -> today.imBack(owner) },
                        comingBackState = todayComingBackState,
                        onAnswerNote = { owner, note, again -> today.answerComingBack(owner, note, again) },
                        onAddPhotos = ::showPhotos,
                        photos = { AddPhotosRow(app, active, ::showPhotos) },
                        missingPhotos = { open -> MissingPhotosCard(app, active, open, ::showPhotos) },
                        waitingPhotos = waitingPhotos,
                        systemColours = systemColours,
                        systemColoursAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
                        onSystemColoursChanged = { enabled ->
                            appearance.systemColours = enabled
                            systemColours = enabled
                        },
                        openToday = external.today,
                        receivedLink = received.takeIf { external.questionIn == null },
                        onReceived = { received = null },
                        unsaved = unsaved,
                        takeApproval = { destination ->
                            val answer = external.approved(view.space.id, destination)
                            external = external.handled(destination)
                            answer
                        },
                        removal = app.removal,
                        peopleSync = app.sync,
                        personalSettings = personalSettings,
                        collections = { openBackup ->
                            if (active != null) {
                                active.collectionId?.let { id ->
                                    CollectionSwitcher(sync.memberships, id) { app.sync.choose(active, it) }
                                }
                                BackupRow(app.backupDays.read(active.space), openBackup)
                            }
                        },
                        backup = { back, importPlants ->
                            if (active == null) CollectionUnavailable(sync)
                            else RecordsPage(active) {
                                val name = sync.memberships.firstOrNull { it.id == active.collectionId }?.let { collectionName(it) }
                                BackupSettings(app, active, name, back, importPlants)
                            }
                        },
                    ) {
                        if (!sync.settingsReady) {
                            if (sync.failed) Text(stringResource(sync.failureMessage))
                            else Loading()
                        } else if (notifications != null) RecordsPage(active) {
                            val state = notifications.state.collectAsStateWithLifecycle().value
                            if (state != null) NotificationSettings(
                                state, allowed,
                                onTurnOn = notifications::turnOn,
                                onTurnOff = notifications::turnOff,
                                onTime = notifications::setTime,
                                onDays = notifications::setDays,
                                onWeekday = notifications::setWeekday,
                                onAllowedChanged = { allowed = notificationsAllowed(applicationContext) },
                            )
                        }
                    }
                }
                if (external.questionIn == view.space.id && ready && !saving) {
                    val shownLink = received
                    val forms = lost()
                    val count = forms.size + (if (noteTyped) 1 else 0) + (if (photosChosen) 1 else 0)
                    val here = count == 1 && (addPhotos && photosChosen || !addPhotos && noteTyped)
                    if (count == 0) {
                        // Only a model-only sheet may have been lost. An unanswered question is never permission to navigate.
                        if (!addPhotos || photoState?.waiting != null) LaunchedEffect(Unit) {
                            external = external.stay()
                            received = null
                        }
                    } else LeaveDialog(photos = forms.any { it.photos }, elsewhere = if (here) 0 else count, stay = {
                        external = external.stay()
                        received = null
                    }) {
                        val current = app.collectionView.value.space.id
                        if (current != view.space.id) {
                            external = external.stay()
                            received = null
                        } else if (received == shownLink) external = external.leave(current, shownLink, forms, savingNow(), ::uncover)
                    }
                }
            } }
        }
    }

    override fun onStart() {
        super.onStart()
        (application as StiklingApplication).sync.shown()
    }

    override fun onStop() {
        super.onStop()
        // Turning the phone doesn't count as leaving the app.
        if (!isChangingConfigurations) (application as StiklingApplication).sync.hidden()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receiveLink(intent)
        if (opensToday(intent)) openToday.intValue++
        if (opensPhotos(intent)) openPhotos.intValue++
    }

    override fun onDestroy() {
        compareSession?.let { (application as StiklingApplication).comparisonDrafts.detach(it, isFinishing) }
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        compareSession?.let { outState.putBundle("compareVisits", it.saved()) }
        outState.putString("received", received)
        outState.putBundle(KEY_ROUND, round?.save())
        outState.putInt(KEY_OPEN_TODAY, openToday.intValue)
        outState.putInt(KEY_OPEN_PHOTOS, openPhotos.intValue)
    }

    private fun opensPhotos(intent: Intent?) =
        intent?.getBooleanExtra(ShareActivity.EXTRA_OPEN_PHOTOS, false) == true

    private fun opensToday(intent: Intent?) =
        intent?.getBooleanExtra(ReminderNotification.EXTRA_OPEN_TODAY, false) == true

    private companion object {
        const val KEY_ROUND = "round"
        const val KEY_OPEN_TODAY = "openToday"
        const val KEY_OPEN_PHOTOS = "openPhotos"
    }
}

private enum class Tab(val label: Int, val icon: Int, val forms: FormPlace, val emptyTitle: Int? = null, val emptyText: Int? = null) {
    Today(R.string.today, R.drawable.ic_today, FormPlace.Today, R.string.today_title, R.string.today_text),
    Plants(R.string.plants, R.drawable.ic_plants, FormPlace.Plants, R.string.plants_title, R.string.plants_text),
    Propagate(R.string.propagate, R.drawable.ic_propagate, FormPlace.Propagate, R.string.propagate_title, R.string.propagate_text),
    More(R.string.more, R.drawable.ic_more, FormPlace.More),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StiklingApp(
    account: AccountSession,
    todayState: TodayUi,
    sync: SyncStatus,
    refresh: () -> Unit,
    collection: CollectionView,
    plants: @Composable (addPlant: Boolean, onAdded: () -> Unit) -> Unit,
    onStartRound: (RoundRequest) -> Unit,
    systemColours: Boolean,
    systemColoursAvailable: Boolean,
    onSystemColoursChanged: (Boolean) -> Unit,
    openToday: Int = 0,
    collections: @Composable (() -> Unit) -> Unit = {},
    backup: @Composable (() -> Unit, () -> Unit) -> Unit = { _, _ -> },
    onOnePlant: (() -> Unit)? = null,
    todayButtons: app.stikling.today.TodayButtonActions? = null,
    todayMoves: app.stikling.today.TodayMoveActions? = null,
    careActions: TodayCareActions? = null,
    awayState: TodayAwayState = TodayAwayState(),
    onImBack: ((ActiveRecords) -> Unit)? = null,
    comingBackState: TodayComingBackState = TodayComingBackState(),
    /** Done or "Again next year" on a note that came back. */
    onAnswerNote: ((ActiveRecords, ComingBackUi, Boolean) -> Unit)? = null,
    removal: RemoveFromPhone? = null,
    peopleSync: AppSync? = null,
    photos: @Composable () -> Unit = {},
    /** Opens the existing Add photos overlay from search or Today. */
    onAddPhotos: (() -> Unit)? = null,
    /** Gets what opens a plant or a propagation on top of Today. */
    missingPhotos: @Composable (open: (String) -> Unit) -> Unit = {},
    personalSettings: PersonalSettings? = null,
    /** Drops the filters and pages the list of plants was left with. */
    forgetPlants: () -> Unit = {},
    receivedLink: String? = null, onReceived: () -> Unit = {},
    unsaved: UnsavedForms = rememberUnsavedForms(),
    takeApproval: (String) -> List<String>? = { null },
    waitingPhotos: Int = 0,
    loadTourExample: (suspend (ActiveRecords) -> OpenedTour)? = null,
    removeTourExample: (suspend (ActiveRecords) -> Unit)? = null,
    collectionPending: Boolean = sync.active == null && !sync.localLoaded,
    notificationSettings: @Composable () -> Unit = {},
) {
    val comparison = (androidx.activity.compose.LocalActivity.current as? MainActivity)?.compareSession
    var current by rememberSaveable { mutableStateOf(Tab.Today) }
    // A month shortcut replaces the collection's Plants list only after the person agrees to leave.
    var goodMonth by rememberSaveable(collection.space.id) { mutableStateOf<GoodMonthKind?>(null) }
    // Set when Today asks for a new plant, so Plants opens its form once and then forgets it
    var addPlant by rememberSaveable { mutableStateOf(false) }
    var startPropagation by rememberSaveable { mutableStateOf(false) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    // A cold start can draw the tab before the saved collection is known. Keep its visit
    // above the loading screen, just as we keep the current tab and the search here.
    var lastPropagationOwner by rememberSaveable { mutableStateOf<String?>(null) }
    val propagationOwner = when {
        collectionPending -> lastPropagationOwner
        sync.active == null -> null
        else -> "${collection.space.owner.name}|${collection.space.id}|${sync.signedIn}"
    }
    val propagation = key(propagationOwner) { rememberPropagationVisit() }
    val switchedCollection = lastPropagationOwner != null && propagationOwner != lastPropagationOwner
    SideEffect {
        if (switchedCollection) {
            unsaved.forget(FormPlace.Propagate)
            startPropagation = false
        }
        lastPropagationOwner = propagationOwner
    }
    val tour = rememberTour(sync.active, sync.localLoaded, loadTourExample)
    val removeExample = rememberExampleRemoval(sync.active, removeTourExample) { tour.show(null) }
    val tabMore = rememberMoreStack()
    // Opening a page from the magnifier covers its results, not the tab and forms underneath it.
    // These are UI stacks only; closing search or changing person/collection drops the whole visit.
    val (searchMore, searchState) = key(searchOpen, collection.space.id, sync.active?.person?.id) {
        rememberMoreStack() to rememberSaveableStateHolder()
    }
    val pageFromSearch = searchOpen && searchMore.current != null
    val shownTab = if (pageFromSearch) Tab.More else current
    val more = if (pageFromSearch) searchMore else tabMore
    ReleaseClosedWeek(tabMore.weekVisit)
    ReleaseClosedWeek(searchMore.weekVisit, settled = !searchOpen || sync.localLoaded && sync.active?.space == collection.space)
    // Goes up each time the away page is opened, so it can tell a fresh opening from a turn of the phone
    var awayNavId by rememberSaveable { mutableIntStateOf(0) }
    // Pests and problems, over whichever tab it was opened from: "" for the list, else one of its pages.
    var problems by rememberSaveable { mutableStateOf<String?>(null) }
    var lastSpace by rememberSaveable { mutableStateOf<String?>(null) }
    var lastSignedIn by rememberSaveable { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(sync.localLoaded, collection.space.id, sync.signedIn, sync.active?.sheetOwner) {
        if (!sync.localLoaded) return@LaunchedEffect
        // This includes role changes and covered visits that cannot retire themselves on screen.
        comparison?.keepOwner(sync.active?.sheetOwner)
        if (lastSpace != null && (lastSpace != collection.space.id || lastSignedIn != sync.signedIn)) {
            tabMore.closeCollectionPages()
            problems = null
        }
        lastSpace = collection.space.id
        lastSignedIn = sync.signedIn
    }
    // The pages opened from Today, and the collection they are in
    var todayPages by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var todayPagesIn by rememberSaveable { mutableStateOf("") }
    val pagesOnToday = todayPages.takeIf { todayPagesIn == collection.space.id }.orEmpty()
    // The search covers those pages, and what was typed on one of them is still there when it closes
    val problemPages = rememberSaveableStateHolder()
    // A page that the search or a problem covers, so Back from those leads to it again
    val covered = rememberSaveableStateHolder()
    LaunchedEffect(problems == null) { if (problems == null) problemPages.removeState("problems") }
    val signIn = rememberSignIn(account)
    val signedOut = account.state.collectAsStateWithLifecycle().value as? AccountState.SignedOut
    UnsavedFormsDialog(unsaved)
    var seenToday by rememberSaveable { mutableIntStateOf(0) }
    // The list on screen was opened from a figure on Your collection, so Back leads there again
    var fromCollection by rememberSaveable { mutableStateOf(false) }
    var returnToToday by rememberSaveable { mutableStateOf(false) }
    fun openTabPage(page: MoreDestination) {
        fromCollection = false
        if (current != Tab.More) {
            returnToToday = current == Tab.Today && (page == MoreDestination.Sitter || page is WeekPage || page == YearDestination || page is SeasonYearDestination)
            covered.removeState(Tab.More.name)
        }
        if (page is MoreDestination.Away) awayNavId++
        tabMore.push(page)
        current = Tab.More
    }
    fun openSearchPage(page: MoreDestination) {
        if (page is MoreDestination.Away) awayNavId++
        searchMore.push(page)
    }
    fun openMore(page: MoreDestination) {
        if (pageFromSearch) openSearchPage(page) else openTabPage(page)
    }
    fun closeMore() {
        val page = more.current
        more.pop()
        if (pageFromSearch) {
            if (more.current == null) searchState.removeState(Tab.More.name)
            return
        }
        if (page is MoreDestination.Away && page.fromToday || returnToToday && more.current == null) {
            returnToToday = false
            current = Tab.Today
        }
    }
    fun startsOver(tab: Tab) = tab != current || searchOpen || problems != null
    fun dropsOnTab(tab: Tab, resume: Boolean = false, replacesPlants: Boolean = false,
        restartList: Boolean = false): (UnsavedForm, Boolean) -> Boolean =
        { form, drawn ->
            val restart = startsOver(tab) || restartList
            restart && drawn || when (form.place) {
                // Any tab closes these: the pages over the tabs, the ones on Today and what is open under More
                FormPlace.Search, FormPlace.Problems, FormPlace.Today, FormPlace.More, FormPlace.PhotoInbox -> true
                FormPlace.Propagate -> restart && !resume && (tab == Tab.Propagate ||
                    current == Tab.Propagate && form.id.startsWith("propagation-sheet|"))
                // Plants keeps its pages for each collection, until a new plant or the whole list takes their place
                FormPlace.Plants -> replacesPlants && form.space == collection.space.id
            }
        }
    fun selectTab(
        tab: Tab, newPlant: Boolean = false, newPropagation: Boolean = false, figure: Boolean = false,
        page: MoreDestination? = null, agreed: List<String>? = null, overSearch: Boolean = false,
        month: GoodMonthKind? = null, leaveImport: (() -> Unit)? = null, after: () -> Unit = {},
    ) {
        val importList = leaveImport != null
        val allPlants = (figure || importList || month != null) && tab == Tab.Plants
        // Picked in the menu, a tab starts over. One that is on screen keeps its page.
        // The person may visit other tabs before returning to a saved propagation sheet.
        val resume = tab == Tab.Propagate && !newPropagation && !importList &&
            unsaved.hasCoveredPropagation(collection.space.id)
        val startsOver = startsOver(tab) || importList
        val drops = dropsOnTab(tab, resume, newPlant || allPlants, restartList = importList)
        // A new visit can use the same Activity-scoped form model as a covered page. Keep the
        // old tab only if this visit doesn't replace a draft; otherwise use the normal guarded reset.
        val keepTab = overSearch && !unsaved.wouldDrop(drops)
        // External taps belong to the collection now on screen, also when a previous tab is only just being restored.
        unsaved.ask(agreed, { form, drawn -> (agreed == null || form.space == collection.space.id) && drops(form, drawn) }) {
            if (keepTab) {
                openSearchPage(checkNotNull(page))
                return@ask
            }
            // Clear what this navigation actually leaves or resets, not the current visible list
            // on a re-tap. A search overlay which keeps its tab returned above without closing it.
            if (current != tab) comparison?.clear(current.forms)
            if (!overSearch) comparison?.clear(FormPlace.Search)
            comparison?.clear(FormPlace.More)       // tabMore.clear() below
            comparison?.clear(FormPlace.Problems)   // problems = null
            comparison?.clear(FormPlace.Today)      // todayPages = emptyList()
            if (tab == Tab.Propagate && (startsOver && !resume || newPropagation)) comparison?.clear(FormPlace.Propagate)
            if (newPlant || allPlants) comparison?.clear(FormPlace.Plants)
            // The import finished; close the receipt on its real source stack before
            // starting a fresh list. Only do this once the ordinary navigation guard agrees.
            leaveImport?.invoke()
            if (startsOver && !resume) {
                covered.removeState(tab.name)
                if (tab == Tab.Propagate) propagation.startOver()
            }
            if (allPlants) {
                forgetPlants()
                goodMonth = month
            }
            if (newPlant) addPlant = true
            if (newPropagation) startPropagation = true
            searchOpen = overSearch
            returnToToday = false
            tabMore.clear()
            if (overSearch) openSearchPage(checkNotNull(page)) else page?.let(tabMore::push)
            fromCollection = figure
            problems = null
            todayPages = emptyList()
            current = tab
            after()
        }
    }
    // Travel through the ordinary tab guard: moving the tour must not discard a note or an open form.
    fun visitTour(stop: TourStop?) {
        if (stop == null) { tour.show(null); return }
        val data = stop == TourStop.Data
        selectTab(if (data) Tab.More else Tab.Today, page = if (data) MoreDestination.Backup else null) {
            todayPagesIn = collection.space.id
            todayPages = when (stop) {
                TourStop.Plant -> listOf("plant:${ColeusFamily.mother}")
                TourStop.Cutting -> listOf("propagation:${ColeusFamily.current}")
                TourStop.Watering -> listOf(app.stikling.watering.waterPage())
                else -> emptyList()
            }
            tour.show(stop)
        }
    }
    fun tourLink(link: TourLink) {
        val tab = when (link) {
            TourLink.Supplies, TourLink.Help -> Tab.More
            TourLink.Add -> Tab.Plants
            else -> Tab.Today
        }
        val page = when (link) { TourLink.Supplies -> MoreDestination.Supplies; TourLink.Help -> HelpPage; else -> null }
        selectTab(tab, newPlant = link == TourLink.Add, page = page) {
            tour.show(null)
            if (link == TourLink.Search) searchOpen = true
            if (link == TourLink.Import) { todayPagesIn = collection.space.id; todayPages = listOf("plant-import:") }
        }
    }
    val startTour = { tour.load?.invoke { visitTour(TourStop.Today) }; Unit }
    val marked = tour.stop?.takeIf { stop -> !searchOpen && problems == null && when (stop) {
        TourStop.Today -> current == Tab.Today && pagesOnToday.isEmpty()
        TourStop.Plant -> current == Tab.Today && pagesOnToday.lastOrNull() == "plant:${ColeusFamily.mother}"
        TourStop.Cutting -> current == Tab.Today && pagesOnToday.lastOrNull() == "propagation:${ColeusFamily.current}"
        TourStop.Watering -> current == Tab.Today && pagesOnToday.lastOrNull()?.startsWith("water:") == true
        TourStop.Data -> current == Tab.More && more.current == MoreDestination.Backup
        TourStop.Closing -> false
    } }
    fun dropsOnLink(form: UnsavedForm, drawn: Boolean) = form.space == collection.space.id && (drawn ||
        searchOpen && form.place == FormPlace.Search || problems != null && form.place == FormPlace.Problems ||
        current != Tab.More && form.place == FormPlace.More)
    fun closeSearch() = unsaved.ask({ form, _ -> searchOpen && form.place == FormPlace.Search }) {
        comparison?.clear(FormPlace.Search)
        searchOpen = false
    }
    val snapshot by rememberUpdatedState { unsaved.coveredTabs(collection.space.id, dropsOnTab(Tab.Today), ::dropsOnLink) }
    DisposableEffect(unsaved) {
        unsaved.beforeCover = { snapshot() }
        onDispose { unsaved.beforeCover = null }
    }
    LaunchedEffect(receivedLink, sync.active) {
        if (receivedLink != null && sync.active != null) {
            // The question does nothing during a save or while another one is open, and the link would be lost.
            while (unsaved.isSaving || unsaved.asked.isNotEmpty()) delay(200)
            val token = receivedToken(receivedLink)
            unsaved.ask(takeApproval("link:$receivedLink"), ::dropsOnLink) {
                searchOpen = false
                problems = null
                openTabPage(ReceivePage(token, receivedLink.takeIf { token == null }))
            }
            onReceived()
        }
    }
    LaunchedEffect(openToday) {
        // Coming back from a page that covered the tabs is not another tap
        val tapped = openToday > 0 && openToday != seenToday
        seenToday = openToday
        if (tapped) selectTab(Tab.Today, agreed = takeApproval("today:$openToday").orEmpty())
    }
    BackHandler(enabled = searchOpen || problems != null || current != Tab.Today) {
        when {
            pageFromSearch -> closeMore()
            searchOpen -> closeSearch()
            problems != null -> unsaved.ask({ form, _ -> form.place == FormPlace.Problems }) { problems = null }
            more.current != null -> closeMore()
            fromCollection -> selectTab(Tab.More, page = YourCollectionPage)
            current == Tab.Propagate -> selectTab(Tab.Today)
            else -> current = Tab.Today
        }
    }
    Scaffold(
        topBar = {
            Surface {
                // On a phone on its side the keyboard leaves room for little more than the field being typed in
                if (lowScreen() && WindowInsets.isImeVisible) Spacer(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars))
                else Row(
                    Modifier.fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.statusBars)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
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
                    Spacer(Modifier.weight(1f))
                    val colors = MaterialTheme.colorScheme
                    IconButton(
                        onClick = {
                            // Opening only covers a form, which comes back as it was. One that is saving stays, to hear how it went.
                            if (searchOpen) closeSearch() else if (!unsaved.isSaving) searchOpen = true
                        },
                        modifier = Modifier.size(48.dp)
                            .clip(CircleShape)
                            .background(if (searchOpen) colors.primaryContainer else colors.surface),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_search),
                            contentDescription = stringResource(if (searchOpen) R.string.search_close else R.string.search_open),
                            tint = if (searchOpen) colors.onPrimaryContainer else colors.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        bottomBar = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                tour.stop?.let { TourCard(it, tour.route, tour.imagesPending, ::visitTour, ::tourLink,
                    removeExample.takeIf { (todayState as? TodayUi.Ready)?.hasExample == true }) }
                BottomNavigation(current) { selectTab(it) }
            }
        },
    ) { insets ->
        Column(
            // A page that makes room for the keyboard then leaves out the bar at the bottom, which the keyboard covers
            modifier = Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            HorizontalDivider()
            // A plant's page can also be open from the search, which would otherwise stay on top
            // Open linked records over Today. Cases and problems use their own stack.
            fun openProblems(page: String) {
                if (page.startsWith("order:") || page.startsWith("plant:") || page.startsWith("propagation:") || page.startsWith("breeding:")) {
                    todayPagesIn = collection.space.id
                    todayPages = listOf(page)
                    return
                }
                // A tap in or under the search leads to the page it names, so what was open in the problems under it goes,
                // with what was typed there, also when it was that same page
                val replaces = searchOpen && problems != null
                unsaved.ask({ form, _ ->
                    searchOpen && form.place == FormPlace.Search || replaces && form.place == FormPlace.Problems
                }) {
                    if (replaces) problemPages.removeState("problems")
                    searchOpen = false
                    problems = page
                }
            }
            val report: (String) -> Unit = { plantId -> openProblems(ProblemPages.report(plantId)) }
            CompositionLocalProvider(
                app.stikling.watering.LocalWaterStart provides if (sync.active?.canLog == true) ({
                    todayPagesIn = collection.space.id
                    todayPages = listOf(app.stikling.watering.waterPage(fromToday = true))
                }) else null,
                app.stikling.watering.LocalWaterPlants provides { selectTab(Tab.Plants) },
                app.stikling.watering.LocalCardRound provides onStartRound.takeIf { sync.active?.canLog == true },
                LocalMapRound provides { request -> if (sync.active?.canLog == true) onStartRound(request) },
                LocalTourMark provides marked,
                LocalUnsavedForms provides unsaved,
                LocalLabelLists provides { plantsList, close ->
                    selectTab(if (plantsList) Tab.Plants else Tab.Propagate, leaveImport = close)
                },
                app.stikling.imports.LocalImportList provides { kind, leaveImport ->
                    selectTab(if (kind == app.stikling.core.imports.ImportKind.Plants) Tab.Plants else Tab.Propagate,
                        leaveImport = leaveImport)
                },
                app.stikling.identify.LocalIdentificationSignIn provides signIn,
                app.stikling.sharing.LocalPassOnSignIn provides signIn,
                // A local function reference can compare equal across collection switches.
                LocalOpenProblem provides { page -> openProblems(page) },
                app.stikling.today.LocalTodayButtons provides todayButtons,
                app.stikling.today.LocalTodayMoves provides todayMoves,
                app.stikling.plants.LocalInboxFromPlants provides onAddPhotos,
                LocalRowPhotos provides rowPhotos(sync.active?.space, collection.revision),
                LocalReportProblem provides report.takeIf { sync.active?.canEdit == true },
            ) { key(current, searchOpen) {
                val page = problems
                when {
                    searchOpen && sync.active?.space != collection.space ->
                        if (sync.active == null) CollectionUnavailable(sync) else Loading()
                    searchOpen && !pageFromSearch -> searchState.SaveableStateProvider("panel") {
                        CompositionLocalProvider(LocalFormPlace provides FormPlace.Search) {
                            SearchScreen(collection, checkNotNull(sync.active), onClose = ::closeSearch,
                                onPage = { selectTab(Tab.More, page = it, overSearch = true) }, onPhotos = onAddPhotos)
                        }
                    }
                    !pageFromSearch && page != null -> {
                        val active = sync.active
                        if (active == null) CollectionUnavailable(sync)
                        else problemPages.KeepPage("problems") {
                            // Only the menu itself is called More. Over What's new, Today or a plant it just goes back.
                            val overMenu = shownTab == Tab.More && more.current == null
                            CompositionLocalProvider(LocalFormPlace provides FormPlace.Problems,
                                LocalMenuLabel provides if (overMenu) R.string.more else R.string.back) {
                                key(active.space) { ProblemsRoute(page, active, collection) { problems = null } }
                            }
                        }
                    }
                    // Leave the saved Propagate visit in the holder until its profile can be drawn.
                    shownTab == Tab.Propagate && collectionPending -> CollectionUnavailable(sync)
                    else -> (if (pageFromSearch) searchState else covered).KeepPage(shownTab.name) {
                        CompositionLocalProvider(LocalFormPlace provides if (pageFromSearch) FormPlace.Search else current.forms) {
                        // Keep the menu while a page covers it. Entering More from another tab
                        // starts a fresh tab, including this holder and the menu's scroll position.
                        val menu = rememberSaveableStateHolder()
                        val reading = rememberReadingPages()
                        val settingsState = "settings|${collection.space.owner.name}|${collection.space.id}|${sync.active?.role?.name}"
                        when {
                            shownTab == Tab.Today && pagesOnToday.isNotEmpty() -> OpenPages(
                                LocalContext.current.applicationContext as StiklingApplication, collection, pagesOnToday, R.string.round_back_today_button,
                            ) { todayPages = it }
                            shownTab == Tab.Today -> menu.SaveableStateProvider("today") {
                                val photosLine = @Composable {
                                    missingPhotos {
                                        todayPagesIn = collection.space.id
                                        todayPages = listOf(it)
                                    }
                                }
                                val start = onStartRound.takeIf { sync.active?.canLog == true }
                                val one = onOnePlant.takeIf { sync.active?.canLog == true }
                                val placeAfterMove: (() -> Unit)? = if (sync.active?.canEdit == true) ({
                                    todayPagesIn = collection.space.id
                                    todayPages = listOf("place-after-move:")
                                }) else null
                                val openWeek: (() -> Unit)? = if (sync.active?.canLog == true) ({
                                    openMore(WeekPage(kotlin.uuid.Uuid.random().toString()))
                                }) else null
                                // Today's snapshot may still have the previous role while it refreshes.
                                val sortPhotos = onAddPhotos.takeIf { sync.active?.canLog == true }
                                val canEdit = sync.active?.canEdit != false
                                val awayActions = sync.active?.let { owner ->
                                    onImBack?.let { imBack ->
                                        object : TodayAwayActions {
                                            override val canEdit = owner.canEdit
                                            override val state = awayState
                                            override val sitter = { openMore(MoreDestination.Sitter) }
                                            override fun imBack() = imBack(owner)
                                            override fun change(stretchId: String?) = openMore(MoreDestination.Away(fromToday = true, editId = stretchId))
                                        }
                                    }
                                }
                                val comingBackActions = sync.active?.let { owner ->
                                    onAnswerNote?.let { answerNote ->
                                        object : TodayComingBackActions {
                                            override val state = comingBackState
                                            override fun answer(note: ComingBackUi, again: Boolean) = answerNote(owner, note, again)
                                            override fun open(page: String) {
                                                todayPagesIn = collection.space.id
                                                todayPages = listOf(page)
                                            }
                                        }
                                    }
                                }
                                val memories = app.stikling.today.rememberMemoryActions(sync.active, sync.settingsReady, collection.revision) { id ->
                                    todayPagesIn = collection.space.id
                                    todayPages = listOf("plant:$id")
                                }
                                val openYear: (Int?) -> Unit = { year -> openMore(year?.let(::SeasonYearDestination) ?: YearDestination) }
                                val easyDay = personalSettings?.let { settings ->
                                    EasyDay(settings.ui.troubles[PersonalSetting.EasyDay], settings.ui.savingEasyDay) { on ->
                                        settings.choose(PersonalSetting.EasyDay) { today -> setEasyDay(today.takeIf { on }) }
                                    }
                                }
                                val openStocktake: (() -> Unit)? = if (sync.active?.canEdit == true) ({
                                    todayPagesIn = collection.space.id
                                    todayPages = listOf("stocktake")
                                }) else null
                                val addNewPlant: (() -> Unit)? = if (sync.active?.canEdit == true) ({ selectTab(Tab.Plants, newPlant = true) }) else null
                                val firstLink: ((FirstCollectionLink) -> Unit)? = sync.active
                                    ?.takeIf { it.canEdit && it.space == collection.space }?.let {
                                        { link -> when (link) {
                                            FirstCollectionLink.Photos -> selectTab(Tab.Today) {
                                                todayPagesIn = collection.space.id
                                                todayPages = listOf(newPhotosPlantPage())
                                            }
                                            FirstCollectionLink.Import -> selectTab(Tab.Today) {
                                                todayPagesIn = collection.space.id
                                                todayPages = listOf("plant-import:")
                                            }
                                            else -> selectTab(Tab.More, page = if (link == FirstCollectionLink.QuickAdd) QuickAddPage else HelpPage) {
                                                returnToToday = true
                                            }
                                        } }
                                    }
                                val startNew: (() -> Unit)? = if (sync.active?.canEdit == true) ({ selectTab(Tab.Propagate, newPropagation = true) }) else null
                                if (sync.signedIn) {
                                    PullToRefreshBox(isRefreshing = sync.running, onRefresh = refresh) {
                                        if (sync.active == null) CollectionUnavailable(sync)
                                        else TodayScreen(todayState, start, onOnePlant = one, onAddPlant = addNewPlant, onStartPropagation = startNew,
                                            onFirstLink = firstLink, removeExample = removeExample, tourStart = { StartTour(tour, startTour) },
                                            canEdit = canEdit, careActions = careActions, awayActions = awayActions, tooOld = sync.tooOld,
                                            missingPhotos = photosLine, easyDay = easyDay, collection = sync.active?.space?.id,
                                            comingBack = comingBackActions, onStocktake = openStocktake,
                                            onPlaceAfterMove = placeAfterMove, onWeek = openWeek, onYear = openYear, memoryActions = memories,
                                            onGoodMonth = { selectTab(Tab.Plants, month = it) },
                                            onAddPhotos = sortPhotos, waitingPhotos = waitingPhotos)
                                    }
                                } else TodayScreen(todayState, start, onOnePlant = one, onAddPlant = addNewPlant, onStartPropagation = startNew,
                                    onFirstLink = firstLink, removeExample = removeExample, tourStart = { StartTour(tour, startTour) },
                                    canEdit = canEdit, onBackup = {
                                    openMore(MoreDestination.Settings)
                                    openMore(MoreDestination.Backup)
                                }, signInEnded = signIn.takeIf { signedOut?.ended == true }, signIn = signIn,
                                    careActions = careActions, awayActions = awayActions, missingPhotos = photosLine, easyDay = easyDay,
                                    collection = sync.active?.space?.id, comingBack = comingBackActions, onStocktake = openStocktake,
                                    onPlaceAfterMove = placeAfterMove, onWeek = openWeek, onYear = openYear, memoryActions = memories,
                                    onGoodMonth = { selectTab(Tab.Plants, month = it) },
                                    onAddPhotos = sortPhotos, waitingPhotos = waitingPhotos)
                            }
                            sync.active == null && (shownTab != Tab.More || more.current is MoreDestination.CollectionPage) ->
                                CollectionUnavailable(sync)
                            shownTab == Tab.Plants -> CompositionLocalProvider(InitialGoodMonth provides goodMonth) {
                                plants(addPlant) { addPlant = false }
                                if (goodMonth != null) LaunchedEffect(goodMonth) { goodMonth = null }
                            }
                            shownTab == Tab.Propagate -> PropagationRoute(
                                collection, tabVisit = propagation, startNew = startPropagation && !switchedCollection,
                                onStarted = { startPropagation = false },
                            ) { add, openImport ->
                                EmptyPage(Tab.Propagate, add, openImport)
                            }
                            shownTab != Tab.More -> EmptyPage(shownTab)
                            else -> when (val destination = more.current) {
                                null -> menu.SaveableStateProvider("menu") {
                                    // Settings keeps its place under a page opened from it, and starts over from the menu.
                                    LaunchedEffect(settingsState) { menu.removeState(settingsState) }
                                    reading.Close()
                                    MorePage(
                                        account, signIn, sync, refresh,
                                        onOpen = ::openMore,
                                        onePlant = onOnePlant,
                                        goRound = { onStartRound(RoundRequest.Due) },
                                        removal = removal,
                                        photos = photos,
                                        pests = {
                                            val app = LocalContext.current.applicationContext as StiklingApplication
                                            PestsRow(collection.takeIf { it.space == sync.active?.space }, app.records::open) { problems = "" }
                                        },
                                    )
                                }
                                MoreDestination.People -> app.stikling.account.PeoplePage(account, signIn, sync, peopleSync, refresh, ::closeMore)
                                MoreDestination.Migration -> MigrationGuide(::closeMore)
                                MoreDestination.Report -> ReportProblemPage(::closeMore)
                                MoreDestination.Backup -> backup(::closeMore) { openMore(BackupImportPlantsPage) }
                                MoreDestination.Settings -> menu.SaveableStateProvider(settingsState) {
                                    val counts = rememberSettingsCounts(collection, sync.active)
                                    AppearanceSettings(
                                        systemColours,
                                        systemColoursAvailable,
                                        onSystemColoursChanged,
                                        onBack = ::closeMore,
                                        collections = {
                                            collections { more.push(MoreDestination.Backup) }
                                            if (sync.active?.canEdit == true) {
                                                SettingsHeading(R.string.tidy_screen_your_data)
                                                SettingsDataLinks(counts, ::openMore)
                                                HelpRow(R.string.tidy_up_title, { openMore(MoreDestination.Tidy) }, R.string.tidy_screen_settings_detail)
                                                SettingsCountRow(R.string.recently_removed_removed_title, stringResource(R.string.settings_count_removed_detail, TidyUpRules.removedWindowDays)) { openMore(RecentlyRemovedPage) }
                                                CollectionNumberSetting(sync.active)
                                            }
                                        },
                                        personal = personalSettings,
                                        todayLinks = { if (sync.active?.canEdit == true) SettingsTodayLinks(counts, ::openMore) },
                                        plantLinks = { if (sync.active?.canEdit == true) SettingsCountRow(R.string.plant_form_fields, countDetail(counts.fields, SettingCountLabel.Field)) { openMore(OwnFieldsDestination) } },
                                        about = {
                                            StartTour(tour, startTour, settings = true)
                                            SettingsAboutLinks(::openMore)
                                        },
                                        notifications = notificationSettings,
                                        calendar = { app.stikling.calendar.CalendarSettings(sync, refresh) },
                                    )
                                }
                                is MoreDestination.ReadingPage -> reading.Show(more, destination, ReadingContext(more.previous, ::closeMore, ::openMore,
                                    rootBackLabel = when {
                                        pageFromSearch -> R.string.search_back
                                        returnToToday && destination == HelpPage -> R.string.today
                                        else -> R.string.more
                                    }) { entry ->
                                    if (!entry.canOpen(sync.active)) null
                                    else entry.page?.let { page -> { openMore(page()) } }
                                        ?: {
                                            if (pageFromSearch) openMore(SearchReadingPestsPage) else problems = ""
                                        }.takeIf { entry.title == R.string.problems_pests_title }
                                })
                                is MoreDestination.CollectionPage -> {
                                    // Keep drafts across role changes. The keys must also match after a process restart.
                                    val route = remember(destination) { Json.encodeToString(MoreDestination.serializer(), destination) }
                                    val menuLabel = when {
                                        more.previous == MoreDestination.Settings -> R.string.settings
                                        more.previous is MoreDestination.ReadingPage -> R.string.back
                                        pageFromSearch && more.previous == null -> R.string.search_back
                                        !pageFromSearch && returnToToday && more.previous == null && destination == QuickAddPage -> R.string.today
                                        else -> R.string.more
                                    }
                                    CompositionLocalProvider(LocalMenuLabel provides menuLabel) {
                                        key(collection.space.owner.name, collection.space.id, route) {
                                            destination.Content(MorePageContext(
                                                collection, checkNotNull(sync.active), ::closeMore, ::openMore, more.previous, awayNavId,
                                                addPlant = { selectTab(Tab.Plants, newPlant = true) },
                                                addBatch = { selectTab(Tab.Propagate, newPropagation = true) },
                                                rootFromToday = !pageFromSearch && returnToToday && more.previous == null,
                                                showPlants = { selectTab(Tab.Plants, figure = true) },
                                                showPropagations = { selectTab(Tab.Propagate, figure = true) },
                                            ))
                                        }
                                    }
                                }
                            }
                        }
                    } }
                }
            } }
        }
    }
}

/** A covered week is still open. Only release its receipts when it has actually left its own stack. */
@Composable
private fun ReleaseClosedWeek(visit: String?, settled: Boolean = true) {
    val context = LocalContext.current.applicationContext
    var last by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(visit, settled) {
        if (!settled) return@LaunchedEffect
        last?.takeIf { it != visit }?.let { app.stikling.week.WeekModel.leave(context, it) }
        last = visit
    }
}

@Composable
internal fun CollectionUnavailable(sync: SyncStatus) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (sync.phoneCopy != null && !sync.phoneCopy.keptApart) {
            app.stikling.account.PhoneCopyCard(sync)
            return@Column
        }
        Announced {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                when {
                    sync.failed -> Text(stringResource(sync.failureMessage))
                    sync.phoneCopyNeedsMembership -> Text(stringResource(R.string.sync_no_collection))
                    sync.running || !sync.localLoaded || sync.lastSuccess == null -> Loading()
                    else -> Text(stringResource(R.string.sync_no_collection))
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
                    // A tab is narrow, so a long word shrinks to fit instead of being broken in two.
                    label = {
                        BasicText(
                            stringResource(tab.label),
                            style = MaterialTheme.typography.labelMedium.copy(
                                color = LocalContentColor.current,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                textAlign = TextAlign.Center,
                            ),
                            maxLines = 1,
                            softWrap = false,
                            autoSize = TextAutoSize.StepBased(minFontSize = 5.sp, maxFontSize = 12.sp, stepSize = 0.5.sp),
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
internal fun EmptyPropagationList(start: (() -> Unit)?, openImport: (() -> Unit)?) =
    EmptyPage(Tab.Propagate, start, openImport)

@Composable
private fun EmptyPage(tab: Tab, start: (() -> Unit)? = null, openImport: (() -> Unit)? = null) {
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
        FirstRunCard(stringResource(title), stringResource(text), drawing = {
            when (tab) {
                Tab.Today, Tab.Plants -> PlantDrawing()
                Tab.Propagate -> CuttingDrawing()
                Tab.More -> Unit
            }
        }, actions = if (start == null) null else ({
            Button(start, Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = ControlShape) { Text(stringResource(R.string.batch_form_start)) }
            if (openImport != null) ImportLink(openImport)
        }))
    }
}
