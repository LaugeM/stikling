package app.stikling.numbers

import android.content.res.Resources
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.stikling.CollectionView
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.core.model.GrowingMedium
import app.stikling.core.stats.*
import app.stikling.plants.DiaryText
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toJavaLocalDate

internal class AndroidYearWords(private val resources: Resources, private val language: String, private val dates: DiaryText) : StatsWords {
    override fun text(resource: String, vararg args: Any) = resources.getString(yearTexts.getValue(resource), *args)
    override fun plural(resource: String, count: Int, vararg args: Any) =
        resources.getQuantityString(yearPlurals.getValue(resource), count, *args)
    override fun medium(code: Int) = GrowingMedium.entries.getOrNull(code)?.let(dates::medium) ?: code.toString()
    override fun date(day: LocalDate, pattern: String): String =
        day.toJavaLocalDate().format(DateTimeFormatter.ofPattern(pattern, Locale.forLanguageTag(language)))
}

/** These native cards show words and figures, not the web photo/collage export. Don’t announce a picture that isn’t here. */
internal fun YearCardWords.spokenForTextCard(): String = when {
    id == "most-photographed" || id == "collage" || (id == "quickest-to-root" && figures.isEmpty()) ->
        listOfNotNull(heading, title, line).distinct().joinToString(". ")
    else -> spoken
}

/** Entry for More > Numbers > plant year. Supplied create actions are only shown to an editor. */
@Composable
internal fun NumbersYearScreen(view: CollectionView, onBack: () -> Unit, onToday: (() -> Unit)? = null,
    onAddPlant: () -> Unit, initialYear: Int? = null) {
    NumbersRoute(view, NumbersPage.Year, { onToday?.invoke() }, onBack, onAddPlant, {},
        namedParent = { if (onToday == null) null else R.string.today }, initialYear = initialYear)
}

@Composable
internal fun YearBody(page: YearPage, today: LocalDate, language: String, dates: DiaryText, pick: (Int) -> Unit,
    back: () -> Unit, openPlant: (String) -> Unit, addPlant: (() -> Unit)?, media: YearMediaAccess? = null,
    saveController: YearSaveController? = null, backLabel: Int = R.string.today, todayShortcut: (() -> Unit)? = null,
    revision: Long? = null, photoRevision: Long = 0) {
    val res = LocalContext.current.resources
    val cards = remember(page, language) { page.words(AndroidYearWords(res, language, dates)) }
    var index by rememberSaveable(page.year) { mutableIntStateOf(0) }
    val controller = saveController ?: if (media!=null) rememberYearSaveController(media.currentOwnerIdentity(), revision) else null
    if (cards.isEmpty()) SideEffect { controller?.unavailable?.invoke() }
    val shown = index.coerceIn(0, (cards.size - 1).coerceAtLeast(0))
    LaunchedEffect(cards.size) { if (index != shown) index = shown }
    NumbersBody(backLabel, back, stringResource(R.string.plant_stats_year_heading, page.year)) {
        if (cards.isEmpty()) Muted(stringResource(R.string.plant_stats_year_nothing, page.year))
        else Muted(stringResource(R.string.plant_stats_year_cards_label, page.year), Modifier.semantics { heading() })
        if (todayShortcut != null) OutlineButton(stringResource(R.string.today), todayShortcut)
        YearPicker(page.years, page.year, today.year, pick)
        if (cards.isEmpty()) {
            Panel {
                Muted(stringResource(R.string.plant_stats_year_nothing_hint))
                if (addPlant != null) PrimaryButton(stringResource(R.string.plant_stats_year_add_plant), true, addPlant)
            }
        } else {
            val card = cards[shown]
            val growth = page.grown
            val photoDates = if (card.id == "grown" && growth != null && card.before != null && card.after != null)
                stringResource(R.string.numbers_photo_dates, card.before!!, card.after!!, growth.days) else null
            val spoken = if (photoDates == null) card.spokenForTextCard()
                else listOfNotNull(card.heading, card.title, photoDates).distinct().joinToString(". ")
            NumberCard {
                // Expose one complete reading, not the same numbers twice or inaccessible pictures.
                Column(Modifier.fillMaxWidth().clearAndSetSemantics {
                    contentDescription = spoken; liveRegion = LiveRegionMode.Polite
                }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    card.heading?.takeIf { it != card.title }?.let { Text(it, style = MaterialTheme.typography.labelLarge) }
                    Text(card.title, style = MaterialTheme.typography.titleLarge)
                    card.figures.forEach { Text(it.value.toString() + " " + it.caption, style = MaterialTheme.typography.headlineSmall) }
                    (photoDates ?: card.line)?.let { Text(it) }
                    if (photoDates == null) listOfNotNull(card.before, card.after).takeIf { it.isNotEmpty() }
                        ?.let { Text(it.joinToString(" · ")) }
                }
            }
            Text(stringResource(R.string.plant_page_photo_count, shown + 1, cards.size))
            val previous = { index = (index - 1).coerceAtLeast(0) }
            val next = { index = (index + 1).coerceAtMost(cards.lastIndex) }
            val hasExport = media != null && controller != null
            val previousLabel = stringResource(R.string.plant_stats_year_previous)
            val nextLabel = stringResource(R.string.plant_stats_year_next)
            if (!hasExport && shown == cards.lastIndex && shown > 0) PrimaryButton(previousLabel, true, previous)
            else OutlineButton(previousLabel, previous, enabled = shown > 0)
            if (!hasExport && shown < cards.lastIndex) PrimaryButton(nextLabel, true, next)
            else OutlineButton(nextLabel, next, enabled = shown < cards.lastIndex)
            if (media != null && controller != null) key(page.year) {
                YearDeckActions(page.year,cards,card,page.media,media,controller,revision,photoRevision)
                if (saveController==null) YearSaveMessage(controller)
            }
        }
        // This is private collection content: deliberately outside the cards and their announcements.
        if (page.lost.isNotEmpty()) {
            Section(stringResource(R.string.plant_stats_year_lost))
            Muted(stringResource(R.string.plant_stats_year_lost_note))
            page.lost.forEach { loss ->
                Panel {
                    OutlineButton(listOfNotNull(loss.subject.name, dates.date(loss.day, today),
                        loss.cause?.takeIf { it.isNotBlank() }).joinToString(" · "), { openPlant(loss.subject.id) })
                }
            }
        }
    }
}
