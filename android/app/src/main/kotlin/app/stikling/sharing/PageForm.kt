package app.stikling.sharing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.stikling.Announced
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.plantform.RadioRow
import app.stikling.plantform.TextBox
import app.stikling.rooms.Hint
import app.stikling.rooms.LinkButton
import app.stikling.rooms.MainButton
import app.stikling.settings.OneOf
import app.stikling.settings.SettingSwitch
import kotlinx.serialization.json.Json
import androidx.compose.runtime.saveable.Saver
import app.stikling.problems.PrimaryButton

/** Why a name can't be used. */
internal enum class NameProblem { TooShort, TooLong, Characters, Hyphens, Reserved }

/** The layout values as the server writes them. */
internal object PageLayouts {
    const val Shelves = "Shelves"
    const val LongPage = "LongPage"
    const val PhotoWall = "PhotoWall"
}

/** The order values as the server writes them. */
internal object PageOrders {
    const val Newest = "Newest"
    const val Name = "Name"
}

/** The filter kind values as the server writes them. */
internal object FilterKinds {
    const val Genus = "Genus"
    const val Tag = "Tag"
    const val Swap = "Swap"
}

/** The limits and checks the server and the app both follow, ported from PublicPageRules and ShareLinkRules. */
internal object PublicPageRules {
    const val MaxTitleLength = 80
    const val MaxLineLength = 200
    const val MinNameLength = 3
    const val MaxNameLength = 30
    const val MaxContactLength = 200

    private val Reserved = setOf(
        "admin", "administrator", "support", "help", "about", "api", "app", "www", "share", "s", "static",
        "assets", "photos", "plants", "cuttings", "swap", "wishlist", "sitemap", "robots", "login", "signin",
        "sign-in", "signup", "sign-up", "account", "settings", "privacy", "terms", "security", "official",
        "team", "staff", "moderator", "mod", "root", "system", "null", "undefined", "contact", "abuse",
        "report", "mail", "email", "status", "blog", "news", "docs", "dev", "test",
    )

    /** The text without spaces around it, or null when nothing is left. */
    fun clean(text: String?): String? {
        val trimmed = text?.trim()
        return if (trimmed.isNullOrEmpty()) null else trimmed
    }

    /** The name trimmed, in lower case and without a leading @, or null when nothing is left. */
    fun normalizeName(name: String?): String? {
        var trimmed = name?.trim()?.lowercase() ?: return null
        if (trimmed.startsWith('@')) trimmed = trimmed.substring(1).trim()
        return if (trimmed.isEmpty()) null else trimmed
    }

    /** Null when the (normalized) name can be used, else what is wrong with it. */
    fun checkName(normalized: String): NameProblem? {
        if (normalized.length < MinNameLength) return NameProblem.TooShort
        if (normalized.length > MaxNameLength) return NameProblem.TooLong
        if (!normalized.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }) return NameProblem.Characters
        if (normalized.startsWith('-') || normalized.endsWith('-') || normalized.contains("--")) return NameProblem.Hyphens
        if (normalized.startsWith("stikling") || normalized in Reserved) return NameProblem.Reserved
        return null
    }

    /** Whether a contact is something a visitor can use: an https link with a host, or an email address. */
    fun isContact(contact: String): Boolean {
        if (contact.isEmpty() || contact.length > MaxContactLength) return false
        if (contact.any { it.isWhitespace() || it.isISOControl() }) return false
        if (contact.startsWith("https://", ignoreCase = true)) {
            return try {
                val uri = java.net.URI(contact)
                uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrEmpty()
            } catch (_: Exception) {
                false
            }
        }
        return isEmailAddress(contact)
    }

    // The characters an address may have before the @ besides letters and digits.
    private const val LocalPartSymbols = ".!$'*+-/=^_`{|}~"

    private fun isEmailAddress(contact: String): Boolean {
        val at = contact.indexOf('@')
        if (at <= 0 || at != contact.lastIndexOf('@')) return false
        val local = contact.substring(0, at)
        val domain = contact.substring(at + 1)
        if (!local.all { it.isLetterOrDigit() || LocalPartSymbols.contains(it) }) return false
        val labels = domain.split('.')
        return labels.size >= 2 && labels.all { label ->
            label.isNotEmpty() && !label.startsWith('-') && !label.endsWith('-') &&
                label.all { it.isLetterOrDigit() || it == '-' }
        }
    }
}

