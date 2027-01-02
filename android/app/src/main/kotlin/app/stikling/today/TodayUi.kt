package app.stikling.today

import app.stikling.core.today.GoodMonthKind
import androidx.compose.runtime.Immutable
import app.stikling.core.care.CareKind
import app.stikling.round.RoundRequest
import kotlinx.datetime.LocalDate

/**
 * What the Today tab shows, with every text already worked out. It is built once per load off
 * the main thread, so the screen only lays it out and nothing is recomputed per row.
 */
@Immutable
sealed interface TodayUi {
    data object Loading : TodayUi

    /** No plants and no propagations yet: the first-run state. [away] is set while an absence is running. */
    data class FirstRun(val date: String, val away: Boolean = false) : TodayUi

    /** The store could not be read. [detail] is for the log, never shown. */
    data class Failed(val date: String, val detail: String) : TodayUi

    data class Ready(
        /** The long date, like "Thursday 17 December". */
        val date: String,
        /** "12 plants · 3 propagations going". */
        val counts: String,
        val upcoming: String?,
        /** Set while a stretch of away or quiet time is on. Then [todo] is empty and [worthALook] null. */
        val away: AwayUi?,
        /** The welcome back panel on the day back, or null. */
        val back: BackUi?,
        /** What needs doing, in the web app's order. Empty when nothing does. */
        val todo: List<SectionUi>,
        /** Worth a look closes the to-do column whether or not anything is due. Null while away. */
        val worthALook: SectionUi?,
        val backup: String? = null,
        /** Just one plant is offered, which it is unless away or quiet time is on. */
        val onePlant: Boolean = false,
        /** Says how many records couldn't be read and are left out, or null. */
        val unreadable: String? = null,
        /** Closes the page on an easy day, where [todo] only has what can't wait. Null on any other day. */
        val easyEnd: String? = null,
        /** The notes whose day has come round. Empty on an easy day. */
        val comingBack: List<ComingBackUi> = emptyList(),
        val stillToPlace: Int = 0,
        val showWeek: Boolean = false,
        val buttons: TodayButtonsBoard? = null,
        val lookBack: TodayLookBack? = null,
        val showLookBack: Boolean = true,
        /** What was written down in the last 30 days, newest first. Empty on an easy day. */
        val lately: List<LatelyUi> = emptyList(),
        /** Whether the line about photos waiting in Add photos belongs on this day. */
        val showWaitingPhotos: Boolean = false,
        val example: String? = null,
        val hasExample: Boolean = example != null,
    ) : TodayUi
}

/** One entry in the Lately list: whose it is, what happened and when. A tap opens the subject. */
@Immutable
data class LatelyUi(
    val id: String,
    val name: String,
    val italicName: Boolean,
    val summary: String,
    /** "today", "yesterday" or the date. */
    val day: String,
    /** "plant:{id}" or "propagation:{id}". */
    val page: String,
    /** One sentence a screen reader reads for the whole row. */
    val description: String,
)

@Immutable
data class ComingBackUi(
    val id: String,
    val name: String,
    val italicName: Boolean,
    /** "plant:{id}" or "propagation:{id}". */
    val page: String,
    val note: String,
    /** "Written 17 Dec 2025". */
    val written: String,
    /** The day it came back for, which Done and "Again next year" answer. */
    val comesBackOn: LocalDate,
    /** Done and "Again next year" are for someone who may change the note. */
    val canChange: Boolean,
)

@Immutable
internal data class TodayComingBackState(
    /** The note being saved. The other buttons wait for it. */
    val busy: String? = null,
    /** The note whose answer couldn't be saved. */
    val failed: String? = null,
    /** An answered note turned out to be deleted somewhere else. */
    val gone: Boolean = false,
    /** A note was answered a moment ago, so the screen reader moves on to the one that is first now. */
    val answered: Boolean = false,
)

/** Done and "Again next year" on a note that came back, and the way to the page it is about. */
internal interface TodayComingBackActions {
    val state: TodayComingBackState
    fun answer(note: ComingBackUi, again: Boolean)
    fun open(page: String)
}

@Immutable
internal data class TodayAwayState(
    val busy: Boolean = false,
    val failed: Boolean = false,
)

/** The away actions on Today, kept separate from the reading of the page. */
internal interface TodayAwayActions {
    val canEdit: Boolean
    val state: TodayAwayState
    fun imBack()
    val sitter: (() -> Unit)? get() = null
    fun change(stretchId: String?)
}

@Immutable
data class AwayUi(
    /** "You're away" or "Quiet time". */
    val label: String,
    /** "5 days to go". */
    val daysToGo: String,
    /** The first day, short. */
    val from: String,
    /** "Back 24 Dec" or "Until 24 Dec". */
    val until: String,
    /** 0 to 1: how far through the stretch today is. */
    val progress: Float,
    /** Sitter visits on the same scale as progress. */
    val visits: List<Float>,
    /** One sentence under the bar. */
    val note: String,
    /** The bar's label for a screen reader, with the dates and the day. */
    val barDescription: String,
    /** The one stretch to edit, or null when Change opens the list. */
    val stretchId: String? = null,
)

