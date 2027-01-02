package app.stikling.plants

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.crosses.BreedingPage
import app.stikling.crosses.LocalBreedingView
import app.stikling.crosses.LocalBreedingParentRecord
import app.stikling.crosses.LocalBreedingParentTitle
import app.stikling.crosses.followBreedingLink
import app.stikling.crosses.breedingPagePath
import app.stikling.crosses.pagesOfRemoved
import app.stikling.guides.GuideScreen
import app.stikling.guides.HelpActions
import app.stikling.guides.HelpTopicScreen
import app.stikling.sellers.SellersScreen
import app.stikling.supplies.SuppliesScreen
import app.stikling.core.shelves.ShelfBack
import app.stikling.EmptyPropagationList
import app.stikling.problems.BackButton
import app.stikling.compare.CompareVisit
import app.stikling.compare.LocalCompareVisit
import app.stikling.compare.CompareRoute
import app.stikling.compare.rememberCompareRoute
import androidx.compose.runtime.key
import app.stikling.CollectionView
import app.stikling.LeaveDialog
import app.stikling.quickadd.QuickAddScreen
import app.stikling.swap.SwapScreen
import app.stikling.catalogueprint.CatalogueScreen
import app.stikling.Loading
import app.stikling.R
import app.stikling.TransferPage
import app.stikling.watering.WaterRoute
import app.stikling.StiklingApplication
import app.stikling.maps.MapPageRoute
import app.stikling.maps.NativeMapPage
import app.stikling.problems.Pages
import app.stikling.problems.ProblemsRoute
import app.stikling.orders.OrderForm
import app.stikling.orders.OrderPage
import app.stikling.orders.ordersModel
import app.stikling.core.propagations.CuttingProfileField
import app.stikling.batchform.BatchFormRoute
import app.stikling.core.dictionary.DictionaryPage
import app.stikling.core.dictionary.dictionaryAt
import app.stikling.core.names.NameInUse
import app.stikling.dictionary.CollectionLists
import app.stikling.dictionary.CollectionScreen
import app.stikling.dictionary.DictionaryLinks
import app.stikling.dictionary.DictionaryRoute
import app.stikling.dictionary.NotFound
import app.stikling.dictionary.NameLinks
import app.stikling.dictionary.NameTitle
import app.stikling.dictionary.PlantNamesScreen
import app.stikling.LocalMenuLabel
import app.stikling.scan.ScanLabel
import app.stikling.numbers.NumbersResultsScreen
import app.stikling.labels.LabelSelectionHost
import app.stikling.labels.labelRouteIds
import app.stikling.labels.labelsPage
import app.stikling.CatalogueDestination
import app.stikling.plantform.KeepPage
import app.stikling.plantform.LocalOpenForms
import app.stikling.plantform.PlantFormRoute
import app.stikling.plantform.PlantFormSubject
import app.stikling.plantform.rememberOpenForms
import app.stikling.pots.PotsScreen
import app.stikling.stocktake.StocktakeScreen
import app.stikling.photos.AllPhotosScreen
import app.stikling.propagations.PropagationRoute
import android.net.Uri
import app.stikling.story.FamilyLinks
import app.stikling.story.PlantFamily
import app.stikling.story.PlantStoryPage
import app.stikling.story.SpotHistoryPage
import app.stikling.readings.RoomGrowLightsScreen
import app.stikling.readings.RoomReadingsScreen
import app.stikling.rooms.RoomsScreen
import app.stikling.shelves.ShelfPhotoScreen
import app.stikling.shelves.ShelfPhotosScreen
import app.stikling.week.WeekRoute
import app.stikling.watering.LocalWaterPlants
import app.stikling.wishes.WishFormRoute
import app.stikling.wishes.WishlistScreen
import app.stikling.wishes.WishFormSubject
import app.stikling.core.care.SubjectType
import kotlin.uuid.Uuid

/** The page for adding a plant. */
internal fun newPlantPage() = "new:|${Uuid.random()}"

/** The page for adding a plant that starts from its photos, as the web's plants/new?from=photos does. */
internal fun newPhotosPlantPage() = "newphotos:|${Uuid.random()}"

/** The page for adding an order, with [seller] filled in and [wish] put on it when they are given. */
internal fun newOrderPage(seller: String? = null, wish: String? = null) =
    "neworder:${seller.orEmpty()}|${wish?.let { "$it|" }.orEmpty()}${Uuid.random()}"

