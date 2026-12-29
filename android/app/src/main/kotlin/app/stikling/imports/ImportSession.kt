package app.stikling.imports

import app.stikling.core.imports.*
import app.stikling.core.today.RecordWrite
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.RecordOwner
import app.stikling.core.sync.guid
import app.stikling.core.storage.RawRecord
import app.stikling.moving.TransferSession
import kotlinx.serialization.json.*

internal fun TransferSession.preview(data:ImportData,sheet:ImportSheet,matches:List<ColumnMatch>,order:DateOrder) =
    ImportPreview.rows(data,sheet,matches,order,context(),dictionary,everydayIndex)

internal suspend fun TransferSession.add(kind:ImportKind,sheet:ImportSheet,matches:List<ColumnMatch>,order:DateOrder,
    approved:List<ImportRow>,keep:(ImportChanges)->Unit):ImportChanges = write {
    val data=importing(kind)
    val ids=approved.mapTo(mutableSetOf()) { it.id }
    val ctx = context()
    val fresh=ImportPreview.rows(data,sheet,matches,order,ctx,dictionary,everydayIndex).filter { it.id in ids }.associateBy { it.id }
    // A changed parent, a new duplicate, or a now-blocked row requires a new preview; never infer consent.
    check(approved.all { before -> val now=fresh[before.id]; now!=null && now.canChoose && now.fields==before.fields &&
        now.place==before.place && now.own==before.own && now.care==before.care && now.parent==before.parent &&
        now.parentName==before.parentName && now.looksLikeYours==before.looksLikeYours })
    val receipt=ImportActions.prepare(data,sheet,matches,order,ids,ctx,role,store.list(active.space,"places"),
        dictionary,everydayIndex,approved.filter { it.looksLikeYours }.mapTo(mutableSetOf()){it.id})
    check(receipt.records.all { store.find(it.key)==receipt.originals[it.key] })
    // Keep a recovery receipt before the one atomic transaction. A recovered receipt is reconciled before offering Undo.
    keep(receipt)
    receipt.records.map { RecordWrite.New(it) } to receipt
}

// A later entry can point to an imported subject through a list or a map, including
// fields added by a newer client. Keep only the rows needed by undo and recovery.
private fun JsonElement.references(ids: Set<String>): Boolean = when (this) {
    is JsonObject -> any { (key, value) -> guid(key) in ids || value.references(ids) }
    is JsonArray -> any { it.references(ids) }
    is JsonPrimitive -> guid(content) in ids
}

private suspend fun TransferSession.importSnapshot(receipt: ImportChanges): List<RawRecord> {
    val ids = receipt.added.toSet()
    val full = setOf("plants", "propagations", "ownFields", "careLogs", "places", "timeline")
    return RecordKinds.all.filter { it.owner == RecordOwner.Collection }.flatMap { kind ->
        val rows = store.list(active.space, kind.name)
        if (kind.name in full) rows else rows.filter { it.data.references(ids) }
    }
}

private fun ImportChanges.intact(now: List<RawRecord>): Boolean {
    val written = records.associateBy { it.key }
    val ids = added.toSet()
    val current = now.associateBy { it.key }
    return records.all { current[it.key] == it } &&
        now.none { it.key !in written && it.data.references(ids) }
}

internal suspend fun TransferSession.restoreImport(journal:ImportJournal):Pair<ImportRecovery,Boolean> = store.withPullLock {
    val now=importSnapshot(journal.receipt)
    val result=journal.recover(now)
    result to (result==ImportRecovery.Imported && journal.receipt.intact(now) && ImportJournal.mayUndo(journal.receipt,now,zone))
}

internal suspend fun TransferSession.undo(receipt:ImportChanges,keep:(ImportChanges)->Unit={}):ImportChanges = write {
    val now=importSnapshot(receipt)
    check(receipt.intact(now))
    // ImportReview checks after-images plus child places in this same locked snapshot.
    val changes=ImportReview.undo(receipt,now,context(),role,language.startsWith("da"))
    keep(changes)
    changes.records.map { RecordWrite.New(it) } to changes
}

internal fun encodeMatch(m:ColumnMatch)=buildJsonObject {
    put("field",m.field.name);m.own?.let { o-> put("name",o.name);put("kind",o.kind.name)
        o.existingId?.let { put("id",it) };put("choices",JsonArray(o.choices.map(::JsonPrimitive)))
        put("link",o.link);put("several",o.several) }
}
internal fun decodeMatch(el:JsonElement):ColumnMatch {
    val o=el.jsonObject;return ColumnMatch(Column.valueOf(o.getValue("field").jsonPrimitive.content),
        o["name"]?.let { OwnTarget(it.jsonPrimitive.content,app.stikling.core.fields.FieldKind.valueOf(o.getValue("kind").jsonPrimitive.content),
            o["id"]?.jsonPrimitive?.content,o.getValue("choices").jsonArray.map{value->value.jsonPrimitive.content},
            o.getValue("link").jsonPrimitive.boolean,o.getValue("several").jsonPrimitive.boolean) })
}
