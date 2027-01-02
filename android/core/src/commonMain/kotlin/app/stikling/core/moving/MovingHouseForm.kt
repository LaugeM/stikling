package app.stikling.core.moving

import app.stikling.core.model.displayNameOrder
import app.stikling.core.plantform.formPlace
import app.stikling.core.plantform.formTextKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime

/** Transient choices only. Never transfer either form to another collection. */
data class MovingDayForm(val space: RecordSpace, val day: LocalDate, val answers: List<RoomPlan>) {
    fun choose(room: MoveRoom, answer: RoomMove): MovingDayForm {
        require(answer in room.choices)
        require(answers.any { it.roomId == room.id })
        // Keep a typed name when switching away from and back to GoesTo.
        return copy(answers = answers.map { if (it.roomId == room.id) it.copy(move = answer) else it })
    }
    fun type(roomId: String, name: String?): MovingDayForm {
        require(answers.any { it.roomId == roomId && it.move == RoomMove.GoesTo })
        return copy(answers = answers.map { if (it.roomId == roomId) it.copy(newRoom = name) else it })
    }
    fun namesMade(roomId: String, language: String): List<String> {
        val order = displayNameOrder(language.substringBefore('-').equals("da", true))
        return buildList {
            for (p in answers) {
                val name = formPlace(p.newRoom) ?: continue
                if (p.roomId != roomId && p.move == RoomMove.GoesTo && none { order.compare(it, name) == 0 }) add(name)
            }
        }
    }
    fun named() = answers.all { it.move != RoomMove.GoesTo || validRoomName(it.newRoom) }
    fun ready(page: MovingHousePage, busy: Boolean = false): Boolean {
        if (space != page.space || busy || day.year !in 1..9999 || day > page.today || !named() || page.rooms.isEmpty()) return false
        val byRoom = answers.associateBy { it.roomId }
        // Fail closed on room changes: don't apply an old wizard to a newly occupied room.
        return byRoom.size == answers.size && byRoom.size == page.rooms.size &&
            page.rooms.all { byRoom[it.id]?.move in it.choices }
    }
    companion object {
        fun start(page: MovingHousePage) = MovingDayForm(page.space, page.today, page.initialChoices)
        fun validRoomName(value: String?) = formPlace(value)?.let { '/' !in it } == true
        fun chipSelected(typed: String?, chip: String) = formTextKey(formPlace(typed)) == formTextKey(formPlace(chip))
        fun summaryTarget(answer: RoomPlan) = if (answer.move == RoomMove.GoesTo) formPlace(answer.newRoom) else null
    }
}

data class AfterMoveForm(val space: RecordSpace, val picks: Map<MoveSubjectKey, String> = emptyMap()) {
    private fun available(page: MovingHousePage): Set<MoveSubjectKey> {
        require(space == page.space)
        return page.waiting.flatMapTo(mutableSetOf()) { group -> group.subjects.map { it.key } }
    }
    fun onReload(page: MovingHousePage): AfterMoveForm {
        val left = available(page)
        return copy(picks = picks.filterKeys { it in left })
    }
    fun pick(page: MovingHousePage, subject: MoveSubjectKey, destination: String?): AfterMoveForm {
        require(subject in available(page))
        val room = destination?.let(::guid) ?: return copy(picks = picks - subject)
        require(page.rooms.any { it.id == room }) { "Choose a current room." }
        return copy(picks = picks + (subject to room))
    }
    fun pickAll(page: MovingHousePage, oldRoom: String, destination: String?): AfterMoveForm {
        require(space == page.space)
        val room = destination?.let(::guid) ?: return this
        require(page.rooms.any { it.id == room }) { "Choose a current room." }
        val group = page.waiting.single { it.id == oldRoom }
        return copy(picks = picks + group.subjects.associate { it.key to room })
    }
    fun ready(page: MovingHousePage, busy: Boolean = false): Boolean {
        if (space != page.space || busy) return false
        val left = onReload(page).picks
        val current = page.rooms.mapTo(mutableSetOf()) { it.id }
        return left.isNotEmpty() && left.values.all { it in current }
    }
}

/** Baselines for the individual choices, not a version of every plant in the collection. */
data class PlacementChoice(val fromRoom: String, val fromPlace: String, val toRoom: String)

fun AfterMoveForm.reviewed(page: MovingHousePage): Map<MoveSubjectKey,PlacementChoice> {
    require(space == page.space)
    val result = mutableMapOf<MoveSubjectKey,PlacementChoice>()
    for (group in page.waiting) for (subject in group.subjects) {
        picks[subject.key]?.let { result[subject.key] = PlacementChoice(group.id, subject.placeId, it) }
    }
    return result
}

fun MovingHousePage.stillWaiting(choices: Map<MoveSubjectKey,PlacementChoice>): AfterMoveForm {
    val currentRooms = rooms.mapTo(mutableSetOf()) { it.id }
    val picks = buildMap {
        for (group in waiting) for (subject in group.subjects) {
            val choice = choices[subject.key] ?: continue
            if (choice.fromRoom == group.id && choice.fromPlace == subject.placeId && choice.toRoom in currentRooms)
                put(subject.key, choice.toRoom)
        }
    }
    return AfterMoveForm(space, picks)
}

/** No persistence here. The screen rebuilds [fresh] and applies the returned existing writes atomically. */
object MovingPageWrites {
    private fun check(c: WriteContext, role: CollectionRole, fresh: MovingHousePage) {
        require(role == CollectionRole.Editor && c.space.owner == RecordOwner.Collection && c.space == fresh.space)
        require(fresh.today == c.now.toLocalDateTime(c.zone).date)
        fresh.source.checkKeys()
    }
    fun move(c: WriteContext, role: CollectionRole, fresh: MovingHousePage, form: MovingDayForm): HouseholdResult {
        check(c, role, fresh)
        require(form.ready(fresh)) { "Review the date and room choices again." }
        val rows = fresh.source
        return HouseholdMove(c, role).move(form.day, form.answers, rows.rooms, rows.plants, rows.cuttings)
    }
    fun place(c: WriteContext, role: CollectionRole, fresh: MovingHousePage, form: AfterMoveForm): PlacedSubjects {
        check(c, role, fresh)
        val picks = form.onReload(fresh)
        if (picks.picks.isEmpty()) return PlacedSubjects(0, emptyList())
        require(picks.ready(fresh)) { "A destination room is no longer available." }
        val rows = fresh.source
        return PostMovePlacement(c, role).place(picks.picks.map { (key, room) -> Placement(key.type, key.id, room) },
            rows.rooms, rows.plants, rows.cuttings)
    }
}
