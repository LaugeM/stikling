package app.stikling.core.imports

import app.stikling.core.fields.FieldKind
import app.stikling.core.fields.OwnFieldWrites
import app.stikling.core.measurements.idAt
import app.stikling.core.measurements.live
import app.stikling.core.model.DotNetText
import app.stikling.core.propagations.PropagationOutcomes
import app.stikling.core.plantform.updatedPast
import kotlinx.serialization.json.JsonPrimitive
import app.stikling.core.rooms.*
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate

data class DateChoice(val order:DateOrder,val ask:Boolean)
data class RowCounts(val total:Int,val selected:Int,val similar:Int,val refused:Int,val missingParent:Int)

object ImportReview {
    fun mayOpen(role:CollectionRole)=role==CollectionRole.Editor
    fun mayPaste(input:String,busy:Boolean)=!busy && DotNetText.trim(input).isNotEmpty()
    fun mayAdvance(sheet:ImportSheet,busy:Boolean)=!busy && sheet.rows.isNotEmpty()
    fun mayAdd(selected:Set<String>,busy:Boolean)=!busy && selected.isNotEmpty()
    fun hasName(matches:List<ColumnMatch>)=matches.any { it.field in setOf(Column.Name,Column.Nickname,Column.Genus) }

    fun dateChoice(sheet:ImportSheet,matches:List<ColumnMatch>,chosen:DateOrder,today:LocalDate):DateChoice {
        val columns=matches.indices.filter { i->matches[i].field in setOf(Column.GotOn,Column.LastWatered,Column.LastFed,Column.LastRepotted,Column.StartedOn) || matches[i].own?.kind==FieldKind.Date }
        val dates=columns.asSequence().flatMap { i->sheet.rows.asSequence().mapNotNull { it.getOrNull(i) } }
        val (inferred, ask) = ImportCells.inspectDates(dates,today)
        return DateChoice(inferred ?: chosen, ask)
    }
    fun counts(rows:List<ImportRow>,selected:Set<String>)=RowCounts(rows.size,rows.count { it.canChoose && it.id in selected },
        rows.count { it.looksLikeYours || it.alreadyAdded },rows.count { it.cantAdd!=null },rows.count { it.parent in setOf(ParentMatch.NotFound,ParentMatch.Several) })

    /** Undo records created by this import and fields it brought back from deletion.
     * History and choices added to previously live fields remain. Newly occupied rooms are retained;
     * removing a place requires both plants and propagations in the current snapshot. */
    fun undo(receipt:ImportChanges,currentRecords:List<RawRecord>,ctx:WriteContext,role:CollectionRole,danish:Boolean):ImportChanges {
        require(mayOpen(role) && ctx.space.owner==RecordOwner.Collection)
        require(currentRecords.all { it.key.space==ctx.space } && receipt.records.all { it.key.space==ctx.space })
        require(ImportJournal.mayUndo(receipt,currentRecords,ctx.zone)) { "Import changed since saving." }
        val original=currentRecords.associateBy { it.key }
        require(original.size==currentRecords.size)
        val current=original.toMutableMap();val touched=linkedSetOf<RecordKey>()
        val made=receipt.records.filter { record ->
            if (record.key.kind == "ownFields") receipt.removesFieldOnUndo(record)
            else record.key in receipt.originals && receipt.originals[record.key] == null
        }
        val createdPlaceKeys=made.filter { it.key.kind=="places" }.mapTo(mutableSetOf()) { it.key }
        fun all(kind:String)=current.values.filter { it.key.kind==kind }
        fun collect(r:RawRecord) {
            // Last guard even if the canonical removal rules change: an import may
            // never delete or edit a place it didn't create. No writes have been
            // persisted yet; any failure rejects the entire undo transaction.
            require(r.key.kind!="places" || r.key in createdPlaceKeys) { "Undo would change another place." }
            current[r.key]=r;touched+=r.key
        }
        fun writes(w:List<RecordWrite>, restore:RawRecord? = null)=w.forEach { when(it) {
            is RecordWrite.New -> collect(it.record)
            is RecordWrite.Edit -> {
                val base = restore ?: current.getValue(it.key)
                require(base.key == it.key)
                collect(base.editToSave(it.edits))
            }
        } }
        for(r in made.filter { it.key.kind in setOf("plants","propagations","careLogs") }) {
            val live=current[r.key]?.takeIf { it.live(ctx) }?:continue
            if(r.key.kind=="propagations") writes(PropagationOutcomes(ctx,role).delete(live))
            else writes(RoundWrites.delete(live,ctx))
        }
        for(r in made.filter { it.key.kind=="ownFields" && current[it.key]?.live(ctx)==true }) {
            // Keep a fresh deletion clock for sync, but put a reactivated definition back
            // exactly as it was before import, including its former choices and unknown fields.
            val before = receipt.originals[r.key]
            if (before != null && before.data.isDeletedToOne()) {
                // Older receipts carry both original deletion spellings. Restore each
                // reader's view; a normal editToSave would silently make them agree.
                val stamp = JsonPrimitive(updatedPast(current.getValue(r.key).data, ctx))
                collect(before.edit(before.data.setEdits("updatedAt", stamp)))
            } else {
                writes(OwnFieldWrites(all("ownFields"),all("plants"),ctx,role,danish).remove(r.key.id), before)
            }
        }
        for(r in made.filter { it.key.kind=="places" }.sortedBy { if(it.data.idAt("roomId")!=null) 0 else 1 }) {
            if(current[r.key]?.live(ctx)!=true) continue
            try { PlaceWrites(all("places"),role,ctx).remove(r.key.id,all("plants"),all("propagations")).forEach(::collect) }
            catch(e:PlaceRefused) { if(e.reason !in listOf(PlaceRefusal.Gone,PlaceRefusal.NotEmpty)) throw e }
        }
        return ImportChanges(touched.map { current.getValue(it) },original,emptyList(),emptyList())
    }
}
