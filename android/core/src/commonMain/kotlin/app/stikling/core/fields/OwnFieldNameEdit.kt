package app.stikling.core.fields

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.edits.EditShape
import app.stikling.core.model.DotNetText
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/** OwnFieldService.RenameAsync(SheetEdit<OwnField>, name). Only the name is edited. */
object OwnFieldNameEdit {
    class NameInUse(val name: String) : Exception()
    private val shape = EditShape()
    private fun part(name: String) = JsonObject(mapOf("name" to JsonPrimitive(name)))
    private fun name(row: RawRecord): String {
        val value = row.data.webField("name")
        if (value == null || value == JsonNull) return ""
        return requireNotNull((value as? JsonPrimitive)?.takeIf { it.isString }?.content)
    }

    fun writes(opened: RawRecord, fields: List<RawRecord>, typed: String, answers: EditAnswers,
               context: WriteContext, role: CollectionRole, danish: Boolean): List<RecordWrite> {
        require(OwnFieldsPageRules.mayOpen(role) && opened.key.space == context.space && opened.key.kind == "ownFields")
        require(fields.all { it.key.space == opened.key.space && it.key.kind == opened.key.kind })
        val target = DotNetText.trim(typed)
        require(target.length in 1..OwnFieldsPageRules.maxNameLength)
        val names = FieldNames(danish)
        fun checkFree(value: String) {
            if (fields.any { it.key != opened.key && it.data.webField("deletedAt").let { d -> d == null || d == JsonNull } &&
                    names.equal(name(it), value) }) throw NameInUse(value)
        }
        checkFree(target)
        val base = EditBase.of(fields.singleOrNull { it.key == opened.key }, opened, answers, context)
        val merged = shape.merge(part(name(opened)), part(target), part(name(base.row)), answers)
            .getValue("name").jsonPrimitive.content
        checkFree(merged) // Also when the chosen newer name belongs to a field that is coming back.
        val current = fields.filterNot { it.key == opened.key } + base.row
        return base.writes(OwnFieldsPageActions(current, emptyList(), context, role, danish).rename(opened.key.id, merged), context)
    }
}
