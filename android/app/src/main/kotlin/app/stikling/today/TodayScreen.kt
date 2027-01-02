package app.stikling.today

import app.stikling.core.today.GoodMonthKind
import app.stikling.core.tour.TourStop
import app.stikling.tour.tourMark
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.stikling.Announced
import app.stikling.BricolageFamily
import app.stikling.BricolageNarrow
import app.stikling.plantform.FoldRow
import app.stikling.FirstRunCard
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.TooOldCard
import app.stikling.account.SignIn
import app.stikling.account.SignInEndedCard
import app.stikling.account.SignInStatus
import app.stikling.careintervals.TodayCareActions
import app.stikling.careintervals.CareAnnouncer
import app.stikling.careintervals.careErrorBanner
import app.stikling.careintervals.careIntervalCard
import app.stikling.largeText
import app.stikling.plants.ControlShape
import app.stikling.problems.LocalOpenProblem
import app.stikling.rememberKeptListState
import app.stikling.rooms.Message
import app.stikling.round.RoundRequest
import app.stikling.settings.SettingNotSaved
import app.stikling.settings.SettingTrouble
import app.stikling.takesFocus

/** Rows separate by 10dp and sections by 28dp, as on the web (0.6rem and 1.75rem). */
private val RowGap = 10.dp
private val SectionGap = 28.dp
private val PageWidth = 600.dp

/** The sections that stand after the plants to bring in, where the web puts it. */
private val AFTER_BRING_IN = setOf("putOut", "winterLight", "goodMonths", "outerPot", "water", "care")

