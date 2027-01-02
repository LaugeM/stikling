package app.stikling.sitter

import app.stikling.ActiveRecords
import app.stikling.core.care.*
import app.stikling.core.edits.*
import app.stikling.core.model.*
import app.stikling.core.plantform.PlantLookups
import app.stikling.core.storage.*
import app.stikling.core.sync.*
import app.stikling.core.today.*
import app.stikling.storage.saveWrites
import java.util.UUID
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

/**
 * An opaque scalar snapshot of just the displayed control. Never round-trip the whole record as the
 * edit.
 */
internal fun SitterChoices.field(k: String): String? =
    when (k) {
        "layout" -> layout?.name
        "visits" -> visits?.name
        "method" -> if (useOwnWords) "own" else method?.name ?: unknownDefaultMethod?.toString()
        "ownWords" -> ownWords
        "meterWhere" -> meterWhere
        "generalNote" -> generalNote
        "hasMeter" -> hasMeter.toString()
        "photos" -> (!hidePhotos).toString()
        "places" -> (!hidePlaces).toString()
        "how" -> (!hideHowWatered).toString()
        "pace" -> (!hidePace).toString()
        "notes" -> (!hideNotes).toString()
        else -> {
            require(k.startsWith("include:"))
            (k.removePrefix("include:") !in leftOff).toString()
        }
    }

internal fun SitterChoices.withField(k: String, v: String?): SitterChoices =
    when (k) {
        "layout" -> copy(layout = SitterLayout.valueOf(checkNotNull(v)))
        "visits" -> copy(visits = VisitPattern.valueOf(checkNotNull(v)))
        "method" ->
            if (v == "own") copy(useOwnWords = true)
            else
                copy(
                    method = SitterMethod.valueOf(checkNotNull(v)),
                    useOwnWords = false,
                    unknownDefaultMethod = null,
                )
        "ownWords" -> copy(ownWords = v)
        "meterWhere" -> copy(meterWhere = v)
        "generalNote" -> copy(generalNote = v)
        "hasMeter" -> copy(hasMeter = v.toBoolean())
        "photos" -> copy(hidePhotos = !v.toBoolean())
        "places" -> copy(hidePlaces = !v.toBoolean())
        "how" -> copy(hideHowWatered = !v.toBoolean())
        "pace" -> copy(hidePace = !v.toBoolean())
        "notes" -> copy(hideNotes = !v.toBoolean())
        else -> {
            require(k.startsWith("include:"))
            withSubject(k.removePrefix("include:"), v.toBoolean())
        }
    }

/**
 * A choice made on the sheet that the device may not have kept yet. The sheet shows it at once, as the web
 * shows the choices it is still saving. [openedJson] and [original] are what a plant's watered-how was read from.
 */
internal data class PendingChoice(val field: String, val value: String?, val openedJson: String? = null, val original: String? = null)

/** [this] with [choices] laid over it, so a choice is seen before the device has kept it. */
internal fun SitterData.showing(choices: Collection<PendingChoice>): SitterData {
    if (choices.isEmpty()) return this
    var result = this
    for (choice in choices) {
        if (choice.field.startsWith("water:")) continue
        result = try {
            result.copy(choices = result.choices.withField(choice.field, choice.value))
        } catch (_: IllegalArgumentException) {
            result
        }
    }
    val plants = choices.filter { it.field.startsWith("water:") }
    for (choice in plants) {
        val key = SitterSubjectId(SubjectType.Plant, choice.field.removePrefix("water:"))
        val raw = result.extra[key] ?: continue
        val name = raw.keys.firstOrNull { it.equals("waterBy", true) } ?: "waterBy"
        val wanted = choice.value?.takeIf { it != "none" }?.let(::JsonPrimitive) ?: JsonNull
        result = result.copy(extra = result.extra + (key to JsonObject(raw + (name to wanted))))
    }
    return result
}

/** True when the sheet as it is stored already shows [choice]. */
internal fun SitterData.shows(choice: PendingChoice): Boolean {
    if (!choice.field.startsWith("water:")) return runCatching { choices.field(choice.field) }.getOrNull() == choice.value
    val raw = extra[SitterSubjectId(SubjectType.Plant, choice.field.removePrefix("water:"))] ?: return false
    val stored = (raw.webField("waterBy") as? JsonPrimitive)?.content
    return (stored ?: "none") == (choice.value ?: "none")
}