/** The page for starting a propagation. */
internal fun newBatchPage() = "newbatch:|${Uuid.random()}"

/** The page of the plants with one tag. */
internal fun tagPage(tag: String) = "tag:$tag"

/** The name to begin a new plant or wish with when it is about a page of the dictionary. A plant's own id has no "/" in it. */
private fun nameOfPage(about: String): NameInUse? = if ('/' !in about) null else when (val page = DictionaryPage.of(about)) {
    is DictionaryPage.Genus -> NameInUse(page.name, null, null)
    is DictionaryPage.Species -> NameInUse(page.genus, page.name, null)
    is DictionaryPage.Cultivar -> NameInUse(page.genus, page.species, page.name)
    else -> null
}

/** The page with every photo of the collection, as on the web. */
internal fun allPhotosPage() = "allphotos:"

/** The page of a plant, with one of its photos asked for from All photos. */
internal fun plantPageAtPhoto(plantId: String, photoId: String) = "plant:$plantId?photo=${Uri.encode(photoId)}"

/** The page of a plant, with one of its diary entries asked for, as from the lead-up of a problem. */
internal fun plantPageAtEntry(plantId: String, entryId: String) = "plant:$plantId?entry=${Uri.encode(entryId)}"

/** The page of a propagation, with one of its photos asked for from All photos. */
internal fun propagationPageAtPhoto(propagationId: String, photoId: String) = "propagation:$propagationId?photo=${Uri.encode(photoId)}"

/** The subject id of a page, and the photo or diary entry asked for on it, when there is one. */
internal data class PageAsk(val subject: String, val photo: String? = null, val entry: String? = null, val made: Boolean = false)

internal fun pageAsk(id: String): PageAsk {
    val at = id.indexOf('?')
    if (at < 0) return PageAsk(id)
    fun value(key: String) = id.substring(at + 1).split('&').firstOrNull { it.substringBefore('=') == key }
        ?.substringAfter('=', "")?.let { Uri.decode(it) }?.ifEmpty { null }
    return PageAsk(id.substring(0, at), photo = value("photo"), entry = value("entry"), made = value("made") == "true")
}

/** The subject id of a page, and the photo asked for from All photos, when there is one. */
internal fun pageAtPhoto(id: String): Pair<String, String?> = pageAsk(id).let { it.subject to it.photo }