/** The Label style: small, upper case, muted. Section headings never compete with their rows. */
@Composable
private fun labelStyle() = TextStyle(
    fontSize = 13.5.sp,
    lineHeight = 18.sp,
    fontWeight = FontWeight.SemiBold,
    letterSpacing = 0.03.em,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
private fun metaStyle() = MaterialTheme.typography.bodySmall.copy(
    fontSize = 13.sp,
    lineHeight = 18.sp,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

/** The Today tab. It only lays out what [TodayUi] already worked out. */
@Composable
internal fun TodayScreen(
    state: TodayUi,
    onStartRound: ((RoundRequest) -> Unit)?,
    modifier: Modifier = Modifier,
    onOnePlant: (() -> Unit)? = null,
    onBackup: () -> Unit = {},
    /** Set when the sign-in ended by itself. The card takes the place of the first-run card. */
    signInEnded: SignIn? = null,
    careActions: TodayCareActions? = null,
    awayActions: TodayAwayActions? = null,
    /** This version is too old to sync. The sign-in notice goes before it. */
    tooOld: Boolean = false,
    /** Adds the first plant. Null when there is nothing to add it to. */
    onAddPlant: (() -> Unit)? = null,
    onStartPropagation: (() -> Unit)? = null,
    /** Signed out: the card offers sign-in under the add button. */
    signIn: SignIn? = null,
    /** When false, the empty collection is stated as plain text, with no card and no buttons. */
    canEdit: Boolean = true,
    /** Says that photos didn't come along. It also shows when there is nothing else here. */
    missingPhotos: @Composable () -> Unit = {},
    /** Null while the person's settings can't be changed. */
    easyDay: EasyDay? = null,
    /** The collection [state] was read from, or null while that isn't known. */
    collection: String? = null,
    comingBack: TodayComingBackActions? = null,
    onStocktake: (() -> Unit)? = null,
    onPlaceAfterMove: (() -> Unit)? = null,
    onWeek: (() -> Unit)? = null,
    onYear: ((Int?) -> Unit)? = null,
    memoryActions: MemoryActions? = null,
    onGoodMonth: ((GoodMonthKind) -> Unit)? = null,
    /** Opens Add photos, where the photos the line counts are sorted. */
    onAddPhotos: (() -> Unit)? = null,
    waitingPhotos: Int = 0,
    onFirstLink: ((FirstCollectionLink) -> Unit)? = null,
    removeExample: (() -> Unit)? = null,
    tourStart: @Composable () -> Unit = {},
) {
    // Kept across reloads, so a sync or a return to the app doesn't fold a list someone opened.
    val expanded = androidx.compose.runtime.saveable.rememberSaveable(collection, saver = expandedTodaySaver) { mutableStateMapOf<String, Boolean>() }
    // Read here, in composition, so the bring-in section stays for as long as the moves have something to say
    val moves = LocalTodayMoves.current
    val keepBringIn = moves?.owner?.canEdit == true && moves.state.keepsBringIn
    val bringInHeading = stringResource(R.string.today_bring_in)
    TodayButtonFrame(state, modifier) { state ->
        careActions?.let { CareAnnouncer(it) }
        if (easyDay != null) EasyDayAnnouncer(state as? TodayUi.Ready)
        // A kept place is only asked for under the right collection, or it would be dropped
        val list = if (collection == null) rememberLazyListState()
            else rememberKeptListState(collection, ready = state is TodayUi.Ready)
        LazyColumn(
            Modifier.widthIn(max = PageWidth).fillMaxWidth().tourMark(TourStop.Today),
            state = list,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 32.dp),
        ) {
            when (state) {
                TodayUi.Loading -> item(key = "heading") { Heading(date = null) }
                is TodayUi.FirstRun -> {
                    item(key = "heading") { Heading(state.date) }
                    // Going away is offered on a loaded, empty collection too, as the web's heading link is
                    if (!state.away && canEdit && awayActions?.canEdit == true) item(key = "planning") {
                        TextButton(onClick = { awayActions.change(null) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.away_title))
                        }
                    }
                    notice(signInEnded, tooOld, missingPhotos)
                    if (signInEnded == null) item(key = "first-run") {
                        if (canEdit) {
                            FirstRunCard(
                                stringResource(R.string.today_title),
                                stringResource(R.string.today_text),
                                Modifier.padding(top = 16.dp),
                                actions = {
                                    if (signIn != null) {
                                        Text(
                                            stringResource(R.string.today_account),
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            textAlign = TextAlign.Center,
                                        )
                                        SignInStatus(signIn.busy, signIn.failed)
                                    }
                                    if (onAddPlant != null) {
                                        Button(
                                            onClick = onAddPlant,
                                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                            shape = ControlShape,
                                        ) { Text(stringResource(R.string.plant_form_add)) }
                                    }
                                    if (onStartPropagation != null) OutlineButton(
                                        onClick = onStartPropagation,
                                        modifier = Modifier.fillMaxWidth(),
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    ) { Text(stringResource(R.string.batch_form_start)) }
                                    tourStart()
                                    onFirstLink?.let { FirstCollectionLinks(it) }
                                    if (signIn != null) {
                                        OutlineButton(
                                            onClick = signIn.start,
                                            modifier = Modifier.fillMaxWidth(),
                                            enabled = !signIn.busy,
                                            // The usual green is a little too faint for text on the card's light green
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        ) { Text(stringResource(R.string.sign_in)) }
                                    }
                                },
                            )
                        } else {
                            Text(
                                stringResource(R.string.today_empty),
                                Modifier.padding(top = 16.dp),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }
                }
                is TodayUi.Failed -> {
                    item(key = "heading") { Heading(state.date) }
                    notice(signInEnded, tooOld, missingPhotos)
                    item(key = "failed") {
                        Text(
                            stringResource(R.string.today_failed),
                            Modifier.padding(top = 16.dp),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                is TodayUi.Ready -> ready(
                    state, onStartRound, onOnePlant, expanded, onBackup, signInEnded, tooOld, careActions, awayActions,
                    missingPhotos, easyDay, comingBack, canEdit, onStocktake, onPlaceAfterMove, onWeek, onYear, memoryActions,
                    removeExample = removeExample, onGoodMonth = onGoodMonth, onAddPhotos = onAddPhotos, waitingPhotos = waitingPhotos,
                    keepBringIn = keepBringIn, bringInHeading = bringInHeading,
                )
            }
        }
    }
}

private fun LazyListScope.notice(signInEnded: SignIn?, tooOld: Boolean, missingPhotos: @Composable () -> Unit) {
    val space = Modifier.padding(top = 16.dp, bottom = 16.dp)
    if (signInEnded != null) item(key = "sign-in-ended") { SignInEndedCard(signInEnded, space) }
    else if (tooOld) item(key = "too-old") { TooOldCard(space) }
    item(key = "missing-photos") { missingPhotos() }
}

private fun LazyListScope.ready(
    state: TodayUi.Ready,
    onStartRound: ((RoundRequest) -> Unit)?,
    onOnePlant: (() -> Unit)?,
    expanded: MutableMap<String, Boolean>,
    onBackup: () -> Unit,
    signInEnded: SignIn?,
    tooOld: Boolean,
    careActions: TodayCareActions?,
    awayActions: TodayAwayActions?,
    missingPhotos: @Composable () -> Unit,
    easyDay: EasyDay?,
    comingBack: TodayComingBackActions?,
    canEdit: Boolean, onStocktake: (() -> Unit)?,
    onPlaceAfterMove: (() -> Unit)?,
    onWeek: (() -> Unit)?,
    onYear: ((Int?) -> Unit)?, memoryActions: MemoryActions?,
    onGoodMonth: ((GoodMonthKind) -> Unit)?,
    onAddPhotos: (() -> Unit)?,
    waitingPhotos: Int,
    removeExample: (() -> Unit)?,
    keepBringIn: Boolean,
    bringInHeading: String,
) {
    item(key = "heading") { Heading(state.date) }
    notice(signInEnded, tooOld, missingPhotos)
    if (state.away == null) {
        item(key = "planning") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.showWeek && onWeek != null) {
                    TextButton(onClick = onWeek, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.week_flowering_week_title))
                    }
                }
                if (canEdit && awayActions?.canEdit == true) {
                    TextButton(onClick = { awayActions.change(null) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.away_title))
                    }
                }
            }
        }
    }
    item(key = "counts") {
        Text(state.counts, Modifier.padding(top = 4.dp, bottom = 20.dp), style = metaStyle())
    }
    state.example?.takeIf { canEdit }?.let { line ->
        item(key = "coleus-example") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(line, style = MaterialTheme.typography.bodyMedium)
                if (removeExample != null) TextButton(onClick = removeExample) { Text(stringResource(R.string.tour_remove)) }
            }
        }
    }
    state.unreadable?.let { line ->
        item(key = "unreadable") { Text(line, Modifier.padding(bottom = 20.dp), style = metaStyle()) }
    }
    val easier = easyDay?.takeIf { state.away == null && state.easyEnd == null }
    val one = onOnePlant?.takeIf { state.onePlant }
    if (easier != null || one != null) item(key = "one-plant") { LowDay(easier, one) }
    state.backup?.let { message ->
        item(key = "backup") {
            Column(
                Modifier.fillMaxWidth().padding(bottom = 16.dp).clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .clickable(role = Role.Button, onClick = onBackup).padding(12.dp),
            ) {
                Text(message, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text(stringResource(R.string.backup_make), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
    if (state.showWaitingPhotos && waitingPhotos > 0 && onAddPhotos != null) {
        item(key = "waiting-photos") {
            val line = pluralStringResource(R.plurals.today_waiting_photos, waitingPhotos, waitingPhotos)
            val sort = stringResource(R.string.today_sort)
            Column(
                Modifier.fillMaxWidth().padding(bottom = 16.dp).clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer).padding(12.dp),
            ) {
                Text(line, color = MaterialTheme.colorScheme.onPrimaryContainer)
                OutlineButton(
                    onClick = onAddPhotos,
                    modifier = Modifier.padding(top = 8.dp).semantics { contentDescription = "$sort, $line" },
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                ) { Text(sort) }
            }
        }
    }
    state.upcoming?.let { message ->
        item(key = "upcoming") {
            Column {
                Reminder(message)
                if (canEdit && awayActions?.canEdit == true) awayActions.sitter?.let { SitterButton(it) }
            }
        }
    }
    state.away?.let { away -> item(key = "away") { AwayBlock(away, awayActions) } }
    state.back?.let { back -> item(key = "back") { BackPanel(back, onStartRound) } }
    var bringInShown = false
    for (section in state.todo) {
        // Where the list's rows are gone, the section stays in its place, before what comes after it
        if (!bringInShown && section.key in AFTER_BRING_IN) {
            bringInLeftover(state, keepBringIn, bringInHeading, expanded, onStartRound, careActions)
            bringInShown = true
        }
        // A role can change before the board is rebuilt.
        if (section.key != "stocktake" || canEdit) {
            section(section, onStartRound, expanded, careActions,
                photos = if (section.key == "photoRound") state.buttons?.photos.orEmpty() else emptyList(),
                onGoodMonth = onGoodMonth, onStocktake = onStocktake.takeIf { section.key == "stocktake" && canEdit })
        }
    }
    if (!bringInShown) bringInLeftover(state, keepBringIn, bringInHeading, expanded, onStartRound, careActions)
    state.worthALook?.let {
        val placement: (@Composable () -> Unit)? = if (state.stillToPlace > 0 && onPlaceAfterMove != null)
            ({ app.stikling.rooms.WaitingRoomButton(state.stillToPlace, onPlaceAfterMove) }) else null
        section(it, onStartRound, expanded, careActions, firstRow = placement)
    }
    // An easy day has no such section, also not for what was said about an answer before it was chosen
    if (state.easyEnd == null && state.showLookBack) {
        lately(state.lately)
        photoMemories(state.lookBack, memoryActions)
        comingBack(state.comingBack, comingBack)
        yearPromotion(state.lookBack?.year, memoryActions, onYear)
    }
    state.easyEnd?.let { line ->
        item(key = "easy-end") {
            Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(line, style = metaStyle(), textAlign = TextAlign.Center)
                if (easyDay != null) {
                    OutlineButton(stringResource(R.string.synced_settings_today_show_everything), { easyDay.set(false) },
                        Modifier.padding(top = 8.dp), enabled = !easyDay.saving)
                    SettingNotSaved(easyDay.trouble)
                }
            }
        }
    }
}

/**
 * The plants to bring in section stays while its list has something to say after the refresh has taken the
 * rows off: moves that can still be undone, plants waiting for the quarantine question, or a line about what
 * happened. So does the web's BringIn component. It is left out where the list has no place, as on an away
 * day and on an easy day. The day back does have the list. [keep] is whether the person's moves hold something to say.
 */
private fun LazyListScope.bringInLeftover(
    state: TodayUi.Ready, keep: Boolean, heading: String, expanded: MutableMap<String, Boolean>,
    onStartRound: ((RoundRequest) -> Unit)?, careActions: TodayCareActions?,
) {
    if (!keep || state.todo.any { it.key == "bringIn" }) return
    if (state.away != null || state.easyEnd != null) return
    section(SectionUi("bringIn", heading), onStartRound, expanded, careActions)
}

/** What was written down in the last 30 days. The empty text stands when there is nothing, as on the web. */
private fun LazyListScope.lately(entries: List<LatelyUi>) {
    item(key = "lately:head") {
        Column(Modifier.padding(bottom = 8.dp)) {
            Text(
                stringResource(R.string.today_lately).uppercase(),
                Modifier.semantics { heading() },
                style = labelStyle(),
            )
        }
    }
    if (entries.isEmpty()) {
        item(key = "lately:empty") {
            Text(
                stringResource(R.string.today_lately_empty),
                Modifier.padding(bottom = SectionGap),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    items(entries, key = { "lately:${it.id}" }, contentType = { "lately" }) { entry ->
        LatelyRow(entry, Modifier.padding(bottom = RowGap))
    }
    item(key = "lately:gap") { Spacer(Modifier.height(SectionGap - RowGap)) }
}

/** One Lately row: the name, what happened and the day. A tap opens the plant or propagation. */
@Composable
private fun LatelyRow(entry: LatelyUi, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    val openProblem = LocalOpenProblem.current
    val tap: (() -> Unit)? = openProblem?.let { open -> { open(entry.page) } }
    Column(
        modifier.fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.outlineVariant, shape)
            .then(if (tap != null) Modifier.clickable(role = Role.Button, onClick = tap) else Modifier)
            .padding(11.dp)
            .clearAndSetSemantics {
                contentDescription = entry.description
                if (tap != null) onClick { tap(); true }
            },
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            entry.name,
            style = if (entry.italicName) {
                // Bricolage has no italic, so a botanical name is set in the system font.
                MaterialTheme.typography.bodyLarge.copy(
                    fontWeight = FontWeight.SemiBold, fontStyle = FontStyle.Italic, fontSize = 16.sp,
                )
            } else {
                MaterialTheme.typography.titleMedium
            },
            color = colors.onSurface,
        )
        Text(entry.summary, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
        Text(entry.day, style = metaStyle())
    }
}

/** The notes whose day has come round again. A note deleted elsewhere leaves, and the line says why. */
private fun LazyListScope.comingBack(notes: List<ComingBackUi>, actions: TodayComingBackActions?) {
    val gone = actions?.state?.gone == true
    if (notes.isEmpty() && !gone) return
    item(key = "coming-back:head") {
        Column(Modifier.padding(bottom = 8.dp)) {
            Text(
                stringResource(R.string.today_coming_back).uppercase(),
                Modifier.semantics { heading() },
                style = labelStyle(),
            )
            if (gone) Message(stringResource(R.string.plant_page_problem_gone), error = true)
        }
    }
    items(notes, key = { "coming-back:${it.id}" }, contentType = { "coming-back" }) { note ->
        ComingBackCard(note, actions, first = note == notes.first(), Modifier.padding(bottom = RowGap))
    }
    item(key = "coming-back:gap") { Spacer(Modifier.height(SectionGap - RowGap)) }
}

private fun spokenNote(text: String): String {
    val flat = text.replace(Regex("\\s+"), " ").trim()
    if (flat.length <= 60) return flat
    val cut = if (flat[60].isLowSurrogate() && flat[59].isHighSurrogate()) 59 else 60
    return flat.take(cut) + "…"
}

/** One note: whose it is, which opens that page, what was written and when, and the two answers. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ComingBackCard(
    note: ComingBackUi, actions: TodayComingBackActions?, first: Boolean, modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier.fillMaxWidth().clip(shape).background(colors.surface)
            .border(1.dp, colors.outlineVariant, shape).padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Box(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .then(
                    if (actions == null) Modifier
                    else Modifier.clickable(role = Role.Button) { actions.open(note.page) },
                ),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                note.name,
                style = if (note.italicName) {
                    MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = FontWeight.SemiBold, fontStyle = FontStyle.Italic, fontSize = 16.sp,
                    )
                } else {
                    MaterialTheme.typography.titleMedium
                },
                color = colors.primary,
            )
        }
        Column(
            Modifier.fillMaxWidth().then(if (first) Modifier.takesFocus(actions?.state?.answered == true) else Modifier)
                .semantics(mergeDescendants = true) {},
        ) {
            Text(note.note, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
            Text(note.written, Modifier.padding(top = 4.dp, bottom = 6.dp), style = metaStyle())
        }
        if (note.canChange && actions != null) {
            val spoken = spokenNote(note.note)
            val about = listOfNotNull(note.name, spoken.takeIf { it.isNotEmpty() }, note.written).joinToString(", ")
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val idle = actions.state.busy == null
                val done = stringResource(R.string.today_coming_back_done)
                val again = stringResource(R.string.today_coming_back_again)
                // Several notes have the same two buttons, so a screen reader also hears which note it is
                OutlineButton(done, { actions.answer(note, again = false) },
                    Modifier.semantics { contentDescription = "$done, $about" }, idle)
                OutlineButton(again, { actions.answer(note, again = true) },
                    Modifier.semantics { contentDescription = "$again, $about" }, idle)
            }
            if (actions.state.failed == note.id) {
                Message(stringResource(R.string.plant_page_problem_failed_tap), error = true)
            }
        }
    }
}

/** Turns an easy day on or off. [trouble] is set when that couldn't be saved. */
@Immutable
internal class EasyDay(val trouble: SettingTrouble?, val saving: Boolean, val set: (Boolean) -> Unit)

/** Two quiet ways out for a day with little energy: a shorter list, or one plant to look at and no list. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LowDay(easyDay: EasyDay?, onOnePlant: (() -> Unit)?) {
    Column(Modifier.padding(bottom = 16.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (easyDay != null) {
                WayOut(R.string.synced_settings_today_easy_day, R.string.synced_settings_today_easy_day_hint,
                    enabled = !easyDay.saving) { easyDay.set(true) }
            }
            if (onOnePlant != null) WayOut(R.string.round_one, R.string.one_plant_hint, onClick = onOnePlant)
        }
        if (easyDay != null) SettingNotSaved(easyDay.trouble)
    }
}

@Composable
private fun WayOut(label: Int, hint: Int, enabled: Boolean = true, onClick: () -> Unit) {
    Column {
        TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(label)) }
        Text(stringResource(hint), style = metaStyle())
    }
}

/** Says that the list got shorter or longer, since the button that did it is gone from the screen. */
@Composable
private fun EasyDayAnnouncer(state: TodayUi.Ready?) {
    val everything = stringResource(R.string.today_easy_over)
    var before by remember { mutableStateOf<Boolean?>(null) }
    var said by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state) {
        if (state == null || state.away != null) return@LaunchedEffect
        val easy = state.easyEnd != null
        if (before != null && before != easy) said = state.easyEnd ?: everything
        before = easy
    }
    Announced { said?.let { text -> Box(Modifier.size(1.dp).semantics { contentDescription = text }) } }
}

@Composable
private fun SitterButton(open: () -> Unit) {
    TextButton(onClick = open, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(R.string.sitter_sheet_away_sitter_sheet))
    }
}

@Composable
private fun Reminder(message: String) {
    Text(
        message,
        Modifier.fillMaxWidth().padding(bottom = 16.dp)
            .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp)).padding(12.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Heading(date: String?) {
    // The date drops to a line of its own when it doesn't fit beside the title.
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.Bottom,
    ) {
        Text(
            stringResource(R.string.today),
            Modifier.padding(end = 12.dp).semantics { heading() },
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onBackground,
        )
        if (date != null) {
            Text(
                date,
                Modifier.padding(bottom = 4.dp),
                style = metaStyle().copy(fontSize = 14.sp),
            )
        }
    }
}

private fun LazyListScope.section(
    section: SectionUi,
    onStartRound: ((RoundRequest) -> Unit)?,
    expanded: MutableMap<String, Boolean>,
    careActions: TodayCareActions?,
    onStocktake: (() -> Unit)? = null,
    onGoodMonth: ((GoodMonthKind) -> Unit)? = null,
    firstRow: (@Composable () -> Unit)? = null,
    photos: List<PhotoButtonRow> = emptyList(),
) {
    if (section.goodMonths.isNotEmpty()) {
        item(key = "${section.key}:head") { GoodMonthHint(section.heading, section.goodMonths, onGoodMonth) }
        return
    }

    fun careGroups(prefix: String, groups: List<CareGroupUi>) {
        for (group in groups) {
            val key = "$prefix:${group.key}"
            val showAll = expanded[key] == true
            if (group.items.isNotEmpty()) {
                careIntervalCard(prefix, group, showAll, onExpand = { expanded[key] = true }, careActions = careActions)
            } else {
                rows(key, group.shown(showAll), onStartRound)
                if (group.hasMore && !showAll) {
                    item(key = "$key:more") {
                        TextButton(onClick = { expanded[key] = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.today_show_all, group.rows.size))
                        }
                    }
                }
            }
        }
    }

    item(key = "${section.key}:head") {
        Column(Modifier.padding(bottom = 8.dp)) {
            // The photo round and the stocktake are one row each with no heading of their own.
            if (section.heading.isNotBlank()) {
                val actions = LocalTodayButtons.current
                val notice = actions?.notice
                val focusPlant = notice?.focus.waterFocusPlant()
                val board = LocalButtonBoard.current
                val fallback = section.key == "water" && notice?.moveFocus == true &&
                    board != null && notice.day == board.targets.day && focusPlant != null &&
                    (section.rows + section.coming).none { it.key == focusPlant }
                Text(
                    section.heading.uppercase(),
                    Modifier.semantics { heading() }.then(if (fallback) Modifier.takesFocus(true) else Modifier),
                    style = labelStyle(),
                )
            }
            if (section.key == "outerPot") EmptyAllButton()
            section.lead?.let { Text(it, Modifier.padding(top = 4.dp), style = metaStyle()) }
            if (section.key == "bringIn") BringInControls(section.rows, section.key)
            if (section.key == "putOut" || section.key == "winterLight") SeasonNotThisYear(section.key)
            if (section.key == "lookAgain") LocalTodayMoves.current?.let { moves ->
                if (section.rows.isNotEmpty()) SeasonMessage(moves.state, MoveMessageWhere.Trend)
            }
            val water = app.stikling.watering.LocalWaterStart.current
            section.action?.let { action ->
                if (action.round == RoundRequest.Due && water != null) RoundButton(action, { water() }, Modifier.padding(top = 10.dp))
                else if (onStartRound != null) RoundButton(action, onStartRound, Modifier.padding(top = 10.dp))
            }
        }
    }
    if (section.soilChecks.isNotEmpty()) item(key = "water:soil-check") {
        val open = expanded["water:soil-check"] == true
        Column {
            FoldRow(stringResource(R.string.today_soil_check_title), "", open, { expanded["water:soil-check"] = !open }) {
                section.soilChecks.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
    if (firstRow != null) item(key = "${section.key}:first") { firstRow() }
    if (section.key == "care") careErrorBanner(careActions?.careState?.error)
    rows(section.key, section.rows, onStartRound, onStocktake)
    photoButtons(photos, expanded)
    careGroups(section.key, section.care)
    if (section.rows.isEmpty() && firstRow == null && section.empty != null) {
        item(key = "${section.key}:empty") {
            Text(
                section.empty,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (section.comingHeading != null) {
        item(key = "${section.key}:coming") {
            Text(
                section.comingHeading.uppercase(),
                Modifier.padding(top = 8.dp, bottom = 8.dp).semantics { heading() },
                style = labelStyle().copy(fontSize = 12.sp),
            )
        }
        rows("${section.key}:coming", section.coming, onStartRound)
        careGroups("${section.key}:coming", section.careComing)
    }
    section.foot?.let { foot ->
        item(key = "${section.key}:foot") { Text(foot, Modifier.padding(top = 2.dp), style = metaStyle()) }
    }
    item(key = "${section.key}:gap") { Spacer(Modifier.height(SectionGap - RowGap)) }
}

private fun LazyListScope.rows(prefix: String, rows: List<RowUi>, onStartRound: ((RoundRequest) -> Unit)?, onStocktake: (() -> Unit)? = null) {
    itemsIndexed(rows, key = { _, r -> "$prefix:${r.key}" }, contentType = { _, _ -> "row" }) { index, row ->
        RowCard(row, onStartRound, Modifier.padding(bottom = RowGap), onStocktake)
        BoardRowButtons(prefix, row, rows.getOrNull(index + 1)?.let { "$prefix:${it.key}" }, index)
        // How a problem looks, rated right on the row that asks to look again
        if (prefix == "lookAgain") TrendButtons(row)
        val open = LocalOpenProblem.current
        row.recordCross?.let { route ->
            if (open != null) OutlineButton(onClick = { open(route) }, Modifier.fillMaxWidth().padding(bottom = RowGap).heightIn(min = 48.dp)) {
                Text(stringResource(R.string.breeding_nav_record))
            }
        }
    }
}

/** Start the round (filled, plants are due) or Go round now (outlined, early): full width, easy to hit. */
@Composable
private fun RoundButton(action: SectionAction, onStartRound: (RoundRequest) -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(10.dp)
    val text = @Composable { Text(action.label, style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp)) }
    val size = modifier.fillMaxWidth().heightIn(min = 48.dp)
    if (action.primary) {
        Button(onClick = { onStartRound(action.round) }, size, shape = shape) { text() }
    } else {
        OutlineButton(
            onClick = { onStartRound(action.round) }, size, shape = shape,
        ) { text() }
    }
}

/** The List Row: a tile, then the name and one meta line, on Surface with a hairline. */
@Composable
internal fun RowCard(row: RowUi, onStartRound: ((RoundRequest) -> Unit)?, modifier: Modifier = Modifier, onStocktake: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    val openProblem = LocalOpenProblem.current
    // A round takes precedence over opening the subject on its own.
    val tap: (() -> Unit)? = row.round?.let { round -> onStartRound?.let { start -> { start(round) } } }
        ?: row.open?.let { page -> openProblem?.let { open -> { open(page) } } }
        ?: onStocktake?.takeIf { row.key == "stocktake" }
    Row(
        modifier.fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.outlineVariant, shape)
            .then(if (tap != null) Modifier.clickable(role = Role.Button, onClick = tap) else Modifier)
            .padding(11.dp)
            .clearAndSetSemantics {
                contentDescription = row.description
                if (tap != null) onClick { tap(); true }
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ThumbTile(row, 56.dp)
        RowText(row, Modifier.weight(1f))
    }
}

@Composable
private fun RowText(row: RowUi, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    // At large text the name and the meta line wrap, so nothing is cut off.
    val large = largeText()
    val lines = if (large) Int.MAX_VALUE else 1
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            row.name,
            style = if (row.italicName) {
                // Bricolage has no italic, so a botanical name is set in the system font.
                MaterialTheme.typography.bodyLarge.copy(
                    fontWeight = FontWeight.SemiBold, fontStyle = FontStyle.Italic, fontSize = 16.sp,
                )
            } else {
                MaterialTheme.typography.titleMedium
            },
            color = colors.onSurface,
            maxLines = lines,
            overflow = TextOverflow.Ellipsis,
        )
        val meta = buildAnnotatedString {
            row.alertMeta?.let {
                withStyle(SpanStyle(color = colors.error, fontWeight = FontWeight.SemiBold)) { append(it) }
                if (row.meta.isNotEmpty()) append(" · ")
            }
            append(row.meta)
        }
        if (row.badge != null || meta.isNotEmpty()) {
            val facts: @Composable () -> Unit = {
                row.badge?.let { Badge(it) }
                if (meta.isNotEmpty()) {
                    Text(meta, style = metaStyle(), maxLines = lines, overflow = TextOverflow.Ellipsis)
                }
            }
            if (large) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) { facts() }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    facts()
                }
            }
        }
        row.details.forEach { Text(it, style = metaStyle()) }
    }
}

/** A stage badge: Deep Moss on Leaf Tint. */
@Composable
private fun Badge(text: String) {
    val colors = MaterialTheme.colorScheme
    Text(
        text,
        Modifier.clip(RoundedCornerShape(6.dp)).background(colors.primaryContainer)
            .padding(horizontal = 6.dp, vertical = 1.dp),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        color = colors.onPrimaryContainer,
        maxLines = 1,
    )
}

/**
 * The tile at the start of a row: the cover photo of the plant or cutting, with the days of a propagation that is going
 * in a corner. Without a photo it is [Drawing].
 */
@Composable
private fun ThumbTile(row: RowUi, size: Dp) {
    PhotoOr(
        row, Modifier.sizeIn(minWidth = size, minHeight = size),
        over = row.thumb.days?.let { days -> { DaysOnPhoto(days, Modifier.align(Alignment.BottomStart)) } },
    ) { Drawing(row.thumb, size) }
}

@Composable
private fun DaysOnPhoto(days: Int, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Text(
        stringResource(R.string.today_thumb_days_short, days),
        modifier.padding(3.dp).clip(RoundedCornerShape(5.dp)).background(colors.primaryContainer)
            .padding(horizontal = 4.dp),
        style = TextStyle(
            fontFamily = BricolageNarrow, fontWeight = FontWeight.Bold, fontSize = 12.sp, lineHeight = 15.sp,
            fontFeatureSettings = "tnum",
        ),
        color = colors.onPrimaryContainer,
        maxLines = 1,
        softWrap = false,
    )
}

/**
 * Clay for a plant, Alert for a pest, Leaf Tint and green for the rest. A propagation that is going
 * shows its days instead of an icon.
 */
@Composable
private fun Drawing(thumb: Thumb, size: Dp) {
    val colors = MaterialTheme.colorScheme
    val (background, tint) = when (thumb.kind) {
        ThumbKind.Plant -> colors.tertiaryContainer to colors.tertiary
        ThumbKind.Pest -> colors.errorContainer to colors.error
        else -> colors.primaryContainer to colors.primary
    }
    Box(
        Modifier.sizeIn(minWidth = size, minHeight = size).clip(RoundedCornerShape(10.dp)).background(background),
        contentAlignment = Alignment.Center,
    ) {
        val days = thumb.days
        if (thumb.kind == ThumbKind.Propagation && days != null) {
            DayCount(days, small = size < 50.dp)
        } else {
            Icon(
                painterResource(thumb.kind.icon),
                contentDescription = null,
                modifier = Modifier.size(size * 0.43f),
                tint = tint,
            )
        }
    }
}

/** The days a propagation has been going: the one number worth reading from arm's length. */
@Composable
private fun DayCount(days: Int, small: Boolean) {
    val colors = MaterialTheme.colorScheme
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            days.toString(),
            style = TextStyle(
                fontFamily = BricolageNarrow,
                fontWeight = FontWeight.Bold,
                fontSize = if (small) 18.sp else 22.sp,
                lineHeight = if (small) 18.sp else 22.sp,
                fontFeatureSettings = "tnum",
            ),
            color = colors.onPrimaryContainer,
        )
        Text(
            pluralStringResource(R.plurals.today_thumb_day_unit, days),
            style = TextStyle(fontSize = 11.sp, lineHeight = 12.sp),
            color = colors.onSurfaceVariant,
        )
    }
}