internal class SitterSession(
    private val store: RecordStore,
    private val active: ActiveRecords,
    private val isCurrent: () -> Boolean,
    private val changed: () -> Unit,
    private val notes: SitterNotes,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
    private val clock: Clock = Clock.System,
) {
    private val role = CollectionRole.Editor

    /**
     * Keeps the choices the person made. The sheet ones go on the newest stored sheet together, as the web's change
     * does, so a choice made on another device is not put back. A sheet that was deleted is asked about first, as
     * with any other save. Each plant's watered-how goes through [save], which is where that is written.
     */
    suspend fun saveChoices(choices: Collection<PendingChoice>, answers: EditAnswers = EditAnswers()) {
        require(active.canEdit)
        val sheet = choices.filterNot { it.field.startsWith("water:") || it.field in SitterNotes.fields }
        if (sheet.isNotEmpty()) {
            store.saveWrites(isCurrent, changed, ::IllegalStateException) {
                val ctx =
                    WriteContext(active.space, clock.now(), zone, active.personId, { UUID.randomUUID().toString() })
                val latest = store.find(RecordKey(active.space, RecordKinds.sitterSheets.name, SITTER_SHEET_ID))
                check(isCurrent())
                // A sheet that was deleted is asked about, never quietly made again
                val base = latest?.let { EditBase.of(it, it, answers, ctx) }
                val row = base?.row ?: latest
                val before = if (row != null) SitterChoices.read(row.data) else SitterChoices()
                val after = sheet.fold(before) { next, choice -> next.withField(choice.field, choice.value) }
                val writes = if (row != null && after == before) emptyList() else listOf(after.save(row, ctx, role))
                (base?.writes(writes, ctx) ?: writes) to Unit
            }
        }
        for (choice in choices.filter { it.field.startsWith("water:") })
            save(choice.field, choice.openedJson, choice.original, choice.value, answers)
    }

    suspend fun load(): SitterData {
        check(active.canEdit && isCurrent())
        val data = SitterSheetLoader(store).load(active.space, role, zone)
        val choices = withContext(Dispatchers.IO) { notes.applyTo(data.choices) }
        check(isCurrent())
        return data.copy(choices = choices)
    }

    suspend fun save(
        field: String,
        openedJson: String?,
        original: String?,
        typed: String?,
        answers: EditAnswers = EditAnswers(),
    ) {
        require(active.canEdit)
        val plant = field.startsWith("water:")
        val id = if (plant) field.removePrefix("water:") else SITTER_SHEET_ID
        val kind = if (plant) RecordKinds.plants.name else RecordKinds.sitterSheets.name
        val key = RecordKey(active.space, kind, id)
        val opened =
            openedJson
                ?.let { RawRecord.read(active.space, kind, it) }
                ?.also { require(it.key == key) }
        store.saveWrites(isCurrent, changed, ::IllegalStateException) {
            val ctx =
                WriteContext(
                    active.space,
                    clock.now(),
                    zone,
                    active.personId,
                    { UUID.randomUUID().toString() },
                )
            val latest = store.find(key)
            check(isCurrent())
            // Private text never restores or edits a deleted collection record.
            val base =
                if (field in SitterNotes.fields) null
                else
                    opened?.let { EditBase.of(latest, it, answers, ctx) }
                        ?: latest?.let { EditBase.of(latest, it, answers, ctx) }
            val fresh = base?.row
            fun scalar(v: String?) = buildJsonObject { put("value", v) }
            if (field in SitterNotes.fields) {
                val choices =
                    latest
                        ?.takeIf { it.data.webField("deletedAt")?.jsonPrimitive?.contentOrNull == null }
                        ?.let { SitterChoices.read(it.data) } ?: SitterChoices()
                withContext(Dispatchers.IO) {
                    val now = notes.applyTo(choices).field(field)
                    val result =
                        EditShape()
                            .merge(scalar(original), scalar(typed), scalar(now), answers)["value"]
                            ?.jsonPrimitive
                            ?.contentOrNull
                    check(isCurrent())
                    if (result != now) notes.save(field, result.orEmpty())
                }
                emptyList<RecordWrite>() to Unit
            } else if (plant) {
                val row = checkNotNull(fresh)
                val now =
                    row.data
                        .webField("waterBy")
                        ?.takeUnless { it == JsonNull }
                        ?.jsonPrimitive
                        ?.content
                val result =
                    EditShape()
                        .merge(scalar(original), scalar(typed), scalar(now), answers)["value"]
                        ?.jsonPrimitive
                        ?.contentOrNull
                val writes =
                    if (result == now) emptyList()
                    else {
                        val pots =
                            store.list(active.space, RecordKinds.pots.name).associateBy {
                                it.key.id
                            }
                        val lookup =
                            PlantLookups(
                                selfWatering = { pot ->
                                    val p = pots[pot]?.data
                                    p?.let {
                                        app.stikling.core.propagations
                                            .potChoice(pot, it)
                                            .selfWatering
                                    } == true
                                }
                            )
                        SitterChoices()
                            .setPlantMethod(
                                row,
                                result?.let(SitterMethod::valueOf),
                                lookup,
                                role,
                                ctx,
                            )
                    }
                checkNotNull(base).writes(writes, ctx) to Unit
            } else {
                val current = fresh?.let { SitterChoices.read(it.data) } ?: SitterChoices()
                val now = current.field(field)
                val result =
                    EditShape()
                        .merge(scalar(original), scalar(typed), scalar(now), answers)["value"]
                        ?.jsonPrimitive
                        ?.contentOrNull
                val writes =
                    if (result == now) emptyList()
                    else listOf(current.withField(field, result).save(fresh, ctx, role))
                (base?.writes(writes, ctx) ?: writes) to Unit
            }
        }
    }
}
