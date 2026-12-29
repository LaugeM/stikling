package app.stikling.core.imports

import app.stikling.core.fields.*
import app.stikling.core.measurements.text
import app.stikling.core.names.*
import app.stikling.core.plantform.FullPlantFormWrites
import app.stikling.core.pots.nameBasedRecordId
import app.stikling.core.propagations.PropagationFormWrites
import app.stikling.core.rooms.*
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.serialization.json.*
import kotlin.uuid.Uuid

/** The UI saves the returned records atomically while checking the collection and these originals.
 * A failed attempt can be rebuilt from a fresh snapshot after a restart. No file or URI is stored. */
class ImportChanges internal constructor(val records:List<RawRecord>,val originals:Map<RecordKey,RawRecord?>,val added:List<String>,val skippedLines:List<Int>)

object ImportActions {
    fun toggle(rows:List<ImportRow>,selected:Set<String>,id:String):Set<String> {
        val row=rows.firstOrNull { it.id==id && it.canChoose }?:return selected
        return if(row.id in selected) selected-row.id else selected+row.id
    }
    fun tickAll(rows:List<ImportRow>)=rows.filter(ImportRow::canChoose).mapTo(linkedSetOf(),ImportRow::id)
    fun change(matches:List<ColumnMatch>,position:Int,choice:ColumnMatch):List<ColumnMatch> {
        require(position in matches.indices && (choice.field==Column.OwnField)==(choice.own!=null))
        return matches.mapIndexed { i,m->when {
            i==position->choice
            choice.field in setOf(Column.AboutLine,Column.Skip)->m
            choice.field==Column.OwnField && choice.own?.id!=m.own?.id->m
            m.field==choice.field->ColumnMatch(Column.AboutLine)
            else->m
        } }
    }

    /** Recheck a fresh collection, then use the same domain writes as the normal forms. */
    fun prepare(data:ImportData,sheet:ImportSheet,matches:List<ColumnMatch>,order:DateOrder,selected:Set<String>,
            ctx:WriteContext,role:CollectionRole,places:List<RawRecord> = emptyList(),
            dictionary:PlantDictionary=PlantDictionary.Empty,everyday:Map<String,List<NameSuggestion>> = emptyMap(),
            confirmedSimilar:Set<String> = emptySet()):ImportChanges {
        require(ctx.space==data.space && role==CollectionRole.Editor && ctx.space.owner==RecordOwner.Collection) { "role" }
        require(places.all { it.key.space==ctx.space && it.key.kind=="places" })
        val rows=ImportPreview.rows(data,sheet,matches,order,ctx,dictionary,everyday)
        require(selected.all { id->rows.any { it.id==id } }) { "sheet" }
        // Do not interpret an old tick as permission to import a look-alike that appeared since the screen opened.
        fun accepted(r:ImportRow)=r.canChoose && (!r.looksLikeYours || r.id in confirmedSimilar)
        require(confirmedSimilar.all { it in selected })
        val wanted=rows.filter { it.id in selected && accepted(it) }
        if (wanted.isNotEmpty()) {
            require(ImportColumns.currentTargets(matches, data.definitions, data.danish) == matches) {
                "Import field changed since review."
            }
        }
        val before=(data.plants+data.propagations+data.fields+places).associateBy { it.key }
        val current=before.toMutableMap()
        val written=linkedSetOf<RecordKey>()
        val added=mutableListOf<String>();val skipped=rows.filter { it.id in selected && !accepted(it) }.mapTo(mutableListOf(),ImportRow::line)
        fun collect(record:RawRecord) { require(record.key.space==ctx.space);current[record.key]=record;written+=record.key }
        fun collectWrites(writes:List<RecordWrite>) {
            for(w in writes) when(w) {
                is RecordWrite.New->{ require(w.record.key !in current) { "id" };collect(w.record) }
                is RecordWrite.Edit->collect(requireNotNull(current[w.key]).editToSave(w.edits))
            }
        }
        fun all(kind:String)=current.values.filter { it.key.kind==kind }
        val fieldIds=mutableMapOf<String,String>()
        for(t in (if(wanted.isEmpty()) emptyList() else matches.mapNotNull { it.own }).distinctBy { it.id }) {
            val n=FieldNames(data.danish)
            val candidates=n.distinct(wanted.mapNotNull { it.own[t] }.flatMap { if(t.several) it.lines() else listOf(it) })
            val choices=candidates.filter { v->v.length<=40 && t.choices.none { c->n.equal(c,v) } }.take(maxOf(0,50-t.choices.size))
            fun fields()=OwnFieldWrites(all("ownFields"),all("plants"),ctx,role,data.danish)
            if(t.existingId==null) {
                val options = if (t.kind == FieldKind.Choice) t.choices + choices else t.choices
                val new = fields().add(t.name, t.kind, options, t.link, t.several)
                // Check the operation itself as well as the reviewed lookup: an add may
                // never quietly become a live-field reuse or an unreviewed reactivation.
                val write = new.writes.singleOrNull()
                require(if (t.restoring == null) write is RecordWrite.New
                    else write is RecordWrite.Edit && new.id == t.restoring.id) { "Import field changed since review." }
                collectWrites(new.writes);fieldIds[t.id]=new.id
            } else {
                val fresh=requireNotNull(data.definitions.live.firstOrNull { it.id==t.existingId }) { "field" }
                require(t.kind==fresh.kind && t.link==fresh.isLink && t.several==fresh.severalPicks)
                fieldIds[t.id]=t.existingId
                if(t.kind==FieldKind.Choice) for(c in choices.filter { s->fresh.choices.none { n.equal(it,s) } }) collectWrites(fields().addChoice(t.existingId,c))
            }
        }
        for(row in wanted) {
            val batch=data.kind==ImportKind.Propagations
            val f=row.fields.toMutableMap()
            var sequence=0
            val context=ctx.copy(newId={
                val i=sequence++
                if(!batch && i==0) row.id else nameBasedRecordId(Uuid.parse(row.id),"entry:"+i)
            })
            if(row.own.isNotEmpty()) f["ownFields"]=buildJsonObject {for((t,v) in row.own) put(requireNotNull(fieldIds[t.id]),v)}
            row.place?.let { text->
                fun add(where:String,room:String?):String {
                    val result=PlaceWrites(all("places"),role,ctx).add(where,room)
                    result.writes.forEach(::collect)
                    return result.id
                }
                try {
                    val room=add(text.substringBefore(" / "),null)
                    val spot=text.substringAfter(" / ","")
                    f["placeId"]=JsonPrimitive(if(spot.isEmpty()) room else add(spot,room))
                } catch(e:PlaceRefused) {
                    if(e.reason !in listOf(PlaceRefusal.Slash,PlaceRefusal.NeedsName)) throw e
                    f["notes"]=JsonPrimitive(listOfNotNull(row.fields.text("notes"),"Room: "+text).joinToString("\n"))
                }
            }
            val writes=if(batch) PropagationFormWrites(context,role).create(row.id,JsonObject(f),parents=data.plants)
                else FullPlantFormWrites.create(JsonObject(f),emptyList(),role,context)
            collectWrites(writes)
            if(!batch) for((ck,day) in row.care) {
                collectWrites(PlantCareWrites(context,role,current.values.toList()).log(row.id,PlantCareEntry(day,ck)))
            }
            added+=row.id
        }
        return ImportChanges(written.map { current.getValue(it) },before.mapValues<RecordKey,RawRecord,RawRecord?> { it.value } + written.associateWith { before[it] },added,skipped)
    }
}