/** This page with the settings from the form. Its name, address and language stay the server's. */
internal fun PublicPage.withSettings(draft: PublicPage) = copy(
    title = PublicPageRules.clean(draft.title), line = PublicPageRules.clean(draft.line),
    layout = draft.layout, order = draft.order, showPropagations = draft.showPropagations,
    showSwap = draft.showSwap, showWishlist = draft.showWishlist, showStories = draft.showStories,
    searchable = draft.searchable, swapRequests = draft.swapRequests,
    swapContact = if (draft.swapRequests) PublicPageRules.clean(draft.swapContact) else swapContact,
)

/** The form for this newer page: what was changed in [draft] since [from] stays, and the rest follows the page. */
internal fun PublicPage.keepingEdits(from: PublicPage, draft: PublicPage): PublicPage {
    val page = this
    fun <T> pick(of: (PublicPage) -> T): T = if (of(draft) == of(from)) of(page) else of(draft)
    fun words(of: (PublicPage) -> String?): String? =
        if (PublicPageRules.clean(of(draft)) == PublicPageRules.clean(of(from))) of(page) else of(draft)
    return copy(
        title = words { it.title }, line = words { it.line }, layout = pick { it.layout }, order = pick { it.order },
        showPropagations = pick { it.showPropagations }, showSwap = pick { it.showSwap },
        showWishlist = pick { it.showWishlist }, showStories = pick { it.showStories },
        searchable = pick { it.searchable }, swapRequests = pick { it.swapRequests },
        swapContact = words { it.swapContact },
    )
}

/** Whether a filter kind has cuttings to show. A tag is only on plants, so a tag page has none. */
internal fun PageFilter.hasCuttings(): Boolean = kind != FilterKinds.Tag

/**
 * The settings of an existing public page, for someone who can edit the collection. The page itself lives on
 * the server, so every change goes there through [onSave]; the name goes through [onName], which is saved
 * separately. The caller puts this in a scrollable column and handles server calls, busy state, failures,
 * links, turning the page off and navigation.
 */
@Composable
internal fun PageForm(page: PublicPage, onSave: (PublicPage) -> Unit, onName: (String?) -> Unit) {
    val saver = Saver<PublicPage, String>({ Json.encodeToString(it) }, { Json.decodeFromString(it) })
    var draft by rememberSaveable(page.id, stateSaver = saver) { mutableStateOf(page) }
    // The page the draft was last compared with. Saving the name or another device can change it.
    var base by rememberSaveable(page.id, stateSaver = saver) { mutableStateOf(page) }
    if (base != page) {
        draft = page.keepingEdits(base, draft)
        base = page
    }
    val update: (PublicPage) -> Unit = { draft = it }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        if (page.filter == null) NameSection(page, onName)
        TextBox(draft.title.orEmpty(), { update(draft.copy(title = it.take(80))) },
            stringResource(R.string.page_form_title_label), example = stringResource(R.string.page_form_title_placeholder))
        TextBox(draft.line.orEmpty(), { update(draft.copy(line = it.take(200))) },
            stringResource(R.string.page_form_line_label), example = stringResource(R.string.page_form_line_placeholder))
        LookSection(draft, update)
        OnPageSection(draft, update)
        val contact = PublicPageRules.clean(draft.swapContact)
        val invalid = draft.swapRequests && (contact == null || !PublicPageRules.isContact(contact))
        if (page.filter == null) {
            SettingSwitch(R.string.page_form_swap_requests, R.string.page_form_swap_requests_hint, draft.swapRequests) {
                update(draft.copy(swapRequests = it))
            }
            if (draft.swapRequests) TextBox(draft.swapContact.orEmpty(),
                { update(draft.copy(swapContact = it.take(200))) }, stringResource(R.string.page_form_contact_label),
                example = stringResource(R.string.page_form_contact_placeholder), keyboard = KeyboardType.Email,
                capitals = KeyboardCapitalization.None, correct = false,
                error = if (invalid) stringResource(R.string.page_form_contact_invalid) else null)
        }
        SearchSection(draft, update)
        PrimaryButton(stringResource(R.string.page_form_apply), !invalid && page.withSettings(draft) != page, {
            onSave(page.withSettings(draft))
        })
    }
}

