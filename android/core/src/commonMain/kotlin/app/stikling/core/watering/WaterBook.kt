package app.stikling.core.watering

import app.stikling.core.care.*
import app.stikling.core.model.*
import app.stikling.core.settings.WaterCheck
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.today.*
import kotlin.time.Duration.Companion.seconds
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

@Serializable
enum class WaterStage { Start, Rooms, List, Summary }

@Serializable
data class WaterVisit(
    val day: String, val visit: String, val stage: WaterStage, val rooms: List<String> = emptyList(),
    val due: List<String>? = null, val choices: WaterPassChoice = WaterPassChoice(),
    val which: String = "due", val one: Boolean = false, val room: String? = null,
    val picker: String? = null, val localCheck: String? = null,
) {
    fun touched(card: WaterCard, dry: Boolean, editor: Boolean): WaterVisit {
        // For an editor, a plant's "still damp" is the shared put-off, not a second local answer.
        // If a later dry reading or a pull ends it, the old touch must not make it appear damp again.
        val next = if (!dry && editor && card.row != null) choices.dryByTouch - card.key
            else choices.dryByTouch + (card.key to dry)
        return copy(choices = choices.copy(dryByTouch = next))
    }

    fun forPage(day: LocalDate, page: String, available: List<PassRoom>): WaterVisit {
        val today = day.toString()
        val picked = rooms.filter { id -> available.any { it.id == id } }
        if (this.day == today && visit == page) {
            if (due == null && stage != WaterStage.Start && available.size == 1) return copy(
                rooms = listOf(available.single().id), stage = if (stage == WaterStage.Rooms) WaterStage.List else stage)
            if (stage != WaterStage.Start && due == null && picked.isEmpty() && available.size > 1)
                return copy(rooms = picked, stage = WaterStage.Rooms)
            return copy(rooms = picked)
        }
        val fromToday = page.startsWith("start/")
        val single = available.singleOrNull()
        return WaterVisit(today, page,
            if (fromToday) WaterStage.Start else if (single != null) WaterStage.List else WaterStage.Rooms,
            rooms = single?.let { listOf(it.id) } ?: picked,
            // What the soil felt like holds for the day. A feed was picked for the earlier round only.
            choices = if (this.day == today) WaterPassChoice(choices.dryByTouch) else WaterPassChoice(),
            which = if (this.day == today) which else "due", one = this.day == today && one,
            room = room?.takeIf { id -> available.any { it.id == id } } ?: available.firstOrNull()?.id,
            localCheck = localCheck.takeIf { this.day == today })
    }
}

/** Plant and cutting ids occupy different namespaces, including in the touch answers and Compose keys. */
data class WaterCard(val row: PassRow? = null, val cutting: PassCutting? = null) {
    val subject: Subject get() = row?.plant ?: checkNotNull(cutting).propagation
    val kind get() = if (row != null) "careLogs" else "propagationCareLogs"
    val key get() = (if (row != null) "plant:" else "propagation:") + subject.id
    val done get() = row?.doneTodayId ?: cutting?.doneTodayId
    val reading get() = row?.reading ?: cutting?.reading
    val top get() = row == null || row.form == WateringForm.TopWatered
    fun answer(visit: WaterVisit, check: WaterCheck, editor: Boolean): PassAnswer? {
        // A helper cannot write shared put-offs. Their own touch is kept only on this phone.
        val sharedDamp = row?.stillDamp == true && (editor || key !in visit.choices.dryByTouch)
        return if (!top) null else visit.choices.answer(key, check, reading, row?.dry ?: (cutting?.dry == true), sharedDamp)
    }
}

data class WaterBook(
    val day: LocalDate, val data: TodayData, val pass: WateringPass, val due: List<String>,
    val options: List<Feed>, val check: WaterCheck, val rawPlants: Map<String, RawRecord>,
    val logs: Map<String, RawRecord>, val cuttingLogs: Map<String, RawRecord>, val covers: Map<String, String>,
) {
    val rooms = pass.rooms()
    private val byCutting = data.propagationCareLogs.groupBy { it.propagationId }
    fun groups(visit: WaterVisit) = visit.due?.let(pass::byPlantIds) ?: pass.rows(visit.rooms)
    fun raw(card: WaterCard, id: String?) = if (card.row == null) cuttingLogs[id] else logs[id]
    fun doneFeed(card: WaterCard): String? {
        val row = card.row ?: return null
        val done = data.index.careLogsByPlant[row.plant.id]?.find { it.id == row.doneTodayId } ?: return null
        fun name(id: String) = logs[id]?.data?.webField("feedName").string?.trim()?.takeIf(String::isNotEmpty)
        if (done.kind == CareKind.ToppedUp) return name(done.id)
        return data.index.careLogsByPlant[row.plant.id].orEmpty().filter {
            it.kind == CareKind.Fertilised && it.occurredOn == done.occurredOn && it.createdAt >= done.createdAt &&
                guid(logs[it.id]?.data?.webField("feedId").string) != null
        }.sortedBy { it.createdAt }.firstNotNullOfOrNull { name(it.id) }
    }
    fun mayUndo(card: WaterCard, mayEdit: (RawRecord?) -> Boolean): Boolean {
        if (!mayEdit(raw(card, card.done))) return false
        val row = card.row ?: return true
        val mine = data.index.careLogsByPlant[row.plant.id].orEmpty()
        val done = mine.find { it.id == card.done } ?: return false
        // Undo is atomic; don't promise it to a helper when the paired feed belongs to another person.
        return done.kind != CareKind.Watered || mine.none {
            it.kind == CareKind.Fertilised && it.occurredOn == done.occurredOn && (it.createdAt - done.createdAt).absoluteValue <= 5.seconds &&
                guid(logs[it.id]?.data?.webField("feedId").string) != null && !mayEdit(logs[it.id])
        }
    }
    fun lastWater(card: WaterCard): LocalDate? = if (card.row != null) data.index.careLogsByPlant[card.subject.id].orEmpty()
        .filter { it.kind == CareKind.Watered || it.kind == CareKind.ToppedUp }.maxOfOrNull { it.occurredOn }
    else byCutting[card.subject.id].orEmpty().filter { it.kind == PropagationCareKind.Watered }.maxOfOrNull { it.occurredOn }
    fun lastReading(card: WaterCard): CareLog? = data.index.careLogsByPlant[card.subject.id].orEmpty()
        .filter { it.kind == CareKind.MoistureReading && it.moisture != null }.maxWithOrNull(compareBy({ it.occurredOn }, { it.createdAt }))
}
