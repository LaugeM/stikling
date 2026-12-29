package app.stikling.core.tags

import app.stikling.core.plantform.PlantActionWrites
import app.stikling.core.plantform.PlantRow
import app.stikling.core.plantform.formUpdated
import app.stikling.core.sellers.sellerValidationView
import app.stikling.core.storage.*
import app.stikling.core.stock.storedDecimal
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.serialization.json.*

enum class TagMessage { Already, Added, Unchanged, Merged, Renamed }
/** The caller passes a non-null rename to the public-page service only after the local edits succeed. */
data class PageTagRename(val from: String, val to: String)
data class TagResult(val writes: List<RecordWrite>, val message: TagMessage, val count: Int,
                     val name: String, val publicRename: PageTagRename? = null)

object TagActions {
    private val known = (PlantRow.defaults.keys + listOf("id", "createdAt","updatedAt","deletedAt")).associateBy { it.lowercase() }

    // The existing seller view only accepts number tokens in these columns. The web
    // reader also accepts quoted decimals; decode them exactly for validation only.
    private val decimalFields = setOf("pricePaid", "soldPrice", "reservoirFillCm", "lowestTemperature")

    // Validate as the web reads the row. The result is not persisted; the edits on the tags
    // and dates are mapped back onto the real members of the original. Unknown fields stay put.
    private fun view(row: RawRecord): RawRecord {
        val fields = mutableMapOf<String, JsonElement>()
        for ((key, value) in row.data) {
            val name = known[key.lowercase()] ?: key
            // The web's last spelling is a read/validation view, not an authority to move a
            // write (or its history) onto another stored plant. Equivalent GUID casing is fine.
            if (name == "id") {
                val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
                require(guid(text) == row.key.id) { "Ambiguous plant identity" }
            }
            fields[name] = value
        }
        val raw = JsonObject(fields.mapValues { (name, value) ->
            if (name in decimalFields && value is JsonPrimitive && value.isString)
                wireJson.parseToJsonElement(requireNotNull(storedDecimal(value)))
            else value
        })
        val validated = sellerValidationView(raw, plant = true)
        return RawRecord.read(row.key.space,row.key.kind,validated.toString(),validated).also {
            check(it.key == row.key)
        }
    }

    private fun restore(writes: List<RecordWrite>, originals: List<RawRecord>, ctx: WriteContext): List<RecordWrite> {
        val byKey = originals.associateBy { it.key }
        return writes.map { write ->
            if (write !is RecordWrite.Edit) write else {
                val data = byKey.getValue(write.key).data
                write.copy(edits = write.edits.flatMap { edit ->
                    require(edit is JsonEdit.Set)
                    val canonical = (edit.path.single() as JsonStep.Field).name
                    check(canonical in setOf("tags", "createdAt", "updatedAt"))
                    val spellings = data.keys.filter { it.isWebField(canonical) }
                    if (canonical == "updatedAt") {
                        // The web reads the last spelling; sync reads exactly updatedAt.
                        // Correct each clock before comparison: a badly skewed alias must not
                        // reset a different valid timestamp that the local write needs to advance.
                        val old = spellings.mapNotNull { key ->
                            val text = (data[key] as? JsonPrimitive)?.contentOrNull
                            timestamp(text, ctx.zone)?.let { SyncRules.nextUpdatedAt(it, ctx.now) to text }
                        }.maxByOrNull { it.first }?.second
                        data.setEdits(canonical, JsonPrimitive(formUpdated(old, ctx)))
                    } else {
                        // Keep the spelling if there is only one; no present spelling should retain the old tag.
                        spellings.ifEmpty { listOf(canonical) }.map { key -> edit.copy(path = listOf(JsonStep.Field(key))) }
                    }
                })
            }
        }
    }

    fun add(rows: List<RawRecord>, selected: Set<String>, typed: String, language: String,
            role: CollectionRole, ctx: WriteContext): TagResult {
        require(TagPageRules.mayOpen(role) && TagPageRules.canAdd(false,typed,selected))
        require(rows.all { it.key.space == ctx.space && it.key.kind == RecordKinds.plants.name })
        val name = requireNotNull(TagPageRules.clean(typed))
        val selectedIds = selected.mapNotNull(::guid).toSet()
        val byId = rows.associateBy { it.key.id }
        val chosen = TagsPageLoader.read(rows, ctx.zone, language).activePlants.filter { it.id in selectedIds }
            .map { byId.getValue(it.id) }
        val writes = restore(PlantActionWrites.addTags(chosen.map(::view), listOf(name), role, ctx), chosen, ctx)
        val changed = writes.count { it is RecordWrite.Edit }
        return if (changed == 0) TagResult(writes,TagMessage.Already,chosen.size,name)
        else TagResult(writes,TagMessage.Added,changed,name)
    }

    fun rename(rows: List<RawRecord>, from: String, typed: String?, language: String,
               role: CollectionRole, ctx: WriteContext): TagResult {
        require(TagPageRules.mayOpen(role))
        require(rows.all { it.key.space == ctx.space && it.key.kind == RecordKinds.plants.name })
        val name = TagPageRules.clean(typed) ?: return TagResult(emptyList(),TagMessage.Unchanged,0,from)
        val page = TagsPageLoader.read(rows,ctx.zone,language)
        val relevant = rows.filter { r -> r.data.entries.lastOrNull { it.key.isWebField("deletedAt") }?.value.let { it == null || it == JsonNull } }
        val writes = restore(PlantActionWrites.renameTag(relevant.map(::view),from,name,role,ctx),relevant,ctx)
        if (writes.isEmpty()) return TagResult(writes,TagMessage.Unchanged,0,from)
        val merged = TagPageRules.merges(from,name,page.tags)
        val old = requireNotNull(TagPageRules.clean(from))
        return TagResult(writes, if (merged) TagMessage.Merged else TagMessage.Renamed, writes.size, name,
            if (old == name) null else PageTagRename(old,name))
    }
}
