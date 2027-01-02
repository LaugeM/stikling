package app.stikling.search

import app.stikling.SearchReadingPestsPage
import app.stikling.displayFormats
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.ActiveRecords
import app.stikling.core.search.matchPages
import app.stikling.core.search.RecentSearches
import app.stikling.CollectionView
import app.stikling.MoreDestination
import app.stikling.HelpQueryPage
import app.stikling.HelpTopicPage
import app.stikling.core.search.HelpAnswers
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.media.MediaStore
import app.stikling.core.plants.PlantPicture
import app.stikling.core.dictionary.DictionarySearch
import app.stikling.core.search.GuideHit
import app.stikling.core.search.NoteSource
import app.stikling.core.search.SearchItem
import app.stikling.core.search.SearchKind
import app.stikling.core.search.SearchLoader
import app.stikling.core.search.TextRange
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.plants.DiaryText
import app.stikling.plants.LocalPhoto
import app.stikling.plants.OpenPages
import app.stikling.plants.tagPage
import app.stikling.pots.PotsText
import app.stikling.problems.LocalOpenProblem
import app.stikling.propagations.PropagationText
import app.stikling.rememberKeptListState
import app.stikling.settings.LocalUnits
import java.time.format.DateTimeFormatter
import kotlin.uuid.Uuid
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toLocalDateTime

private const val PreviewLimit = 5
private const val PagePreviewLimit = 6
private val PageWidth = 720.dp
private val RowRadius = RoundedCornerShape(12.dp)
private val ThumbRadius = RoundedCornerShape(10.dp)
private val BadgeRadius = RoundedCornerShape(999.dp)

@Composable
internal fun SearchScreen(
    collection: CollectionView,
    active: ActiveRecords,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onPage: ((MoreDestination) -> Unit)? = null,
    onPhotos: (() -> Unit)? = null,
) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    SearchScreen(
        collection = collection,
        active = active,
        openStore = { app.records.open() },
        media = app.media,
        onClose = onClose,
        modifier = modifier,
        onPage = onPage,
        onPhotos = onPhotos,
    ) { pages, show -> OpenPages(app, collection, pages, R.string.search_back, show = show) }
}

