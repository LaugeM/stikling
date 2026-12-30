package app.stikling.wishes

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.FirstRunCard
import app.stikling.Loading
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.plants.PlantPicture
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.wishes.WishCard
import app.stikling.core.wishes.WishFallbacks
import app.stikling.core.wishes.WishNotice
import app.stikling.core.wishes.WishOrderChoice
import app.stikling.core.wishes.WishPriority
import app.stikling.plants.LocalPhoto
import app.stikling.plants.Meta
import app.stikling.plants.OpenPages
import app.stikling.plants.Retry
import app.stikling.plants.newOrderPage
import app.stikling.rememberKeptGridState
import app.stikling.rooms.Hint
import app.stikling.rooms.LinkButton
import app.stikling.rooms.Message
import app.stikling.rooms.PickChip
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.uuid.Uuid
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toJavaLocalDate

internal fun wishlistViewModelKey(space: RecordSpace) = "wishlist|${space.owner.name}|${space.id}"

/** The wishlist of the collection, under More. */
@Composable
internal fun WishlistScreen(collection: CollectionView, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val resources = LocalResources.current
    val language = stringResource(R.string.today_language)
    val model: WishlistViewModel = viewModel(
        key = wishlistViewModelKey(collection.space),
        factory = WishlistViewModel.Factory,
    )
    val fallbacks = remember(resources) { wishFallbacks(resources) }
    val sync by app.sync.state.collectAsStateWithLifecycle()
    // For a moment after a change of collection the two can differ, so the list is read when they agree
    val active = sync.active?.takeIf { it.space == collection.space }
    LaunchedEffect(collection, active, language) {
        model.load(collection, language, fallbacks)
    }
    // A failed save is told where it happened, not the next time the page is opened. A turn keeps it.
    var opened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!opened) model.clearError()
        opened = true
    }
    WishlistScreen(app, model, collection, active, language, resources, fallbacks, onBack)
}

