package app.stikling.careintervals

import androidx.compose.runtime.saveable.Saver
import app.stikling.core.care.CareIntervalInput
import app.stikling.core.care.CareKind
import app.stikling.core.model.CareInterval
import app.stikling.core.model.CareScope
import app.stikling.core.model.IntervalUnit
import app.stikling.core.model.OwnCareKind
import app.stikling.core.today.Places
import kotlinx.datetime.LocalDate

/** Editable draft of a care interval form. Saved across configuration changes with [Saver]. */
internal data class CareIntervalDraft(
    val kind: CareKind = CareKind.Fertilised,
    val ownKindId: String? = null,
    val feedId: String? = null,
    val everyText: String = "2",
    val unit: IntervalUnit = IntervalUnit.Weeks,
    val partOfYear: Boolean = false,
    val fromMonth: Int = 4,
    val toMonth: Int = 10,
    val scope: CareScope = CareScope.Everywhere,
    val onlySemiHydro: Boolean = false,
    val roomText: String? = null,
    val typingRoom: Boolean = false,
    val typingSpot: Boolean = false,
    val roomDraft: String = "",
    val tag: String? = null,
    val plantIds: List<String> = emptyList(),
    val notes: String = "",
    val confirmingDelete: Boolean = false,
    /**
     * The room of the interval was deleted since, and the form has asked for another one. The name of the room it opened
     * with now means a new room, and what the form covers is what was picked after that.
     */
    val roomPickedAgain: Boolean = false,
) {
    val isFeed: Boolean get() = kind == CareKind.Fertilised
    val everyValue: Int get() = everyText.trim().toIntOrNull() ?: 0

    val pickedRoom: String?
        get() = roomText?.substringBefore(" / ")?.trim()?.ifEmpty { null }

    val pickedSpot: String?
        get() = roomText?.takeIf { " / " in it }?.substringAfter(" / ")?.trim()?.ifEmpty { null }

    fun pickKind(newKind: CareKind): CareIntervalDraft = copy(
        kind = newKind,
        ownKindId = null,
        feedId = if (newKind == CareKind.Fertilised) feedId else null,
    )

    fun pickOwnKind(own: OwnCareKind): CareIntervalDraft {
        val logKind = own.countsAs ?: CareKind.Rotated
        return copy(
            kind = logKind,
            ownKindId = own.id,
            feedId = if (logKind == CareKind.Fertilised) feedId else null,
        )
    }

    fun setScope(newScope: CareScope, semiHydro: Boolean): CareIntervalDraft = copy(
        scope = newScope,
        onlySemiHydro = semiHydro,
        roomText = if (newScope == CareScope.Room) roomText else null,
        typingRoom = if (newScope == CareScope.Room) typingRoom else false,
        typingSpot = if (newScope == CareScope.Room) typingSpot else false,
        roomDraft = if (newScope == CareScope.Room) roomDraft else "",
        tag = if (newScope == CareScope.Tag) tag else null,
        plantIds = if (newScope == CareScope.PickedPlants) plantIds else emptyList(),
    )

    fun togglePlant(plantId: String): CareIntervalDraft = copy(
        plantIds = if (plantId in plantIds) plantIds - plantId else plantIds + plantId,
    )

    /**
     * After the save said that a room has to be picked. A room that is gone leaves the form. The interval can also have
     * been moved to it somewhere else, and then the form showed something else and shows the rooms now. The plants or the
     * tag picked before that stay, for someone who goes back to them.
     */
    fun withoutRoom() = setScope(CareScope.Room, false)
        .copy(roomText = null, typingRoom = false, typingSpot = false, roomDraft = "", roomPickedAgain = true, tag = tag, plantIds = plantIds)

    /** True when leaving would drop something. What is only open or in another order doesn't count. */
    fun differsFrom(other: CareIntervalDraft) = compared() != other.compared()

    private fun compared() = copy(confirmingDelete = false, typingRoom = false, typingSpot = false,
        roomDraft = roomDraft.trim(), plantIds = plantIds.sorted(),
        // The months are only saved for a part of the year
        fromMonth = if (partOfYear) fromMonth else 0, toMonth = if (partOfYear) toMonth else 0)

    fun toInput(placeId: String?): CareIntervalInput = CareIntervalInput(
        kind = kind,
        ownKindId = ownKindId,
        feedId = if (isFeed) feedId else null,
        every = everyValue,
        unit = unit,
        fromMonth = if (partOfYear) fromMonth else null,
        toMonth = if (partOfYear) toMonth else null,
        scope = scope,
        onlySemiHydro = onlySemiHydro,
        placeId = if (scope == CareScope.Room) placeId else null,
        tag = if (scope == CareScope.Tag) tag else null,
        plantIds = if (scope == CareScope.PickedPlants) plantIds else emptyList(),
        notes = notes,
    )

    fun toPreviewInterval(startsOn: LocalDate, places: Places): CareInterval {
        val placeId = if (scope == CareScope.Room) places.named(roomText)?.id else null
        return CareInterval(
            id = "preview",
            kind = kind,
            ownKindId = ownKindId,
            feedId = if (isFeed) feedId else null,
            every = everyValue,
            unit = unit,
            fromMonth = if (partOfYear) fromMonth else null,
            toMonth = if (partOfYear) toMonth else null,
            scope = scope,
            onlySemiHydro = onlySemiHydro,
            placeId = placeId,
            tag = if (scope == CareScope.Tag) tag else null,
            plantIds = if (scope == CareScope.PickedPlants) plantIds else emptyList(),
            startsOn = startsOn,
            notes = notes,
        )
    }

    companion object {
        fun from(interval: CareInterval, places: Places): CareIntervalDraft = CareIntervalDraft(
            kind = interval.kind,
            ownKindId = interval.ownKindId,
            feedId = interval.feedId,
            everyText = interval.every.toString(),
            unit = interval.unit,
            partOfYear = interval.fromMonth != null && interval.toMonth != null,
            fromMonth = interval.fromMonth ?: 4,
            toMonth = interval.toMonth ?: 10,
            scope = interval.scope,
            onlySemiHydro = interval.onlySemiHydro,
            roomText = places.nameOf(interval.placeId),
            tag = interval.tag,
            plantIds = interval.plantIds,
            notes = interval.notes.orEmpty(),
        )

        val Saver: Saver<CareIntervalDraft?, List<Any?>> = Saver(
            save = { draft ->
                if (draft == null) emptyList()
                else listOf(
                    draft.kind.name,
                    draft.ownKindId,
                    draft.feedId,
                    draft.everyText,
                    draft.unit.name,
                    draft.partOfYear,
                    draft.fromMonth,
                    draft.toMonth,
                    draft.scope.name,
                    draft.onlySemiHydro,
                    draft.roomText,
                    draft.typingRoom,
                    draft.typingSpot,
                    draft.roomDraft,
                    draft.tag,
                    draft.plantIds,
                    draft.notes,
                    draft.confirmingDelete,
                    draft.roomPickedAgain,
                )
            },
            restore = { saved ->
                if (saved.isEmpty()) null
                else {
                    @Suppress("UNCHECKED_CAST")
                    CareIntervalDraft(
                        kind = CareKind.valueOf(saved[0] as String),
                        ownKindId = saved[1] as String?,
                        feedId = saved[2] as String?,
                        everyText = saved[3] as String,
                        unit = IntervalUnit.valueOf(saved[4] as String),
                        partOfYear = saved[5] as Boolean,
                        fromMonth = saved[6] as Int,
                        toMonth = saved[7] as Int,
                        scope = CareScope.valueOf(saved[8] as String),
                        onlySemiHydro = saved[9] as Boolean,
                        roomText = saved[10] as String?,
                        typingRoom = saved[11] as Boolean,
                        typingSpot = saved[12] as Boolean,
                        roomDraft = saved[13] as String,
                        tag = saved[14] as String?,
                        plantIds = (saved[15] as List<*>).map { it as String },
                        notes = saved[16] as String,
                        confirmingDelete = saved[17] as Boolean,
                        roomPickedAgain = saved[18] as Boolean,
                    )
                }
            },
        )
    }
}

/** Matches Places.Named on the web: looks up a room or "Room / Spot" case-insensitively. */
internal fun Places.named(text: String?): app.stikling.core.model.Place? {
    val clean = text?.split('/')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
    if (clean.isEmpty()) return null
    val room = currentRooms.firstOrNull { it.name.equals(clean[0], ignoreCase = true) } ?: return null
    if (clean.size == 1) return room
    return spotsIn(room.id).firstOrNull { it.name.equals(clean[1], ignoreCase = true) }
}