@Composable
internal fun SearchScreen(
    collection: CollectionView,
    openStore: suspend () -> RecordStore,
    media: MediaStore,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    /** The account the collection belongs to, for the pages it may open and the past searches it keeps. */
    active: ActiveRecords? = null,
    canEdit: Boolean = active?.canEdit ?: true,
    onPage: ((MoreDestination) -> Unit)? = null,
    onPhotos: (() -> Unit)? = null,
    /** Shows the pages opened from a hit, the last one on top, and is called with none when they are closed. */
    openPages: @Composable (List<String>, (List<String>) -> Unit) -> Unit,
) {
    val language = stringResource(R.string.today_language)
    val zone = remember { TimeZone.currentSystemDefault() }
    val resources = LocalResources.current

    // Switching collections discards the query, open hit, loaded index and thumbnails together.
    key(collection.space.id, active?.person?.id) {
        var query by rememberSaveable { mutableStateOf("") }
        var pages by rememberSaveable { mutableStateOf(emptyList<String>()) }
        var expandedKinds by rememberSaveable { mutableStateOf(emptyList<String>()) }
        var allMatches by rememberSaveable { mutableStateOf(false) }
        var focused by rememberSaveable { mutableStateOf(false) }
        var retry by remember { mutableIntStateOf(0) }
        val scope = rememberCoroutineScope()
        val app = LocalContext.current.applicationContext as StiklingApplication
        val session = remember(scope) { SearchSession(scope) }
        val state by session.state.collectAsStateWithLifecycle()
        // Out here, so the list is also where it was after an opened hit. A loaded search stays loaded while typing.
        val help = rememberHelpMatches(query, language, onPage != null)
        // The guides and the dictionary come with the app, so they are read once and need no records or sign-in.
        val guides = rememberGuides(language)
        val dictionaryLookup = rememberDictionaryLookup(language)
        val dictionaryLabels = rememberDictionaryLabels()
        val guideHits = rememberGuideMatches(query.trim(), guides)
        val dictionaryHits = rememberDictionaryMatches(query.trim(), dictionaryLookup, dictionaryLabels)
        val list = rememberKeptListState(collection.space.id,
            ready = state.load is SearchLoadState.Ready && !state.searching && help != null &&
                guideHits != null && dictionaryHits != null)
        var dictionaryOpen by rememberSaveable { mutableStateOf(false) }

        // The account behind the open collection. Past searches and the pages it may open belong to it,
        // and stay untouched while some other collection is the open one.
        val account = active?.takeIf { it.space == collection.space }
        val recentPreferences = remember { RecentSearchPreferences(app) }
        var recent by remember(account?.person?.id) {
            mutableStateOf(account?.let { recentPreferences.read(it.person.id) } ?: emptyList())
        }
        val keepQuery: (String) -> Unit = { text ->
            val who = account
            if (who != null) {
                val next = RecentSearches.add(recent, text)
                if (next != recent) {
                    recent = next
                    recentPreferences.write(who.person.id, next)
                }
            }
        }
        val openProblem = LocalOpenProblem.current
        val photos by app.photos.state.collectAsStateWithLifecycle()
        LaunchedEffect(onPhotos != null) { if (onPhotos != null) app.photos.load() }
        val showPhotos = account?.canLog == true || !photos.waiting.isNullOrEmpty() || photos.missing.isNotEmpty()
        val searchablePages = remember(account, onPage, onPhotos, showPhotos, openProblem) {
            if (onPage == null) emptyList() else searchPages(account, onPage, onPhotos.takeIf { showPhotos },
                openProblem?.let { { onPage(SearchReadingPestsPage) } })
        }
        val locale = LocalConfiguration.current.locales[0]
        val pageNames = remember(searchablePages, locale) { searchablePages.map { resources.getString(it.title) } }
        val pageWords = remember(searchablePages) {
            searchablePages.map { page -> page.words().takeUnless { it == 0 }?.let { resources.getString(it) }.orEmpty() }
        }
        val pageMatches = remember(searchablePages, pageNames, pageWords, query) {
            matchPages(query, pageNames) { pageWords[it] }.map { searchablePages[it] }
        }
        val changeQuery: (String) -> Unit = { next ->
            query = next
            expandedKinds = emptyList()
            allMatches = false
            dictionaryOpen = false
            session.search(next)
        }

        val inches = LocalUnits.current.inches
        LaunchedEffect(collection, language, inches, retry) {
            session.load(collection.space, query) {
                val plants = DiaryText(resources, language, inches)
                val propagations = PropagationText(resources, inches)
                val names = app.names.everyday(language)
                SearchLoader(openStore(), collection.space, zone, everyday = names::of, written = { type, saved, lines, event ->
                    if (type == SubjectType.Propagation) propagations.lines(saved, lines, event = event)
                    else plants.lines(saved, lines, event = event)
                }, potTitle = PotsText(resources, language.startsWith("da"), inches)::title).load(language)
            }
        }

        openPages(pages) { pages = it }
        if (pages.isEmpty()) {
            BackHandler(onBack = onClose)
            SearchBody(
                list = list,
                query = query,
                // Not again after a hit was opened, when the keyboard would cover the results
                focusField = !focused,
                onFocused = { focused = true },
                onQueryChange = changeQuery,
                state = state,
                canEdit = canEdit,
                expandedKinds = expandedKinds,
                onToggleExpand = { kindName ->
                    expandedKinds = if (kindName in expandedKinds) expandedKinds - kindName else expandedKinds + kindName
                },
                onRetry = { retry++ },
                onOpen = { item ->
                    val problem = problemPage(item)
                    if (problem != null) {
                        openProblem?.invoke(problem)
                        if (openProblem != null) keepQuery(query)
                    } else {
                        val target = targetFor(item, canEdit)
                        pages = listOfNotNull(target)
                        if (target != null) keepQuery(query)
                    }
                },
                onClose = onClose,
                media = media,
                space = collection.space,
                zone = zone,
                recent = recent,
                onUseRecent = changeQuery,
                onClearRecent = {
                    val who = account
                    if (who != null) {
                        recent = emptyList()
                        recentPreferences.clear(who.person.id)
                    }
                },
                allPages = searchablePages,
                pageMatches = pageMatches,
                showAllPages = allMatches,
                togglePages = { allMatches = !allMatches },
                help = help,
                onHelpAnswer = { topic, entry ->
                    onPage?.let { open ->
                        keepQuery(query)
                        open(HelpTopicPage(topic, entry))
                    }
                },
                onSearchHelp = onPage?.let { open -> {
                    keepQuery(query)
                    open(HelpQueryPage(query.trim()))
                } },
                guides = guideHits,
                dictionary = dictionaryHits,
                dictionaryOpen = dictionaryOpen,
                onToggleDictionary = { dictionaryOpen = !dictionaryOpen },
                onOpenPath = { path ->
                    keepQuery(query)
                    pages = listOf(path)
                },
                onOpenPage = { page ->
                    keepQuery(query)
                    page.open()
                },
                onSubmit = { keepQuery(query) },
                modifier = modifier,
            )
        }
    }
}