@Composable
internal fun WishlistScreen(
    app: StiklingApplication,
    model: WishlistViewModel,
    collection: CollectionView,
    active: ActiveRecords?,
    language: String,
    resources: android.content.res.Resources,
    fallbacks: WishFallbacks,
    onBack: () -> Unit,
) {
    var search by rememberSaveable { mutableStateOf("") }
    var level by rememberSaveable { mutableStateOf<WishPriority?>(null) }
    var pages by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var shareOpen by rememberSaveable { mutableStateOf(false) }
    // The wish whose "Got it" choices are open, and the one whose orders are picked between
    var choosing by rememberSaveable(collection.space.id, active?.canEdit) { mutableStateOf<String?>(null) }
    var pickingOrder by rememberSaveable(collection.space.id, active?.canEdit) { mutableStateOf<String?>(null) }
    // Open the editor after the save so the price can be entered straight away.
    LaunchedEffect(model.addedOrder) {
        val order = model.addedOrder ?: return@LaunchedEffect
        model.orderOpened()
        choosing = null
        pickingOrder = null
        pages = listOf("order:$order", "editorder:$order|${Uuid.random()}")
    }
    val role = if (active?.canEdit == true) CollectionRole.Editor else active?.role ?: CollectionRole.Viewer
    val data = model.data(collection.space)
    LaunchedEffect(model, language) { model.loadNames(language) }
    val names = model.names(language)
    val listing = remember(data, search, level, language, role, names) {
        data?.list(language, role, search, level, names)
    }
    val scroll = rememberKeptGridState(collection.space.id, ready = listing != null && !model.failed)
    val dateFormat = remember(resources) {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
            .withLocale(resources.configuration.locales[0])
    }

    // The list stays read behind an open page, so it is there on the way back
    if (pages.isEmpty()) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(320.dp),
            state = scroll,
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.widthIn(max = 1240.dp).fillMaxSize().imePadding(),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically) {
                    LinkButton(stringResource(R.string.back), onBack)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                        itemVerticalAlignment = Alignment.CenterVertically) {
                        if (active != null) LinkButton(stringResource(R.string.r7_transfer_compare_entrylink),
                            onClick = { pages = listOf("compare:") })
                        if (listing?.mayEdit == true) {
                            LinkButton(stringResource(R.string.wishes_wishlist_add),
                                onClick = { pages = listOf("wish-new:|${Uuid.random()}") })
                        }
                        if (listing?.shareAllowed == true) {
                            LinkButton(stringResource(R.string.wishes_wishlist_share_as_text),
                                onClick = { shareOpen = true })
                        }
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(stringResource(R.string.wishes_wishlist_title), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineLarge)
            }
            when {
                model.failed -> item(span = { GridItemSpan(maxLineSpan) }) {
                    Retry(R.string.plants_failed) { model.load(collection, language, fallbacks) }
                }
                listing == null -> item(span = { GridItemSpan(maxLineSpan) }) {
                    Loading(Modifier.padding(32.dp))
                }
                else -> {
                    if (listing.showSearch) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            OutlinedTextField(
                                search, { search = it },
                                Modifier.fillMaxWidth(), singleLine = true,
                                label = { Text(stringResource(R.string.wishes_wishlist_search_label)) },
                                placeholder = { Text(stringResource(R.string.wishes_wishlist_search_placeholder)) },
                            )
                        }
                    }
                    if (listing.showLevels) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            val group = stringResource(R.string.wishes_wish_priority_filter_label)
                            FlowRow(Modifier.fillMaxWidth().selectableGroup().semantics { contentDescription = group },
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                PickChip(stringResource(R.string.plants_all), level == null,
                                    onClick = { level = null })
                                PickChip(stringResource(R.string.wishes_wish_priority_must_have),
                                    level == WishPriority.MustHave,
                                    onClick = { level = WishPriority.MustHave })
                                PickChip(stringResource(R.string.wishes_wish_priority_want),
                                    level == WishPriority.Want,
                                    onClick = { level = WishPriority.Want })
                                PickChip(stringResource(R.string.wishes_wish_priority_maybe),
                                    level == WishPriority.Maybe,
                                    onClick = { level = WishPriority.Maybe })
                            }
                        }
                    }
                    when (listing.notice) {
                        WishNotice.Empty -> item(span = { GridItemSpan(maxLineSpan) }) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                FirstRunCard(stringResource(R.string.wishes_wishlist_title),
                                    stringResource(R.string.wishes_wishlist_empty))
                                if (listing.mayEdit) {
                                    LinkButton(stringResource(R.string.wishes_wishlist_add),
                                        onClick = { pages = listOf("wish-new:|${Uuid.random()}") })
                                }
                                LinkButton(stringResource(R.string.wishes_wishlist_help_link),
                                    onClick = { pages = listOf("help:buying/wishlist") })
                            }
                        }
                        WishNotice.NoMatch -> item(span = { GridItemSpan(maxLineSpan) }) {
                            Hint(stringResource(R.string.wishes_wishlist_no_match))
                        }
                        WishNotice.NoOpen -> item(span = { GridItemSpan(maxLineSpan) }) {
                            Hint(stringResource(R.string.wishes_wishlist_no_open))
                        }
                        WishNotice.NoLevelMatch -> item(span = { GridItemSpan(maxLineSpan) }) {
                            Hint(stringResource(R.string.wishes_wish_priority_no_match))
                        }
                        null -> Unit
                    }
                    for (card in listing.open) {
                        item(key = "open:${card.wish.id}") {
                            OpenWishCard(app, collection, card, resources,
                                mayEdit = listing.mayEdit,
                                choosing = listing.mayEdit && card.onOrder == null && choosing == card.wish.id,
                                pickingOrder = pickingOrder == card.wish.id,
                                orderChoices = listing.orderChoices,
                                busy = model.busy,
                                failed = model.saveFailed(collection.space, card.wish.id),
                                shouldBringIntoView = model::shouldBringIntoView,
                                onOpen = {
                                    pages = listOf("wish-edit:${card.wish.id}|${Uuid.random()}")
                                },
                                onOpenOrder = { pages = listOf("order:$it") },
                                onGotIt = { choosing = card.wish.id },
                                onCancel = { choosing = null; pickingOrder = null },
                                onOrderChoice = {
                                    if (listing.orderChoices.isEmpty()) {
                                        choosing = null
                                        pages = listOf(newOrderPage(wish = card.wish.id))
                                    } else {
                                        pickingOrder = if (pickingOrder == card.wish.id) null else card.wish.id
                                    }
                                },
                                onPickOrder = { orderId ->
                                    model.addToOrder(card.wish.id, orderId, collection, language, fallbacks)
                                },
                                onNewOrder = {
                                    choosing = null
                                    pickingOrder = null
                                    pages = listOf(newOrderPage(wish = card.wish.id))
                                })
                        }
                    }
                    if (listing.got.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                stringResource(R.string.wishes_wishlist_got) + " (" + listing.got.size + ")",
                                Modifier.padding(top = 16.dp).semantics { heading() },
                                style = MaterialTheme.typography.titleLarge,
                            )
                        }
                        for (card in listing.got) {
                            item(key = "got:${card.wish.id}") {
                                GotWishCard(app, collection, card, resources, dateFormat,
                                    mayEdit = listing.mayEdit,
                                    onOpen = { pages = listOf(it) },
                                    onEdit = {
                                        pages = listOf("wish-edit:${card.wish.id}|${Uuid.random()}")
                                    },
                                    onPutBack = {
                                        model.putBack(card.wish.id, collection, language, fallbacks)
                                    },
                                    busy = model.busy,
                                    failed = model.saveFailed(collection.space, card.wish.id),
                                    shouldBringIntoView = model::shouldBringIntoView,
                                )
                            }
                        }
                    }
                    if (listing.plants.isNotEmpty() || listing.propagations.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Text(stringResource(R.string.wishes_wishlist_already_have),
                                Modifier.padding(top = 16.dp).semantics { heading() },
                                style = MaterialTheme.typography.titleLarge)
                        }
                        for (plant in listing.plants) {
                            item(key = "have-plant:${plant.id}") {
                                HaveRow(plant.name, plant.botanical.takeIf { it != plant.name }, subItalic = true, onClick = { pages = listOf("plant:${plant.id}") })
                            }
                        }
                        for (propagation in listing.propagations) {
                            item(key = "have-propagation:${propagation.id}") {
                                HaveRow(propagation.listName,
                                    stringResource(R.string.wishes_wishlist_in_progress), subItalic = false,
                                    onClick = { pages = listOf("propagation:${propagation.id}") })
                            }
                        }
                    }
                }
            }
        }
    }

    OpenPages(app, collection, pages, R.string.wishes_wishlist_title) { pages = it }

    if (shareOpen && listing != null && data != null) {
        WishShareSheet(
            wishes = data.wishes,
            language = language,
            names = names,
            resources = resources,
            onDismiss = { shareOpen = false },
        )
    }
}