/** The pages opened from a list or a search, the last one shown. Each is a kind and an id, like "plant:id". */
@Composable
internal fun OpenPages(
    app: StiklingApplication, view: CollectionView, pages: List<String>,
    /** Names what the first page goes back to. The ones on top of it only say back. */
    backLabel: Int,
    /** Where the figures on Your collection lead. */
    lists: CollectionLists? = null,
    quickAdded: (() -> Unit)? = null,
    show: (List<String>) -> Unit,
) {
    // A page keeps where it was read to and what was typed on it while another one is on top
    val holder = rememberSaveableStateHolder()
    val current = remember { mutableStateOf(pages) }
    current.value = pages
    val forms = rememberOpenForms(
        // A tag can have a "|" of its own, which starts no form. The form is the last part, after any seller or wish.
        current.value.filterNot { it.startsWith("tag:") }.map { it.substringAfterLast('|', "") }.filter { it.isNotEmpty() },
        top = "${current.value.size}|${current.value.lastOrNull()}",
    )
    // Popping/replacing a route, rather than a temporary Compose disposal, ends its private visit.
    val compareRoutes = mutableMapOf<Int, CompareRoute>()
    fun showNow(next: List<String>) {
        compareRoutes.forEach { (i, route) -> if (next.getOrNull(i) != current.value.getOrNull(i)) route.close() }
        current.value = next
        show(next)
    }
    fun close(replacement: String? = null) {
        val now = current.value
        val last = now.lastOrNull() ?: return
        holder.removeState("${now.size}|$last")
        forms.close("${now.size}|$last")
        val rest = now.dropLast(1)
        showNow(if (replacement == null) rest else rest + replacement)
    }
    val page = current.value.lastOrNull() ?: return
    val top = "${current.value.size}|$page"
    // The page whose form is asked about before it is drawn. When it is drawn it asks by itself.
    var asking by rememberSaveable { mutableStateOf<String?>(null) }
    val back = { if (forms.hasUndrawn()) asking = top else close() }
    BackHandler(onBack = back)
    if (asking == top) LeaveDialog(forms.hasPhotos(), stay = { asking = null }) {
        asking = null
        close()
    }
    val previousKind = current.value.dropLast(1).lastOrNull()?.substringBefore(':')
    val label = when {
        current.value.size == 1 -> backLabel
        previousKind == "scan-label" -> R.string.scan_title
        previousKind == "swap" -> R.string.offer_swaptitle
        previousKind == "compare" -> R.string.r7_transfer_compare_heading
        previousKind == "move" -> R.string.r7_transfer_moving_title
        previousKind == "place-after-move" -> R.string.r7_transfer_moving_placetitle
        previousKind in setOf("room-list", "room") && page.substringBefore(':') in setOf("move", "place-after-move") -> R.string.rooms_title
        else -> R.string.back
    }
    val open = { next: String -> showNow(current.value + next) }
    // Each form gets an id of its own, also when the same plant is edited again. A new plant keeps it as its own.
    val form = { kind: String, id: String -> open("$kind:$id|${Uuid.random()}") }
    val id = page.substringAfter(':')
    val caller = current.value.getOrNull(current.value.lastIndex - 1)
    val mapCaller = caller?.takeIf { it.startsWith("map:") }?.let { MapPageRoute.read(it).kind }
    // A detail may cover a comparison. Remove its private drafts only when that visit really leaves the stack.
    var compareVisit: CompareVisit? = null
    if (pages.any { it.substringBefore(':') == "compare" }) {
        val sync by app.sync.state.collectAsStateWithLifecycle()
        val active = sync.active?.takeIf { it.space == view.space }
        pages.forEachIndexed { index, route ->
            if (route.substringBefore(':') == "compare") key(index, route) {
                val handle = rememberCompareRoute()
                compareRoutes[index] = handle
                if (active != null) compareVisit = handle.visit(active)
            }
        }
    }
    CompositionLocalProvider(LocalOpenForms provides forms, LocalCompareVisit provides compareVisit, LocalBreedingView provides view, LocalOpenCross provides { crossId -> open("breeding:crosses/$crossId") }) { holder.KeepPage(top) {
        when (page.substringBefore(':')) {
            "move", "compare", "place-after-move", "plant-import", "cutting-import" ->
                TransferPage(page, view, when (label) {
                    R.string.plants_back -> R.string.plants
                    R.string.round_back_today_button -> R.string.today
                    else -> label
                }, back, open)
            "water" -> WaterRoute(app, view, id, label, back, open)
            "catalogue", "moving-catalogue" -> {
                val sync by app.sync.state.collectAsStateWithLifecycle()
                val active = sync.active?.takeIf { it.space == view.space }
                if (active == null) Loading(Modifier.padding(32.dp))
                else CatalogueScreen(view, active, id.ifBlank { null },
                    if (previousKind == "collection") R.string.collection_title else label,
                    back, { open(newPlantPage()) })
            }
            "swap" -> SwapScreen(view, label, back, open, lists?.plants ?: LocalWaterPlants.current)
            "quick-add" -> QuickAddScreen(view,
                if (previousKind == "new") R.string.plant_form_add else R.string.plants, back, if (id == "keep-form") back else quickAdded ?: back)
            "room-list" -> RoomsScreen(view, onBack = back, backLabel = label, openPage = open)
            "supplies" -> SuppliesScreen(view, back, initialPage = id, rootBackLabel = label)
            "stocktake" -> {
                val sync by app.sync.state.collectAsStateWithLifecycle()
                val active = sync.active?.takeIf { it.space == view.space }
                if (active == null) Loading(Modifier.padding(32.dp))
                else StocktakeScreen(view, active,
                    if (backLabel == R.string.round_back_today_button) R.string.today else R.string.plants,
                    back = back)
            }
            // Every photo of the collection; a tile opens the plant or cutting at that photo
            "allphotos" -> AllPhotosScreen(view, back) { kind, subjectId, photoId ->
                when (kind) {
                    SubjectType.Plant -> open(plantPageAtPhoto(subjectId, photoId))
                    SubjectType.Propagation -> open(propagationPageAtPhoto(subjectId, photoId))
                    else -> Unit
                }
            }
            "plant" -> {
                val ask = pageAsk(id)
                val plantId = ask.subject
                val photoId = ask.photo
                val sync by app.sync.state.collectAsStateWithLifecycle()
                // For a moment after a change of collection the two can differ
                val active = sync.active?.takeIf { it.space == view.space }
                if (active == null) Loading(Modifier.padding(32.dp))
                else PlantPageRoute(app, plantId, active, view.revision,
                    PlantLinks(back, label, { open("plant:$it") }, { open("room:$it") }, { open("propagation:$it") },
                        edit = { form("edit", plantId) }.takeIf { active.canEdit }, young = { form("new", plantId) }.takeIf { active.canEdit },
                        copyPlant = { form("copyplant", plantId) }.takeIf { active.canEdit },
                        propagate = { form("newbatch", plantId) }.takeIf { active.canEdit },
                        labels = { open(labelsPage(plants = plantId)) },
                        breeding = { open("breeding:$it") },
                        story = { open("story:$plantId") }, family = { open("family:$plantId") },
                        roomMap = { room -> open(MapPageRoute.forSubject(room, plantId, cutting = false)) },
                        names = NameLinks(view, open), flowering = { open("flowering:") }, mentionPage = open),
                    openPhoto = photoId, openEntry = ask.entry)
            }
            "flowering" -> {
                val sync by app.sync.state.collectAsStateWithLifecycle()
                val active = sync.active?.takeIf { it.space == view.space }
                if (active == null) Loading(Modifier.padding(32.dp))
                else WeekRoute(view, active, flowers = true, visit = page, back = back, help = { open("help:care/flowering") })
            }
            // A topic of Help and the question in it. Only the front page of Help leads to the list of guides and to a
            // report, and the links to pages in the menu are left out here.
            "help" -> HelpTopicScreen(id.substringBefore('/'), id.substringAfter('/', "").ifEmpty { null }, stringResource(label), back,
                HelpActions(topic = { topic, entry -> open("help:$topic/${entry.orEmpty()}") }, guide = { open("guide:$it") },
                    guides = {}, report = {}, page = { null }))
            "guide" -> GuideScreen(id, stringResource(label), back) { open("guide:$it") }
            "story" -> PlantStoryPage(view, id, back)
            "family" -> {
                // A related tree returns to the previous tree, not to the newly focused plant.
                // Escape the display name so a separator in a nickname cannot turn this into a form route.
                val parent = id.substringAfter('?', "").takeIf { it.isNotEmpty() }?.let { Uri.decode(it) }
                PlantFamily(view, id.substringBefore('?'), FamilyLinks(
                    back, { open("family:$it") }, { open("plant:$it") }, { open("propagation:$it") },
                    LocalOpenCross.current, { form("newbatch", it) }, { form("edit", it) },
                    relatedFamily = { related, from -> open("family:$related?${Uri.encode(from)}") },
                ), backLabel = parent?.let { stringResource(R.string.plant_story_family_title_of, it) })
            }
            "spot-history" -> SpotHistoryPage(view, id, back) { open("plant:$it") }
            // "edit" with the plant, or "new" with its parent when it has one
            "edit", "new", "newphotos", "copyplant", "inboxplant", "wishplant" -> {
                val (about, formId) = id.split('|', limit = 2)
                val sync by app.sync.state.collectAsStateWithLifecycle()
                val active = sync.active?.takeIf { it.space == view.space }
                val isNew = !page.startsWith("edit:")
                val subject = if (page.startsWith("copyplant:")) PlantFormSubject(formId, true, copyOf = about)
                    else if (page.startsWith("inboxplant:")) PlantFormSubject(formId, true, inbox = about.split(','))
                    else if (page.startsWith("wishplant:")) PlantFormSubject(formId, true, wishId = about)
                    else if (page.startsWith("newphotos:")) PlantFormSubject(formId, true, startsFromPhotos = true)
                    else if (isNew) nameOfPage(about).let { PlantFormSubject(formId, true, about.ifEmpty { null }.takeIf { _ -> it == null }, name = it) }
                    else PlantFormSubject(about, false)
                if (active == null) Loading(Modifier.padding(32.dp))
                else PlantFormRoute(app, subject, formId, active, view.revision, label, openFeeds = { open("feeds:") },
                    startCutting = { parent -> form("newbatch", parent) },
                    quickAdd = if (page.startsWith("new:") && about.isEmpty() && !subject.startsFromPhotos)
                        ({ keep -> open(if (keep) "quick-add:keep-form" else "quick-add:") }) else null,
                    importPlants = if (page.startsWith("new:") && about.isEmpty() && !subject.startsFromPhotos) ({ open("plant-import:") }) else null,
                    leave = back, saved = {
                    // A new plant is shown where its form was
                    close(if (isNew) "plant:$formId" else null)
                })
            }
            // With "|unpack" the box is opened at once
            "order" -> {
                val sync by app.sync.state.collectAsStateWithLifecycle()
                val active = sync.active?.takeIf { it.space == view.space }
                val orderId = id.substringBefore('|')
                if (active == null) Loading(Modifier.padding(32.dp))
                else OrderPage(ordersModel(app, active, view.revision), orderId, id.endsWith("|unpack"), label, back, open) { form("editorder", orderId) }
            }
            "editorder", "neworder" -> {
                val parts = id.split('|')
                val about = parts.first()
                val formId = parts.last()
                val sync by app.sync.state.collectAsStateWithLifecycle()
                val active = sync.active?.takeIf { it.space == view.space }
                if (active == null) Loading(Modifier.padding(32.dp))
                else {
                    // A new order can have a seller and an optional wish before the form id.
                    val isNew = page.startsWith("neworder:")
                    val given = about.ifEmpty { null }
                    val wish = if (isNew && parts.size > 2) parts[1].ifEmpty { null } else null
                    OrderForm(ordersModel(app, active, view.revision), given.takeUnless { isNew }, formId, label, leave = back, saved = { saved ->
                        close(if (isNew) "order:$saved" else null)
                    }, deleted = {
                        close()
                        // The page of the deleted order goes too
                        if (current.value.lastOrNull()?.startsWith("order:$about") == true) close()
                    }, open = open, seller = given.takeIf { isNew }, wish = wish)
                }
            }
            // The same for a propagation
            "editbatch", "newbatch", "sow", "inboxbatch", "wishbatch" -> {
                val parts = id.split('|', limit = 3)
                val (about, formId) = parts
                val sync by app.sync.state.collectAsStateWithLifecycle()
                val active = sync.active?.takeIf { it.space == view.space }
                val isNew = !page.startsWith("editbatch:")
                val subject = when {
                    page.startsWith("inboxbatch:") -> PlantFormSubject(formId, true, inbox = about.split(','))
                    page.startsWith("wishbatch:") -> PlantFormSubject(formId, true, wishId = about)
                    page.startsWith("sow:") -> PlantFormSubject(formId, true, lotId = about)
                    isNew -> PlantFormSubject(formId, true, about.ifEmpty { null })
                    else -> PlantFormSubject(about, false)
                }
                if (active == null) Loading(Modifier.padding(32.dp))
                else BatchFormRoute(app, subject, formId, active, view.revision, label, startAtWater = !isNew && parts.getOrNull(2) == "water",
                    milestone = CuttingProfileField.entries.firstOrNull { !isNew && it.route == parts.getOrNull(2) },
                    leave = back, saved = {
                    if (current.value.lastOrNull() == page) close(if (isNew) "propagation:$formId?made=true" else null)
                }, addPlant = { parent -> form("new", parent.orEmpty()) })
            }
            "batch-seller" -> SellersScreen(view, back, fromSupplies = false, initialSeller = id, detailBackLabel = label)
            "order-seller", "breedingSeller" -> SellersScreen(view, back, fromSupplies = false, initialSeller = id,
                detailBackLabel = if (page.startsWith("order-seller:")) R.string.orders_form_the_order else R.string.breeding_nav_seed_lot)
            "breeding" -> {
                val sync by app.sync.state.collectAsStateWithLifecycle()
                val active = sync.active?.takeIf { it.space == view.space }
                val route = breedingPagePath(id)
                if (active == null) Loading(Modifier.padding(32.dp))
                else if (route != null) {
                    // More, Propagate and a plant each keep their own origin and scroll position.
                    val rootTitle = if (current.value.size == 1) LocalBreedingParentTitle.current ?:
                        backLabel.takeUnless { it == R.string.back }?.let { stringResource(it) } else null
                    val previousPage = current.value.dropLast(1).lastOrNull()
                    CompositionLocalProvider(LocalBreedingParentTitle provides rootTitle, LocalBreedingParentRecord provides previousPage) {
                        BreedingPage(app, active, view.revision, route, onOpen = { href ->
                            if (current.value.lastOrNull() == page)
                                followBreedingLink(id, href, { Uuid.random().toString() }, open, { close(it) }, previousPage)
                        }, onBack = back, onRemoved = {
                            // Its own page would only say that it is gone
                            repeat(pagesOfRemoved(current.value, id)) { close() }
                        })
                    }
                }
            }
            "collector-code" -> {
                val sync by app.sync.state.collectAsStateWithLifecycle()
                if (sync.active?.space != view.space) Loading(Modifier.padding(32.dp))
                else PlantsScreen(app, view, initialCode = Uri.decode(id), backToPlace = back)
            }
            "tag" -> TaggedPlants(app, view, id, label, back) { open("plant:$it") }
            "dictionary", "collection" -> {
                val sync by app.sync.state.collectAsStateWithLifecycle()
                val active = sync.active?.takeIf { it.space == view.space }
                if (active == null) Loading(Modifier.padding(32.dp))
                else if (page.startsWith("collection:")) CollectionScreen(app, active, view, stringResource(label), back, open,
                    addPlant = { open(newPlantPage()) }.takeIf { active.canEdit }, lists = lists ?: CollectionLists(
                        { open("collection-plants:") }, { open("collection-propagations:") }))
                else dictionaryAt(id).let { (target, ask) ->
                    val links = DictionaryLinks(back, stringResource(label), open, form)
                    if (target == DictionaryPage.Index && id.substringBefore('?').startsWith("group/"))
                        NotFound(links) { links.page(DictionaryPage.Index) }
                    else DictionaryRoute(target, view, active, links, ask)
                }
            }
            "plant-names" -> PlantNamesScreen(app, view, stringResource(label), back)
            // The figures and bars lead to the actual lists, not read-only copies of their rows.
            "collection-plants", "genus-plants", "room-plants", "plants-at" -> {
                val sync by app.sync.state.collectAsStateWithLifecycle()
                val kind = page.substringBefore(':')
                if (sync.active?.space != view.space) Loading(Modifier.padding(32.dp))
                else PlantsScreen(app, view, backToPlace = back, collectionBack = kind != "plants-at",
                    initialPlace = id.takeIf { kind == "room-plants" || kind == "plants-at" },
                    initialGenus = Uri.decode(id).takeIf { kind == "genus-plants" })
            }
            "collection-propagations" -> {
                PropagationRoute(view, listBack = { BackButton(stringResource(R.string.collection_title), back) },
                    empty = { add, openImport -> EmptyPropagationList(add, openImport) })
            }
            "scan-label" -> CompositionLocalProvider(LocalMenuLabel provides label) {
                ScanLabel(app, view, back, open)
            }
            "results" -> NumbersResultsScreen(view, onBack = back, onPropagate = back.takeIf { label == R.string.propagate }, onAddPlant = { open(newPlantPage()) }, onAddBatch = { open(newBatchPage()) })
            "map", "mapcase" -> {
                val sync by app.sync.state.collectAsStateWithLifecycle()
                val active = sync.active?.takeIf { it.space == view.space }
                if (active == null) Loading(Modifier.padding(32.dp))
                else if (page.startsWith("mapcase:")) ProblemsRoute(Pages.case(id), active, view, back)
                else NativeMapPage(MapPageRoute.read(page), active, view.revision, back, open) { close(it) }
            }
            "rooms" -> RoomsScreen(view, back, backLabel = label, openPage = open, mapCaller = mapCaller)
            "room" -> RoomsScreen(view, back, initialPlaceId = id, backLabel = label, openPage = open, mapCaller = mapCaller)
            "readings" -> RoomReadingsScreen(view, id, back)
            "lights" -> RoomGrowLightsScreen(view, id, back)
            "shelf" -> ShelfPhotosScreen(view, back, { photoId, marking ->
                open((if (marking) "shelfphoto-mark" else "shelfphoto") + ":$photoId")
            }, placeFilter = id.ifEmpty { null },
                // From a room its own name is said, which the list of plants is not
                backLabel = label.takeIf { it == R.string.plants_back || it == R.string.supplies_supplies_back_to_supplies })
            "shelfphoto", "shelfphoto-mark" -> {
                val marking = page.startsWith("shelfphoto-mark:")
                val focus = id.substringAfter('?', "")
                val type = when (focus.substringBefore('=')) {
                    "Plant" -> SubjectType.Plant
                    "Propagation" -> SubjectType.Propagation
                    else -> null
                }
                val fromRoom = focus == "from-room" || focus.startsWith("from-room=")
                val roomCaller = focus.substringAfter("from-room=", "").takeIf { fromRoom }
                fun shelfList() { if (caller?.startsWith("shelf:")==true) back() else close("shelf:") }
                ShelfPhotoScreen(view, id.substringBefore('?'), onBack = { destination ->
                    when (destination) {
                        ShelfBack.List -> shelfList()
                        is ShelfBack.Room -> if (destination.id==roomCaller || caller=="room:${destination.id}") back()
                            else close("room:${destination.id}")
                        is ShelfBack.Subject -> {
                            val route=(if (destination.item.kind==SubjectType.Plant) "plant:" else "propagation:")+destination.item.id
                            if (caller?.substringBefore('?')==route) back() else close(route)
                        }
                    }
                }, openSubject = { subject ->
                    if (subject.kind == SubjectType.Plant) open("plant:${subject.id}")
                    else open("propagation:${subject.id}")
                }, marking = marking, markSubject = focus.substringAfter('=', "").takeIf { type != null }, markType = type,
                    fromRoom = fromRoom, openList = ::shelfList)
            }
            // For someone who can't edit a wish, who gets the list in place of its form
            "wishlist" -> WishlistScreen(view, back, backLabel = label, startSearch = id)
            "soil-mixes" -> CatalogueDestination.Soil.Open(view, label, id, back)
            "products" -> CatalogueDestination.Products.Open(view, label, id, back)
            "feeds" -> CatalogueDestination.Feeds.Open(view,
                if (current.value.getOrNull(current.value.lastIndex - 1)?.startsWith("edit:") == true) R.string.plant_form_edit else label,
                id.ifBlank { null }, back)
            "treatment-recipes" -> CatalogueDestination.Recipes.Open(view, label, id, back)
            "pot" -> PotsScreen(view, back, shownId = id)
            // "wish-edit" with the wish, or "wish-new" for a new one with the id its photos wait for
            "wish-edit", "wish-new" -> {
                val (about, formId) = id.split('|', limit = 2)
                val sync by app.sync.state.collectAsStateWithLifecycle()
                val active = sync.active?.takeIf { it.space == view.space }
                val isNew = page.startsWith("wish-new:")
                val subject = if (isNew) WishFormSubject(formId, true, nameOfPage(about)) else WishFormSubject(about, false)
                if (active == null) Loading(Modifier.padding(32.dp))
                else WishFormRoute(app, subject, formId, active, view.revision, label, leave = back, saved = { close() }, openPlant = { open("plant:$it") })
            }
            // The labels for picked plants or cuttings, in place of what opened them
            "labels" -> {
                val (plants, cuttings) = labelRouteIds(page)
                LabelSelectionHost(view, plants, cuttings, close = back)
            }
            // A cutting opened from All photos, at the photo its tile showed
            "propagation" -> {
                val ask = pageAsk(id)
                // Replace rather than push on dismissal: ordinary visits and a restored back stack
                // must never resurrect the creation receipt after it was closed.
                val dismissMade: (() -> Unit)? = if (!ask.made) null else ({
                    if (current.value.lastOrNull() == page) close("propagation:${ask.subject}")
                })
                PropagationRoute(view, start = ask.subject, startPhoto = ask.photo, dismissMade = dismissMade, onBack = back, backLabel = label, openPlant = { open("plant:$it") }, edit = { form("editbatch", it) }, openMention = open) { _, _ ->
                    Text(stringResource(R.string.prop_det_not_found), Modifier.padding(16.dp))
                }
            }
            else -> PropagationRoute(view, start = id, onBack = back, backLabel = label, openPlant = { open("plant:$it") }, edit = { form("editbatch", it) }, openMention = open) { _, _ ->
                Text(stringResource(R.string.prop_det_not_found), Modifier.padding(16.dp))
            }
        }
    } }
}