/** The page's own name, saved on its own with an explicit confirmation, as on the web. */
@Composable
private fun NameSection(page: PublicPage, onName: (String?) -> Unit) {
    var editing by rememberSaveable(page.id) { mutableStateOf(false) }
    var confirmingRemove by rememberSaveable(page.id) { mutableStateOf(false) }
    var nameText by rememberSaveable(page.id) { mutableStateOf("") }
    var shownName by rememberSaveable(page.id) { mutableStateOf(page.name) }
    if (shownName != page.name) {
        shownName = page.name
        confirmingRemove = false
        // The typed name was saved. Another name can come from another device, and then the typing stays.
        if (PublicPageRules.normalizeName(nameText) == page.name) editing = false
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.page_form_name_heading), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge)

        when {
            editing -> {
                val normalized = PublicPageRules.normalizeName(nameText)
                val problem = normalized?.let { PublicPageRules.checkName(it) }
                Text(
                    stringResource(R.string.page_form_name_prefix, namePrefix(page)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextBox(
                    nameText,
                    { nameText = it.take(PublicPageRules.MaxNameLength + 1) },
                    stringResource(R.string.page_form_name_label),
                    help = stringResource(R.string.page_form_name_hint),
                    error = problem?.let { nameProblemWords(it) },
                    correct = false,
                    capitals = KeyboardCapitalization.None,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MainButton(
                        stringResource(R.string.page_form_save),
                        {
                            if (normalized != null && problem == null && normalized != page.name) {
                                onName(normalized)
                            }
                        },
                        enabled = normalized != null && problem == null && normalized != page.name,
                    )
                    LinkButton(stringResource(R.string.cancel), { editing = false })
                }
            }

            confirmingRemove -> {
                Announced {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.page_form_remove_name_confirm, page.name ?: ""),
                            color = MaterialTheme.colorScheme.error,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlineButton(
                                onClick = { onName(null); confirmingRemove = false },
                                color = MaterialTheme.colorScheme.error,
                            ) {
                                Text(stringResource(R.string.page_form_remove_name))
                            }
                            LinkButton(stringResource(R.string.cancel), { confirmingRemove = false })
                        }
                    }
                }
            }

            else -> {
                if (page.name != null) {
                    Text("@${page.name}", style = MaterialTheme.typography.bodyLarge)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlineButton(
                        stringResource(
                            if (page.name == null) R.string.page_form_pick_name
                            else R.string.page_form_change_name,
                        ),
                        {
                            nameText = page.name ?: ""
                            editing = true
                        },
                    )
                    if (page.name != null) {
                        LinkButton(stringResource(R.string.page_form_remove_name), { confirmingRemove = true })
                    }
                }
            }
        }
    }
}