/** A card for an open wish. A tap opens it in the form for those who may edit, and the order it is on has a link of its own. */
@Composable
private fun OpenWishCard(
    app: StiklingApplication,
    collection: CollectionView,
    card: WishCard,
    resources: android.content.res.Resources,
    mayEdit: Boolean,
    choosing: Boolean,
    pickingOrder: Boolean,
    orderChoices: List<WishOrderChoice>,
    busy: Boolean,
    failed: Boolean,
    shouldBringIntoView: () -> Boolean,
    onOpen: () -> Unit,
    onOpenOrder: (String) -> Unit,
    onGotIt: () -> Unit,
    onCancel: () -> Unit,
    onOrderChoice: () -> Unit,
    onPickOrder: (String) -> Unit,
    onNewOrder: () -> Unit,
) {
    val shape = MaterialTheme.shapes.medium
    val border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    val body: @Composable () -> Unit = {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val picture = card.wish.thumbnail?.let { PlantPicture(it, null, null) }
            if (picture != null) {
                LocalPhoto(app.media, collection.space, picture, card.wish.title,
                    Modifier.size(64.dp), inRow = true)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(card.wish.title, style = MaterialTheme.typography.titleMedium,
                    fontStyle = if (card.wish.botanical != null) FontStyle.Italic else null)
                card.subtitle?.let { Meta(it) }
                val meta = listOfNotNull(
                    card.priorityLabel?.let {
                        stringResource(it.label)
                    },
                    card.foundAt,
                    card.price?.let { stringResource(R.string.wishes_wishlist_up_to, it) },
                    card.note,
                ).joinToString(" · ")
                if (meta.isNotEmpty()) Meta(meta)
                val anotherOf = card.have.anotherOf
                val have = when {
                    card.have.same > 0 -> pluralStringResource(
                        R.plurals.wishes_wish_have_same, card.have.same, card.have.same)
                    anotherOf != null ->
                        stringResource(R.string.wishes_wish_have_another, anotherOf)
                    else -> null
                }
                if (have != null) Meta(have)
                val onOrder = card.onOrder
                when {
                    choosing -> GotItChoice(pickingOrder, orderChoices, busy,
                        onOrderChoice, onCancel, onPickOrder, onNewOrder)
                    onOrder != null -> LinkButton(
                        onOrder.seller?.let { stringResource(R.string.wishes_wish_on_order_from, it) }
                            ?: stringResource(R.string.wishes_wish_on_an_order),
                        { onOpenOrder(onOrder.id) },
                    )
                    mayEdit -> LinkButton(stringResource(R.string.wishes_wishlist_got_it), onGotIt,
                        enabled = !busy,
                        modifier = Modifier.semantics {
                            contentDescription = resources.getString(
                                R.string.wishes_wishlist_got_it_label, card.wish.title)
                        })
                }
                if (mayEdit && failed) {
                    // The message makes the card taller, which can put it below the edge of the screen
                    val requester = remember { BringIntoViewRequester() }
                    Message(stringResource(R.string.act_save_failed), error = true,
                        modifier = Modifier.bringIntoViewRequester(requester))
                    LaunchedEffect(requester) { if (shouldBringIntoView()) requester.bringIntoView() }
                }
            }
        }
    }
    if (mayEdit) {
        Surface(onClick = onOpen, shape = shape, border = border) { body() }
    } else {
        Surface(shape = shape, border = border) { body() }
    }
}

