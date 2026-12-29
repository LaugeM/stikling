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
