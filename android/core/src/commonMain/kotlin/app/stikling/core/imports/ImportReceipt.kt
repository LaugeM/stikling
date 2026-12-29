package app.stikling.core.imports

import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import kotlinx.serialization.json.*

/** A local undo receipt. Only the touched records are copied; an import may have read the whole collection.
 * The storage layer accepts it only inside the private, collection-bound draft that produced it. */
object ImportReceipt {
    fun encode(change:ImportChanges):String = buildJsonObject {
        put("rows",buildJsonArray { change.records.forEach { raw ->
            add(buildJsonObject { put("kind",raw.key.kind);put("after",raw.json)
                change.originals[raw.key]?.let { put("before",it.json) } })
        } })
        put("added",JsonArray(change.added.map(::JsonPrimitive)))
        put("skipped",JsonArray(change.skippedLines.map(::JsonPrimitive)))
    }.toString()
    fun decode(space:RecordSpace,text:String):ImportChanges {
        val root=Json.parseToJsonElement(text).jsonObject
        val pairs=root.getValue("rows").jsonArray.map { element->
            val row=element.jsonObject;val kind=row.getValue("kind").jsonPrimitive.content
            val after=RawRecord.read(space,kind,row.getValue("after").jsonPrimitive.content)
            val before=row["before"]?.jsonPrimitive?.content?.let { RawRecord.read(space,kind,it) }
            require(before==null || before.key==after.key)
            after to before
        }
        require(pairs.distinctBy { it.first.key }.size == pairs.size)
        return ImportChanges(pairs.map { it.first }, pairs.associate { it.first.key to it.second },
            root.getValue("added").jsonArray.map { it.jsonPrimitive.content },
            root.getValue("skipped").jsonArray.map { it.jsonPrimitive.int })
    }
}