@Composable
private fun SearchBody(
    list: LazyListState,
    query: String,
    focusField: Boolean,
    onFocused: () -> Unit,
    onQueryChange: (String) -> Unit,
    state: SearchUiState,
    canEdit: Boolean,
    expandedKinds: List<String>,
    onToggleExpand: (String) -> Unit,
    onRetry: () -> Unit,
    onOpen: (SearchItem) -> Unit,
    onClose: () -> Unit,
    media: MediaStore,
    space: RecordSpace,
    zone: TimeZone,
    recent: List<String>,
    onUseRecent: (String) -> Unit,
    onClearRecent: () -> Unit,
    allPages: List<SearchPage>,
    pageMatches: List<SearchPage>,
    showAllPages: Boolean,
    togglePages: () -> Unit,
    help: HelpAnswers?,
    onHelpAnswer: (String, String?) -> Unit,
    onSearchHelp: (() -> Unit)?,
    /** The guides this query found, null while they are looked up. */
    guides: List<GuideHit>?,
    /** What the dictionary found, null while it is looked up. */
    dictionary: DictionarySearch?,
    dictionaryOpen: Boolean,
    onToggleDictionary: () -> Unit,
    /** Opens the page a path names, like "guide:hoyas" or a page of the dictionary. */
    onOpenPath: (String) -> Unit,
    onOpenPage: (SearchPage) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier,
) {
    val locale = LocalConfiguration.current.locales[0]
    val dateFormatter = remember(locale) {
        displayFormats.fullDate(locale)
    }
    val covers = (state.load as? SearchLoadState.Ready)?.catalog?.covers.orEmpty()
    // As in SearchPanel, Settings and Help are shortcuts above the groups, without a repeated heading.
    val (shortcuts, groups) = remember(allPages) {
        val (top, rest) = allPages.partition { it.title == R.string.settings || it.title == R.string.guides_help_help }
        top.sortedBy { it.title != R.string.settings } to rest.groupBy { it.group }
    }
    val clearAction = query.takeIf { it.isNotEmpty() }?.let {
        @Composable { ClearSearchButton { onQueryChange("") } }
    }
    // The Guides, Help answers and dictionary come with the app and are read off the main thread, so a search with
    // nothing from the records yet isn't finished until all three have answered.
    val reading = help == null || guides == null || dictionary == null
    val foundOutside = help?.isEmpty == false || guides?.isEmpty() == false || dictionary?.isEmpty() == false

    Box(modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = PageWidth).fillMaxWidth(),
            state = list,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "header") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.back))
                    }
                    Text(
                        stringResource(R.string.search_title),
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
            }
            item(key = "input") {
                val focus = remember { FocusRequester() }
                LaunchedEffect(focus) {
                    if (focusField) {
                        focus.requestFocus()
                        onFocused()
                    }
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    singleLine = true,
                    label = { Text(stringResource(R.string.search_placeholder)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                    trailingIcon = clearAction,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                    ),
                )
            }

            if (pageMatches.isNotEmpty()) {
                item(key = "heading:pages") {
                    PagesHeading(pageMatches.size)
                }
                items(if (showAllPages) pageMatches else pageMatches.take(PagePreviewLimit), key = { "page:${it.title}" }) { page ->
                    PageRow(page, onOpenPage)
                }
                if (pageMatches.size > PagePreviewLimit) item(key = "more:pages") {
                    TextButton(onClick = togglePages, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(if (showAllPages) stringResource(R.string.search_show_fewer)
                            else stringResource(R.string.search_show_all, pageMatches.size))
                    }
                }
            }
            if (query.isBlank() && recent.isNotEmpty()) {
                item(key = "recent") {
                    RecentSearchesSection(recent, onUseRecent, onClearRecent)
                }
            }
            when {
                state.load is SearchLoadState.Failed -> {
                    item(key = "failed") {
                        FailedBox(onRetry)
                    }
                }
                query.isBlank() -> {
                    item(key = "hint") {
                        Text(
                            stringResource(R.string.search_hint),
                            modifier = Modifier.padding(top = 6.dp),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                state.load is SearchLoadState.Loading || state.searching -> {
                    item(key = "loading") {
                        CircularProgressIndicator(Modifier.padding(top = 16.dp))
                    }
                }
                // Nothing from the records or the pages yet, and nothing from the Help answers, the guides or the
                // dictionary so far. More may still be read.
                state.results.isEmpty && pageMatches.isEmpty() && !foundOutside -> {
                    if (reading) item(key = "loading") {
                        CircularProgressIndicator(Modifier.padding(top = 16.dp))
                    } else item(key = "empty") {
                        EmptyBox(query.trim(), onSearchHelp)
                    }
                }
                else -> {
                    for ((kind, allItems) in state.results.nonEmpty) {
                        val isExpanded = kind.name in expandedKinds
                        val shown = if (isExpanded) allItems else allItems.take(PreviewLimit)
                        item(key = "heading:${kind.name}") {
                            GroupHeading(kind, allItems.size)
                        }
                        items(shown, key = { "${kind.name}:${it.id}:${it.note?.source ?: ""}" }) { item ->
                            ResultRow(
                                item = item,
                                cover = covers[item.id],
                                media = media,
                                space = space,
                                zone = zone,
                                dateFormatter = dateFormatter,
                                // Read-only roles can see the same search hits, but cannot open editor-only catalogues.
                                onClick = { onOpen(item) }.takeIf { canEdit || !item.kind.editorCatalogue },
                            )
                        }
                        if (allItems.size > PreviewLimit) {
                            item(key = "more:${kind.name}") {
                                TextButton(
                                    onClick = { onToggleExpand(kind.name) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(
                                        if (isExpanded) stringResource(R.string.search_show_fewer)
                                        else stringResource(R.string.search_show_all, allItems.size),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (help != null && !help.isEmpty && onSearchHelp != null) {
                helpAnswerRows(help, query.trim(), onHelpAnswer, onSearchHelp)
            }
            guideAndDictionaryRows(
                guides = guides.orEmpty(),
                dictionary = dictionary ?: DictionarySearch.Empty,
                query = query.trim(),
                dictionaryOpen = dictionaryOpen,
                onToggleDictionary = onToggleDictionary,
                open = onOpenPath,
            )
            // These are normal, available destinations from More; they don't depend on a readable record index.
            if (query.isBlank() && allPages.isNotEmpty()) {
                item(key = "all:heading") { SearchPageHeading(stringResource(R.string.search_all_pages)) }
                items(shortcuts, key = { "all:${it.title}" }) { page -> PageRow(page, onOpenPage, showGroup = false) }
                for ((group, pages) in groups) {
                    item(key = "all:group:$group") { SearchPageHeading(stringResource(group)) }
                    items(pages, key = { "all:${it.title}" }) { page -> PageRow(page, onOpenPage, showGroup = false) }
                }
            }
        }
    }
}

@Composable
private fun ClearSearchButton(onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
        Icon(
            painterResource(R.drawable.ic_close),
            contentDescription = stringResource(R.string.search_clear),
        )
    }
}

/** The page of the problem screens a note is on, or null for every other result. */
private fun problemPage(item: SearchItem): String? {
    val note = item.note ?: return null
    return when (note.source) {
        NoteSource.Problem, NoteSource.ProblemUpdate -> "problem:${note.opens}"
        NoteSource.PestCase, NoteSource.PestTreatment -> "case:${note.opens}"
        NoteSource.Timeline, NoteSource.PlantCare, NoteSource.PropagationCare -> null
    }
}

private val SearchKind.editorCatalogue: Boolean
    get() = this == SearchKind.Pot || this == SearchKind.Mix || this == SearchKind.Product

private fun targetFor(item: SearchItem, canEdit: Boolean): String? = when (item.kind) {
    SearchKind.Plant -> "plant:${item.id}"
    SearchKind.Propagation -> "propagation:${item.id}"
    SearchKind.Place -> "room:${item.id}"
    // As on the wishlist, only someone who can edit opens a wish's form
    SearchKind.Wish -> if (canEdit) "wish-edit:${item.id}|${Uuid.random()}" else "wishlist:"
    SearchKind.Pot -> "pot:${item.id}".takeIf { canEdit }
    SearchKind.Mix -> "soil-mixes:${item.id}".takeIf { canEdit }
    SearchKind.Feed -> "feeds:${item.id}"
    SearchKind.Product -> "products:${item.id}".takeIf { canEdit }
    SearchKind.TreatmentRecipe -> "treatment-recipes:${item.id}"
    SearchKind.Tag -> tagPage(item.id)
    SearchKind.Note -> {
        val note = item.note
        when (note?.ownerType) {
            SubjectType.Plant -> "plant:${note.ownerId}"
            SubjectType.Propagation -> "propagation:${note.ownerId}"
            else -> null
        }
    }
}

@Composable
private fun GroupHeading(kind: SearchKind, count: Int) {
    val label = stringResource(
        when (kind) {
            SearchKind.Place -> R.string.search_group_places
            SearchKind.Plant -> R.string.search_group_plants
            SearchKind.Propagation -> R.string.search_group_propagations
            SearchKind.Note -> R.string.search_group_notes
            SearchKind.Wish -> R.string.search_group_wishes
            SearchKind.Pot -> R.string.search_group_pots
            SearchKind.Mix -> R.string.catalog_nav_search_mixes
            SearchKind.Feed -> R.string.catalog_nav_search_feeds
            SearchKind.Product -> R.string.catalog_nav_search_products
            SearchKind.TreatmentRecipe -> R.string.catalog_nav_search_recipes
            SearchKind.Tag -> R.string.search_group_tags
        },
    )
    val locale = LocalConfiguration.current.locales[0]
    Text(
        text = stringResource(R.string.search_group_heading, label.uppercase(locale), count),
        modifier = Modifier.padding(top = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.bodySmall.copy(
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.03.sp,
        ),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ResultRow(
    item: SearchItem,
    cover: PlantPicture?,
    media: MediaStore,
    space: RecordSpace,
    zone: TimeZone,
    dateFormatter: DateTimeFormatter,
    onClick: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth()
            .clip(RowRadius)
            .background(colors.surface)
            .border(1.dp, colors.outlineVariant, RowRadius)
            .then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick))
            .semantics(mergeDescendants = true) {}
            .heightIn(min = 48.dp)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (item.kind) {
            SearchKind.Plant -> {
                PlantOrPropThumb(cover, media, space, item.title, isPlant = true)
                SubjectText(item, badgeRes = R.string.search_badge_gone, badgeTinted = false, Modifier.weight(1f))
            }
            SearchKind.Propagation -> {
                PlantOrPropThumb(cover, media, space, item.title, isPlant = false)
                SubjectText(item, badgeRes = R.string.search_badge_done, badgeTinted = true, Modifier.weight(1f))
            }
            SearchKind.Place -> {
                Box(
                    Modifier.size(44.dp).clip(ThumbRadius).background(colors.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_room),
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                        tint = colors.primary,
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        item.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    item.meta?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            SearchKind.Wish -> {
                PlantOrPropThumb(null, media, space, item.title, isPlant = true)
                SubjectText(item, badgeRes = R.string.search_badge_got, badgeTinted = false, Modifier.weight(1f))
            }
            SearchKind.Pot, SearchKind.Mix, SearchKind.Feed, SearchKind.Product, SearchKind.TreatmentRecipe, SearchKind.Tag -> Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                // The size stands last, so a long name isn't cut off
                Text(item.title, style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                item.meta?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp), color = colors.onSurfaceVariant)
                }
            }
            SearchKind.Note -> {
                val note = item.note!!
                val day = note.date.toLocalDateTime(zone).date.toJavaLocalDate().format(dateFormatter)
                val metaLine = listOfNotNull(day, note.ownerName, note.label, item.meta).joinToString(" · ")
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        metaLine,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        markedSnippet(note.snippet, note.ranges),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlantOrPropThumb(
    cover: PlantPicture?,
    media: MediaStore,
    space: RecordSpace,
    name: String,
    isPlant: Boolean,
) {
    if (cover != null) {
        LocalPhoto(media, space, cover, name, Modifier.size(48.dp))
    } else {
        val colors = MaterialTheme.colorScheme
        val container = if (isPlant) colors.tertiaryContainer else colors.primaryContainer
        val tint = if (isPlant) colors.tertiary else colors.primary
        val icon = if (isPlant) R.drawable.ic_plants else R.drawable.ic_propagate
        Box(
            Modifier.size(48.dp).clip(ThumbRadius).background(container),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(24.dp), tint = tint)
        }
    }
}

@Composable
private fun SubjectText(
    item: SearchItem,
    badgeRes: Int,
    badgeTinted: Boolean,
    modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                item.title,
                style = if (item.italicTitle) {
                    MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontStyle = FontStyle.Italic,
                        fontSize = 16.sp,
                    )
                } else {
                    MaterialTheme.typography.titleMedium
                },
                color = colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.gone) {
                val bg = if (badgeTinted) colors.primaryContainer else colors.background
                val fg = if (badgeTinted) colors.onPrimaryContainer else colors.onSurfaceVariant
                Text(
                    stringResource(badgeRes),
                    modifier = Modifier.clip(BadgeRadius)
                        .background(bg)
                        .border(1.dp, colors.outlineVariant, BadgeRadius)
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                    color = fg,
                )
            }
        }
        item.subtitle?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        item.meta?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun markedSnippet(text: String, ranges: List<TextRange>): AnnotatedString = buildAnnotatedString {
    append(text)
    for (range in ranges) {
        val end = (range.start + range.length).coerceAtMost(text.length)
        if (range.start in 0..<end) {
            addStyle(SpanStyle(fontWeight = FontWeight.Bold), range.start, end)
        }
    }
}

@Composable
private fun EmptyBox(query: String, onSearchHelp: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth()
            .padding(top = 8.dp)
            .clip(RowRadius)
            .background(colors.surface)
            .border(1.dp, colors.outlineVariant, RowRadius)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            stringResource(R.string.search_nothing, query),
            style = MaterialTheme.typography.titleMedium,
            color = colors.onSurface,
        )
        Text(
            stringResource(R.string.search_nothing_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
        )
        if (onSearchHelp != null) OutlineButton(stringResource(R.string.search_help_button), onSearchHelp)
    }
}

@Composable
private fun FailedBox(onRetry: () -> Unit) {
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.search_failed),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.error,
        )
        OutlineButton(stringResource(R.string.search_retry), onRetry)
    }
}