/** The ways an open wish is got, and the orders on the way it can be put on when one is chosen. */
@Composable
private fun GotItChoice(
    pickingOrder: Boolean,
    orderChoices: List<WishOrderChoice>,
    busy: Boolean,
    onOrderChoice: () -> Unit,
    onCancel: () -> Unit,
    onPickOrder: (String) -> Unit,
    onNewOrder: () -> Unit,
) {
    val label = stringResource(R.string.wishes_wishlist_got_it_as)
    Column(Modifier.selectableGroup().semantics { contentDescription = label },
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Meta(label)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically) {
            LinkButton(stringResource(R.string.wishes_wish_on_an_order), onOrderChoice, enabled = !busy)
            LinkButton(stringResource(R.string.cancel), onCancel, enabled = !busy)
        }
        if (pickingOrder) {
            val picker = stringResource(R.string.wishes_wish_on_an_order)
            FlowRow(Modifier.selectableGroup().semantics { contentDescription = picker },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically) {
                for (order in orderChoices) {
                    val text = order.seller?.let { stringResource(R.string.wishes_wish_order_from, it) }
                        ?: stringResource(R.string.wishes_wish_on_an_order)
                    LinkButton(text, { onPickOrder(order.id) }, enabled = !busy)
                }
                LinkButton(stringResource(R.string.wishes_list_new), onNewOrder, enabled = !busy)
            }
        }
    }
}

/** A card for a got wish, with the date, a link to what it became and a way to put it back. */
@Composable
private fun GotWishCard(
    app: StiklingApplication,
    collection: CollectionView,
    card: WishCard,
    resources: android.content.res.Resources,
    dateFormat: DateTimeFormatter,
    mayEdit: Boolean,
    onOpen: (String) -> Unit,
    onEdit: () -> Unit,
    onPutBack: () -> Unit,
    busy: Boolean,
    failed: Boolean,
    shouldBringIntoView: () -> Boolean,
) {
    val shape = MaterialTheme.shapes.medium
    val border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    val body: @Composable () -> Unit = {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val picture = card.wish.thumbnail?.let { PlantPicture(it, null, null) }
            if (picture != null) {
                LocalPhoto(app.media, collection.space, picture, card.wish.title,
                    Modifier.size(64.dp), inRow = true)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(card.wish.title, style = MaterialTheme.typography.titleMedium,
                    fontStyle = if (card.wish.botanical != null) FontStyle.Italic else null)
                card.subtitle?.let { Meta(it) }
                card.wish.gotOn?.let { gotOn ->
                    val day = runCatching { LocalDate.parse(gotOn) }.getOrNull()
                    if (day != null) {
                        Meta(stringResource(R.string.wishes_wishlist_got_on,
                            day.toJavaLocalDate().format(dateFormat)))
                    }
                }
                val became = card.became
                if (became != null) {
                    val page = if (card.becamePlant) "plant:${became.id}" else "propagation:${became.id}"
                    val label = stringResource(
                        if (card.becamePlant) R.string.wishes_wishlist_see_plant
                        else R.string.wishes_wishlist_see_cutting)
                    LinkButton(label, { onOpen(page) },
                        Modifier.semantics {
                            contentDescription = resources.getString(
                                R.string.wishes_wishlist_see_label, became.name)
                        })
                }
                if (mayEdit) {
                    LinkButton(stringResource(R.string.wishes_wishlist_put_back),
                        onPutBack, enabled = !busy,
                        modifier = Modifier.semantics {
                            contentDescription = resources.getString(
                                R.string.wishes_wishlist_put_back_label, card.wish.title)
                        })
                    if (failed) {
                        // The message makes the card taller, which can put it below the edge of the screen
                        val requester = remember { BringIntoViewRequester() }
                        Message(stringResource(R.string.act_save_failed), error = true,
                            modifier = Modifier.bringIntoViewRequester(requester))
                        LaunchedEffect(requester) { if (shouldBringIntoView()) requester.bringIntoView() }
                    }
                }
            }
        }
    }
    if (mayEdit) {
        Surface(onClick = onEdit, shape = shape, border = border) { body() }
    } else {
        Surface(shape = shape, border = border) { body() }
    }
}

/** A plant or propagation the search found in the collection. A tap opens it. */
@Composable
private fun HaveRow(name: String, sub: String?, subItalic: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            if (sub != null) Meta(sub, italic = subItalic)
        }
    }
}
