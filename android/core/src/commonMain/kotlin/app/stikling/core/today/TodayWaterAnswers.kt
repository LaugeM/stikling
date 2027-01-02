package app.stikling.core.today

import app.stikling.core.care.WateringForm
import app.stikling.core.care.WateringGuess
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.string
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

/** Re-read this offer under the pull lock before logging; a changed reading/feed must not answer the old card. */
data class WaterOffer(val plant: String, val guess: WateringGuess, val plantStamp: String,
                      val logVersion: String?, val count: Int)

internal fun waterOffer(due: WateringDue, data: TodayData): WaterOffer {
    val logs = data.index.careLogsByPlant[due.plant.id].orEmpty()
    return WaterOffer(due.plant.id, due.guess, due.plant.updatedAt.toString(), logs.maxOfOrNull { it.updatedAt }?.toString(), logs.size)
}

fun BoardAction.isCareLogAction() = this is BoardAction.Changed || this is BoardAction.AnswerWater && watered ||
    this is BoardAction.UndoAnswer && ticket.watered

internal suspend fun planWaterAnswer(due: WateringDue, action: BoardAction.AnswerWater, day: LocalDate,
    store: RecordStore, data: TodayData, role: CollectionRole, ctx: WriteContext, language: String): List<RecordWrite> {
    val plant = due.plant
    val form = due.guess.form
    val reading = action.reading
    if (action.watered) {
        require(reading == null)
        return RoundWrites.water(plant, form, day, data, store.list(ctx.space, "products"), ctx)
    }
    require(role == CollectionRole.Editor)
    val writes = mutableListOf<RecordWrite>()
    if (reading != null) when (form) {
        WateringForm.TopWatered -> writes += RoundWrites.reading(plant.id, reading, null, day, ctx)
        WateringForm.Reservoir -> {
            require(reading in listOf(0, 25, 50, 100))
            val raw = store.find(RecordKey(ctx.space, "plants", plant.id)) ?: throw BoardChanged()
            writes += PlantCareWrites(ctx, role, listOf(raw)).logReservoir(plant.id, reading, language.startsWith("da"), day)
        }
        WateringForm.InWater -> error("An in-water reminder has no meter choices.")
    }
    WateringAnswers.notYet(plant, due.guess, reading.takeIf { form == WateringForm.TopWatered }, day)?.let { (key, until) ->
        val raw = store.find(RecordKey(ctx.space, "putOffs", PutOffs.id(key)))
        writes += RoundWrites.putOff(key, until, raw, ctx)
    }
    return writes
}

/** Saved only after the transaction succeeds. Keep the IDs and revisions of this click, never infer them from nearby log times. */
@Serializable
data class WaterTicket(val day: LocalDate, val plant: String, val watered: Boolean, val form: WateringForm,
    val logs: Map<String, String>, val waitKey: String?, val waitStamp: String?, val waitUntil: LocalDate?) {
    fun stillApplies(recent: Map<String, app.stikling.core.care.CareLog>, putOffs: PutOffs): Boolean =
        (logs.isNotEmpty() || waitKey != null) && logs.all { (id, stamp) ->
            recent[id]?.let { !it.isDeleted && it.occurredOn == day && it.plantId == plant &&
                it.updatedAt == runCatching { kotlin.time.Instant.parse(stamp) }.getOrNull() } == true
        } && (waitKey == null || putOffs.hasWaterReceipt(waitKey, waitUntil, waitStamp))

    internal suspend fun undo(store: RecordStore, ctx: WriteContext, role: CollectionRole): List<RecordWrite> {
        if (!watered && role != CollectionRole.Editor) throw BoardChanged()
        val rows = logs.map { (id, stamp) ->
            val raw = store.find(RecordKey(ctx.space, "careLogs", id)) ?: throw BoardChanged()
            val d = raw.data
            if (raw.isDeleted() || d.webField("plantId").string != plant || d.webField("occurredOn").string != day.toString() ||
                d.webField("updatedAt").string != stamp || d.webField("kind").string !in
                (if (watered) setOf("Watered", "ToppedUp", "Fertilised") else setOf("MoistureReading"))) throw BoardChanged()
            raw
        }
        val care = PlantCareWrites(ctx, role, rows)
        val writes = rows.flatMap { care.delete(it.key.id) }.toMutableList()
        if (waitKey != null) {
            if (watered || !waitKey.startsWith("water:$plant:")) throw BoardChanged()
            val held = store.find(RecordKey(ctx.space, "putOffs", PutOffs.id(waitKey))) ?: throw BoardChanged()
            if (held.isDeleted() || held.data.webField("key").string != waitKey || held.data.webField("updatedAt").string != waitStamp ||
                held.data.webField("until").string != waitUntil?.toString()) throw BoardChanged()
            writes += RoundWrites.putOff(waitKey, day, held, ctx)
        }
        if (writes.isEmpty()) throw BoardChanged()
        return writes
    }
}

fun BoardAction.AnswerWater.receipt(day: LocalDate, writes: List<RecordWrite>): WaterTicket {
    val logs = writes.filterIsInstance<RecordWrite.New>().map { it.record }.filter {
        it.key.kind == "careLogs" && (watered || offer.guess.form == WateringForm.TopWatered)
    }.associate { it.key.id to checkNotNull(it.data.webField("updatedAt").string) }
    val wait = writes.singleOrNull { (if (it is RecordWrite.New) it.record.key else (it as RecordWrite.Edit).key).kind == "putOffs" }
    return WaterTicket(day, offer.plant, watered, offer.guess.form, logs,
        if (wait == null) null else PutOffs.water(offer.plant, offer.guess.lastWatered),
        wait.writtenValue("updatedAt"), wait.writtenValue("until")?.let { LocalDate.parse(it) })
}

private fun RecordWrite?.writtenValue(field: String) = when (this) {
    is RecordWrite.New -> record.data.webField(field).string
    is RecordWrite.Edit -> edits.filterIsInstance<JsonEdit.Set>().lastOrNull {
        (it.path.singleOrNull() as? JsonStep.Field)?.name.equals(field, true)
    }?.value.string
    null -> null
}

/** The precise revision generated by this ordinary water-delay click, before a later pull could replace it. */
fun BoardAction.Delay.waterDelayReceipt(writes: List<RecordWrite>): BoardAction.UndoWaterDelay? {
    if (!target.key.startsWith("water:") || days == null) return null
    val wait = writes.single()
    val key = when (wait) {
        is RecordWrite.New -> wait.record.key
        is RecordWrite.Edit -> wait.key
    }
    check(key.kind == "putOffs" && key.id == PutOffs.id(target.key))
    return BoardAction.UndoWaterDelay(target.key, LocalDate.parse(checkNotNull(wait.writtenValue("until"))),
        checkNotNull(wait.writtenValue("updatedAt")))
}
