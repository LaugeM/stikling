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

    suspend fun saveChoice(pick: SitterPick, answers: EditAnswers): SitterSource =
        save(pick.field, pick.before.row, pick.before.value, pick.value, answers)

    suspend fun save(
        field: String,
        openedJson: String?,
        original: String?,
        typed: String?,
        answers: EditAnswers = EditAnswers(),
    ): SitterSource {
        require(active.canEdit)
        val plant = field.startsWith("water:")
        val id = if (plant) field.removePrefix("water:") else SITTER_SHEET_ID
        val kind = if (plant) RecordKinds.plants.name else RecordKinds.sitterSheets.name
        val key = RecordKey(active.space, kind, id)
        val opened =
            openedJson
                ?.let { RawRecord.read(active.space, kind, it) }
                ?.also { require(it.key == key) }
        return store.saveWrites(isCurrent, changed, ::IllegalStateException) {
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
            fun written(writes: List<RecordWrite>, value: String?): Pair<List<RecordWrite>, SitterSource> {
                // Capture the exact post-save base under the pull lock, not a row read after a sync.
                var row = fresh
                for (write in writes) when (write) {
                    is RecordWrite.New -> if (write.record.key == key) row = write.record
                    is RecordWrite.Edit -> if (write.key == key) row = checkNotNull(row).editToSave(write.edits)
                }
                val stored = row
                val actual = when {
                    stored == null -> value
                    plant -> stored.data.webField("waterBy")?.jsonPrimitive?.contentOrNull
                    else -> SitterChoices.read(stored.data).storedValue(field, stored.data)
                }
                return writes to SitterSource(stored?.json, actual)
            }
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
                    emptyList<RecordWrite>() to SitterSource(null, result)
                }
            } else if (plant) {
                val row = checkNotNull(fresh)
                val now =
                    row.data
                        .webField("waterBy")
                        ?.takeUnless { it == JsonNull }
                        ?.jsonPrimitive
                        ?.content
                val result =
                    EditShape(explicitUnits = setOf("value"))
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
                written(checkNotNull(base).writes(writes, ctx), result)
            } else {
                val current = fresh?.let { SitterChoices.read(it.data) } ?: SitterChoices()
                val now = current.storedValue(field, fresh?.data)
                val result =
                    EditShape(explicitUnits = setOf("value"))
                        .merge(scalar(original), scalar(typed), scalar(now), answers)["value"]
                        ?.jsonPrimitive
                        ?.contentOrNull
                val writes =
                    if (result == now) emptyList()
                    else listOf(current.withField(field, result).save(fresh, ctx, role))
                written(base?.writes(writes, ctx) ?: writes, result)
            }
        }.second
    }
}