@Immutable
data class BackUi(
    /** "Welcome back". */
    val title: String,
    /** The lead line under it. */
    val lead: String,
    /** Numbered rows, from 1. */
    val rows: List<RowUi>,
)

@Immutable
data class SectionUi(
    /** Stable key for the lazy list. */
    val key: String,
    val heading: String,
    /** A quiet line under the heading, like the daylight line or the next-round line. */
    val lead: String? = null,
    val rows: List<RowUi> = emptyList(),
    /** A "Coming up" subheading and its rows, under the rows due now. */
    val comingHeading: String? = null,
    val coming: List<RowUi> = emptyList(),
    val care: List<CareGroupUi> = emptyList(),
    val careComing: List<CareGroupUi> = emptyList(),
    /** A quiet line after the rows, like "Next round on Saturday: 4 plants". */
    val foot: String? = null,
    /** Shown in place of rows when there are none, like "Nothing else to check today". */
    val empty: String? = null,
    /** A button under the heading that starts a round, like "Start the round". */
    val action: SectionAction? = null,
    val goodMonths: Map<GoodMonthKind, String> = emptyMap(),
    /** The expandable advice below Water, never mixed into reminders or action counts. */
    val soilChecks: List<String> = emptyList(),
)

/** One plant due inside a care interval group on Today. */
@Immutable
data class CareItemUi(
    val intervalId: String,
    val plantId: String,
    val plantName: String,
    val last: LocalDate?,
    val row: RowUi,
)

/** Each kind of care has its own preview, both now and under Coming up. */
@Immutable
data class CareGroupUi(
    val key: String,
    val rows: List<RowUi>,
    val label: String = "",
    val every: String = "",
    val kind: CareKind = CareKind.Fertilised,
    val ownKindId: String? = null,
    val feedId: String? = null,
    val items: List<CareItemUi> = emptyList(),
    val coming: Boolean = false,
) {
    fun shown(expanded: Boolean) = if (expanded) rows else rows.take(PREVIEW)
    val hasMore get() = rows.size > PREVIEW

    private companion object {
        const val PREVIEW = 5
    }
}

/** [primary] is the filled button for plants due now; the outlined one goes round early. */
@Immutable
data class SectionAction(val label: String, val round: RoundRequest, val primary: Boolean)

@Immutable
data class RowUi(
    /** Stable key within its section, usually the record id. */
    val key: String,
    val name: String,
    /** True when [name] is a botanical name and is set in italic. */
    val italicName: Boolean = false,
    /** A short badge before the meta line, like a propagation's stage. */
    val badge: String? = null,
    /** The part of the meta line that is set in Alert, like "Due today" on a pest. */
    val alertMeta: String? = null,
    /** The rest of the meta line. One line, truncated. */
    val meta: String = "",
    /** Extra lines that need to wrap, such as the pollen available for one plant. */
    val details: List<String> = emptyList(),
    val thumb: Thumb,
    /** The plant or cutting the row is about, when its photo is shown on it. */
    val subjectId: String? = null,
    /** The photo it is shown by, instead of the drawing [thumb] stands for. */
    val photoId: String? = null,
    /** The text a screen reader reads for the whole row, one sentence. */
    val description: String,
    /** Set when tapping the row starts a round, like a room's daily round. */
    val round: RoundRequest? = null,
    /** The route for a plant, propagation, pest case, problem or order opened from Today. */
    val open: String? = null,
    /** An editor can make a cross with the pollen already selected, without changing the plant row's own action. */
    val recordCross: String? = null,
    val waterUndo: app.stikling.core.today.BoardAction.UndoWaterDelay? = null,
    val photoCrop: app.stikling.core.photos.Crop? = null,
    /** On a Look again row: the day the problem asked to look again, which its trend buttons answer. */
    val lookAgainOn: LocalDate? = null,
    /** On a bring-in row: the place the plant was in when the row was read, which its move starts from. */
    val placeId: String? = null,
    val answeredWater: app.stikling.core.today.WaterTicket? = null,
)

/** What the tile at the start of a row shows without a photo, and the days of a propagation that is going. */
@Immutable
data class Thumb(val kind: ThumbKind, val days: Int? = null)

enum class ThumbKind {
    /** A sprout in Clay on Clay Soft. */
    Plant,
    /** A propagation that is going: [Thumb.days] in Count type. A finished one: a glass in Potting Green. */
    Propagation,
    /** A bug in Alert on Alert Soft. */
    Pest,
    /** A house, for a room's round. */
    Room,
    /** A parcel, for an order on its way. */
    Order,
    /** A camera, for the photo round. */
    Photo,
    /** A clipboard, for the stocktake. */
    Stocktake,
    /** A sun, for winter light, putting out and bringing in. */
    Light,
}
