package app.stikling.core.plants

import app.stikling.core.model.displayNameOrder
import app.stikling.core.plantform.LineageNotes
import app.stikling.core.today.displayName
import app.stikling.core.storage.webField
import kotlinx.serialization.json.JsonNull

/** Other plants in the Family card exclude the open plant. The linked list includes it. */
data class PlantCollectorOrigin(val fact: LineageNotes.Fact?, val code: String?, val others: List<PlantRow>) {
    companion object {
        internal suspend fun read(reader: PlantReader, focus: PlantRow, rows: List<PlantRow>, language: String): PlantCollectorOrigin {
            // Most profiles have neither a parent nor a code. Do not fetch seed lots and crosses just to show nothing.
            val parent = focus.data.webField("parentPlantId")
            if ((parent == null || parent == JsonNull) && LineageNotes.codeKey(focus.plant.nameNote) == null)
                return PlantCollectorOrigin(null, null, emptyList())
            val id = focus.plant.id
            val origins = LineageNotes.read(reader.store, reader.space, language)
            val origin = origins.plant(id)
            val matching = origin.code?.let(origins::sharing).orEmpty()
            val others = rows.filter { it.plant.id != id && it.plant.id in matching }
                .sortedWith(compareBy(displayNameOrder(language)) { it.plant.displayName(language) })
            return PlantCollectorOrigin(origin.fact, origin.code, others)
        }
    }
}
