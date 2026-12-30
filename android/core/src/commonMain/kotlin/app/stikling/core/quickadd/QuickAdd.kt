package app.stikling.core.quickadd

import app.stikling.core.imports.ImportPreview
import app.stikling.core.model.*
import app.stikling.core.names.*
import app.stikling.core.plantform.*
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

data class QuickPlant(
    val index: Int, val name: String, val everyday: String?, val notes: String?,
    val alreadyHave: Boolean, val fields: JsonObject,
)

/** Use the same name reader as the Name column of a spreadsheet. Keep repeated entries separate. */
fun quickPlants(
    text: String, dictionary: PlantDictionary, everyday: Map<String, List<NameSuggestion>>,
    book: EverydayNameBook, language: String, stored: List<RawRecord>, reader: RecordReader,
): List<QuickPlant> {
    val existing = stored.mapNotNull { row -> reader.decode<Plant>(row.data)?.let { FormPlant(it, row.data) } }
    return text.split('\n', '\r', ',', ';').map(String::trim).filter(String::isNotEmpty).mapIndexed { index, item ->
        val (fields, notes) = ImportPreview.readName(item, dictionary, everyday)
        if (notes != null) fields["notes"] = JsonPrimitive(notes)
        fun field(key: String) = fields[key]?.jsonPrimitive?.content
        val plant = Plant("", field("nickname"), field("genus"), field("species"), field("cultivar"))
        val called = if (plant.nickname == null) book.of(plant.genus, plant.species, plant.cultivar) else null
        QuickPlant(index, plant.displayName(language), called, notes,
            PlantFormChecks.sameName(plant, existing, language).isNotEmpty(), JsonObject(fields))
    }
}

/** The first plant doubles as a receipt if the process stops after the transaction commits. */
fun quickWrites(
    firstId: String, rows: List<QuickPlant>, location: String, places: Places,
    role: CollectionRole, ctx: WriteContext,
): List<RecordWrite> {
    require(rows.isNotEmpty())
    val place = PlaceFormWrites.placeId(location, null, places, role, ctx)
    val today = ctx.now.toLocalDateTime(ctx.zone).date
    var first = true
    val batch = ctx.copy(newId = { if (first) { first = false; firstId } else ctx.newId() })
    return buildList {
        addAll(place.writes)
        for (row in rows) {
            val fields = buildJsonObject {
                row.fields.forEach { (key, value) -> put(key, value) }
                place.id?.let { put("placeId", it) }
                put("acquiredOn", today.toString())
            }
            addAll(FullPlantFormWrites.create(fields, emptyList(), role, batch))
        }
    }
}