private val ThumbKind.icon
    get() = when (this) {
        ThumbKind.Plant, ThumbKind.Propagation -> R.drawable.ic_propagate
        ThumbKind.Pest -> R.drawable.ic_pest
        ThumbKind.Room -> R.drawable.ic_room
        ThumbKind.Order -> R.drawable.ic_parcel
        ThumbKind.Photo -> R.drawable.ic_camera
        ThumbKind.Stocktake -> R.drawable.ic_checklist
        ThumbKind.Light -> R.drawable.ic_sun
    }

/**
 * Away on Today: a muted label, the days to go large in Deep Moss, a Leaf Tint track filled to
 * today with an Ink marker, the ends under it, one sentence, and a hairline under the block.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AwayBlock(away: AwayUi, actions: TodayAwayActions?) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(bottom = SectionGap)) {
        Text(away.label, style = metaStyle().copy(fontSize = 14.sp))
        Text(
            away.daysToGo,
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineLarge,
            color = colors.onPrimaryContainer,
        )
        AwayBar(away, Modifier.padding(top = 14.dp, bottom = 6.dp))
        Row(Modifier.fillMaxWidth()) {
            Text(away.from, Modifier.weight(1f), style = metaStyle())
            Text(away.until, style = metaStyle().copy(color = colors.onSurface, fontWeight = FontWeight.SemiBold))
        }
        if (away.visits.isNotEmpty()) {
            Text(stringResource(R.string.today_dots_key), Modifier.align(Alignment.CenterHorizontally), style = metaStyle())
        }
        Text(
            away.note,
            Modifier.padding(top = 14.dp, bottom = if (actions?.canEdit == true) 8.dp else 16.dp),
            style = MaterialTheme.typography.bodyLarge,
            color = colors.onBackground,
        )
        if (actions?.canEdit == true) {
            FlowRow(
                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { actions.imBack() },
                    modifier = Modifier.heightIn(min = 48.dp),
                    enabled = !actions.state.busy,
                    shape = ControlShape,
                ) {
                    Text(stringResource(R.string.away_today_im_back))
                }
                OutlineButton(
                    onClick = { actions.change(away.stretchId) },
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = ControlShape,
                ) {
                    Text(stringResource(R.string.away_today_change))
                }
                actions.sitter?.let { SitterButton(it) }
            }
            if (actions.state.failed) {
                Message(
                    stringResource(R.string.away_today_im_back_failed),
                    error = true,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
    }
}

@Composable
private fun AwayBar(away: AwayUi, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    var width by remember { mutableIntStateOf(0) }
    val progress = away.progress.coerceIn(0f, 1f)
    Box(
        modifier.fillMaxWidth().height(18.dp)
            .onSizeChanged { width = it.width }
            .clearAndSetSemantics { contentDescription = away.barDescription },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(50)).background(colors.primaryContainer)) {
            Box(Modifier.fillMaxWidth(progress).height(10.dp).background(colors.primary))
        }
        for (visit in away.visits) {
            val center = with(density) { (width * visit).toDp() }
            Box(
                Modifier.offset(x = center - 5.dp).size(10.dp)
                    .background(colors.surface, CircleShape).border(2.dp, colors.primary, CircleShape),
            )
        }
        val x = with(density) { (width * progress).toDp() } - 1.dp
        Box(Modifier.offset(x = x).width(2.dp).height(18.dp).background(colors.onBackground))
    }
}

/**
 * The welcome back panel: a decision waiting, so a Potting Green edge on Surface. Numbered rows
 * divided by hairlines, each with a small tile, the name and one meta line.
 */
