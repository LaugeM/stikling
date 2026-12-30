package app.stikling.core.swap

import app.stikling.core.model.RecordReader
import app.stikling.core.names.EverydayNameBook
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.today.TodayStore
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

private val space = RecordSpace(RecordOwner.Collection, "collection")

internal fun plant(n: Int, fields: String) = swapRow("plants", n, fields)

internal fun swapRow(kind: String, n: Int, fields: String) = RawRecord.read(space, kind,
    """{"id":"00000000-0000-4000-8000-${n.toString().padStart(12, '0')}",$fields}""")

internal suspend fun swapList(vararg rows: RawRecord, language: String = "en"): SwapList {
    val store = TodayStore(JsonObject(rows.groupBy { it.key.kind }.mapValues { (_, entries) -> JsonArray(entries.map { it.data }) }))
    return loadSwap(store, space, RecordReader(TimeZone.UTC), EverydayNameBook(emptyList(), language), language)
}