/** How the front of the page is laid out, and the order the plants and cuttings come in. */
@Composable
private fun LookSection(page: PublicPage, onSave: (PublicPage) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.page_form_look_heading), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge)

        Text(stringResource(R.string.page_form_layout_label), style = MaterialTheme.typography.labelLarge)
        val layouts = listOf(
            Triple(PageLayouts.Shelves, R.string.page_form_layout_shelves, R.string.page_form_layout_shelves_hint),
            Triple(PageLayouts.LongPage, R.string.page_form_layout_long_page, R.string.page_form_layout_long_page_hint),
            Triple(PageLayouts.PhotoWall, R.string.page_form_layout_photo_wall, R.string.page_form_layout_photo_wall_hint),
        )
        for ((value, name, hint) in layouts) {
            RadioRow(
                stringResource(name),
                page.layout == value,
                stringResource(hint),
            ) {
                if (page.layout != value) onSave(page.copy(layout = value))
            }
        }

        OneOf(
            stringResource(R.string.page_form_order_label),
            listOf(
                PageOrders.Newest to stringResource(R.string.page_form_order_newest),
                PageOrders.Name to stringResource(R.string.page_form_order_name),
            ),
            page.order,
        ) { picked ->
            if (page.order != picked) onSave(page.copy(order = picked))
        }
    }
}

/** What parts of the collection the page shows. */
@Composable
private fun OnPageSection(page: PublicPage, onSave: (PublicPage) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.page_form_on_page_heading), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge)

        val filter = page.filter
        if (filter == null) {
            SettingSwitch(
                R.string.page_form_show_cuttings,
                R.string.page_form_show_cuttings_hint,
                page.showPropagations,
            ) { on -> if (page.showPropagations != on) onSave(page.copy(showPropagations = on)) }
            SettingSwitch(
                R.string.page_form_show_stories,
                R.string.page_form_show_stories_hint,
                page.showStories,
            ) { on -> if (page.showStories != on) onSave(page.copy(showStories = on)) }
            SettingSwitch(
                R.string.page_form_show_swap,
                R.string.page_form_show_swap_hint,
                page.showSwap,
            ) { on -> if (page.showSwap != on) onSave(page.copy(showSwap = on)) }
            SettingSwitch(
                R.string.page_form_show_wishlist,
                R.string.page_form_show_wishlist_hint,
                page.showWishlist,
            ) { on -> if (page.showWishlist != on) onSave(page.copy(showWishlist = on)) }
        } else {
            if (filter.hasCuttings()) {
                SettingSwitch(
                    R.string.page_form_show_cuttings,
                    if (filter.kind == FilterKinds.Swap) R.string.page_form_part_swap_cuttings_hint
                    else R.string.page_form_part_genus_cuttings_hint,
                    page.showPropagations,
                ) { on -> if (page.showPropagations != on) onSave(page.copy(showPropagations = on)) }
            }
            SettingSwitch(
                R.string.page_form_show_stories,
                R.string.page_form_show_stories_hint,
                page.showStories,
            ) { on -> if (page.showStories != on) onSave(page.copy(showStories = on)) }
            Hint(stringResource(R.string.page_form_part_hidden_hint))
        }
    }
}

/** Whether search engines may list the page. */
@Composable
private fun SearchSection(page: PublicPage, onSave: (PublicPage) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.page_form_search_heading), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleLarge)
        SettingSwitch(
            R.string.page_form_search_switch,
            R.string.page_form_search_hint,
            page.searchable,
        ) { on -> if (page.searchable != on) onSave(page.copy(searchable = on)) }
    }
}

/** The part of the address in front of the name, like share.stikling.app/@ */
private fun namePrefix(page: PublicPage): String {
    return try {
        val uri = java.net.URI(page.url)
        "${uri.authority}/@"
    } catch (_: Exception) {
        "@"
    }
}

@Composable
private fun nameProblemWords(problem: NameProblem): String = when (problem) {
    NameProblem.TooShort -> stringResource(R.string.page_form_name_too_short, PublicPageRules.MinNameLength)
    NameProblem.TooLong -> stringResource(R.string.page_form_name_too_long, PublicPageRules.MaxNameLength)
    NameProblem.Characters -> stringResource(R.string.page_form_name_characters)
    NameProblem.Hyphens -> stringResource(R.string.page_form_name_hyphens)
    NameProblem.Reserved -> stringResource(R.string.page_form_name_reserved)
}