@Composable
private fun BackPanel(back: BackUi, onStartRound: ((RoundRequest) -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.fillMaxWidth().padding(bottom = SectionGap)
            .clip(shape).background(colors.surface).border(1.dp, colors.primary, shape)
            .padding(16.dp),
    ) {
        Text(
            back.title,
            Modifier.semantics { heading() },
            style = TextStyle(fontFamily = BricolageFamily, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 26.sp),
            color = colors.onSurface,
        )
        Text(back.lead, Modifier.padding(top = 4.dp, bottom = 8.dp), style = metaStyle().copy(fontSize = 14.sp))
        LostWateringChoice()
        back.rows.forEachIndexed { index, row ->
            if (index > 0) HorizontalDivider(color = colors.outlineVariant)
            Row(
                Modifier.fillMaxWidth().padding(vertical = 10.dp)
                    .clearAndSetSemantics { contentDescription = row.description },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    (index + 1).toString(),
                    Modifier.widthIn(min = 20.dp),
                    style = TextStyle(fontFamily = BricolageFamily, fontWeight = FontWeight.Bold, fontSize = 17.sp),
                    color = colors.onPrimaryContainer,
                )
                ThumbTile(row, 44.dp)
                RowText(row, Modifier.weight(1f))
            }
        }
        if (onStartRound != null) {
            RoundButton(
                SectionAction(stringResource(R.string.round_go_back_list), RoundRequest.Back, primary = true),
                onStartRound, Modifier.padding(top = 8.dp),
            )
        }
    }
}
