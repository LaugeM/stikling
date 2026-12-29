package app.stikling.core.fields

import app.stikling.core.measurements.bool
import app.stikling.core.measurements.text
import app.stikling.core.model.displayNameOrder
import app.stikling.core.storage.webField
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

enum class FieldDescription { Text, Number, Date, Choice, Link, ChoiceList, SeveralList }

data class OwnFieldsPageRow(
    val id: String, val name: String, val kind: FieldKind, val choices: List<String>,
    val isLink: Boolean, val severalPicks: Boolean, val uses: Int, val multiple: Int,
    val notNumber: Int, val notDate: Int,
) {
    val description: FieldDescription get() = when {
        kind == FieldKind.Text && isLink -> FieldDescription.Link
        kind == FieldKind.Choice && choices.isNotEmpty() ->
            if (severalPicks) FieldDescription.SeveralList else FieldDescription.ChoiceList
        else -> FieldDescription.valueOf(kind.name)
    }

    fun notFitting(target: FieldKind): Int = when (target) {
        FieldKind.Number -> notNumber
        FieldKind.Date -> notDate
        else -> 0
    }

    fun explainsNewChoices(target: FieldKind) =
        target == FieldKind.Choice && target != kind && choices.isEmpty()

    fun confirmsTurningOffSeveral(enable: Boolean) = !enable && multiple > 0
    fun mayRename(input: String, busy: Boolean) =
        OwnFieldsPageRules.maySubmit(input, busy) && DotNetText.trim(input) != name
}

object OwnFieldsPageRules {
    val kinds = listOf(FieldKind.Text, FieldKind.Number, FieldKind.Date, FieldKind.Choice)
    const val maxNameLength = 40
    fun mayOpen(role: CollectionRole) = role == CollectionRole.Editor
    fun maySubmit(input: String, busy: Boolean) = !busy && DotNetText.trim(input).isNotEmpty()
    fun submitsOnEnter(key: String, input: String, busy: Boolean) = key == "Enter" && maySubmit(input, busy)
}

/** The display reads two collection lists once. It never writes a field or a plant. */
class OwnFieldsPageLoader(private val store: RecordStore, private val space: RecordSpace, private val zone: TimeZone) {
    suspend fun load(role: CollectionRole, danish: Boolean): List<OwnFieldsPageRow> {
        require(OwnFieldsPageRules.mayOpen(role) && space.owner == RecordOwner.Collection)
        return rows(space, store.list(space, "ownFields"), store.list(space, "plants"), zone, danish)
    }

    companion object {
        internal fun rows(space: RecordSpace, fields: List<RawRecord>, plants: List<RawRecord>, zone: TimeZone,
                          danish: Boolean): List<OwnFieldsPageRow> {
            fun live(rows: List<RawRecord>, kind: String): List<RawRecord> {
                require(rows.all { it.key.space == space && it.key.kind == kind })
                require(rows.distinctBy { it.key.id }.size == rows.size)
                return rows.filter {
                    it.data.text("deletedAt")?.let { stamp -> requireNotNull(timestamp(stamp, zone)); false } ?: true
                }
            }
            val defs = live(fields, "ownFields")
            if (defs.isEmpty()) return emptyList()
            val counts = mutableMapOf<String, Counts>()
            val ids = defs.mapTo(mutableSetOf()) { it.key.id }
            for (plant in live(plants, "plants")) {
                val table = plant.data.webField("ownFields") ?: continue
                require(table is JsonObject)
                val values = mutableMapOf<String,String>()
                for ((rawId, rawValue) in table) {
                    val id = requireNotNull(guid(rawId))
                    if (id !in ids) continue
                    require(rawValue is JsonPrimitive && rawValue.isString)
                    values[id] = rawValue.content
                }
                for ((id,value) in values) {
                    if (value.isEmpty()) continue
                    val count = counts.getOrPut(id) { Counts() }
                    count.uses++
                    if (FieldValues.picks(value).size > 1) count.multiple++
                    if (!fits(FieldKind.Number, value)) count.notNumber++
                    if (!fits(FieldKind.Date, value)) count.notDate++
                }
            }
            val rows = defs.map { raw -> definition(raw, counts[raw.key.id] ?: Counts()) }
            // sortedWith is stable: equal names retain repository order, as in LINQ OrderBy.
            val order = displayNameOrder(danish)
            return rows.sortedWith { a, b -> order.compare(a.name, b.name) }
        }

        internal fun definition(raw: RawRecord): OwnFieldsPageRow = definition(raw, Counts())

        private fun definition(raw: RawRecord, c: Counts): OwnFieldsPageRow {
            val data = raw.data
            val rawKind = data.webField("kind") as? JsonPrimitive
            val kind = rawKind?.takeIf { it.isString }?.let { DotNetEnum.parse(it.content, FieldKind.entries) }
                ?: FieldKind.Text
            val choices = data.webField("choices")?.let { list ->
                require(list is JsonArray)
                list.map { require(it is JsonPrimitive && it.isString); it.content }
            }.orEmpty()
            return OwnFieldsPageRow(raw.key.id, data.text("name").orEmpty(), kind, choices, data.bool("isLink") ?: false,
                data.bool("severalPicks") ?: false, c.uses, c.multiple, c.notNumber, c.notDate)
        }

        private fun fits(kind: FieldKind, value: String): Boolean {
            if (DotNetText.trim(value).isEmpty()) return false
            return try { FieldValues.normalize(kind, emptyList(), false, false, value) != null }
            catch (_: IllegalArgumentException) { false }
        }
        private data class Counts(var uses: Int = 0, var multiple: Int = 0, var notNumber: Int = 0, var notDate: Int = 0)
    }
}
