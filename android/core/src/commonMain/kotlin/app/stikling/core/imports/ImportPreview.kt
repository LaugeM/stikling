package app.stikling.core.imports

import app.stikling.core.care.CareKind
import app.stikling.core.fields.*
import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.names.*
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.plantform.PlantRecordRules
import app.stikling.core.sync.*
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

class ImportData internal constructor(val space: RecordSpace, val kind: ImportKind, val languages: List<String>, val danish: Boolean,
    val plants: List<RawRecord>, val propagations: List<RawRecord>, val fields: List<RawRecord>, val definitions: ImportDefinitions)

/** Give the screen its two collection lists in one call. Editing is checked before reading any list. */
class ImportPageLoader(private val store: RecordStore, private val ctx: WriteContext) {
    suspend fun load(kind: ImportKind,role: CollectionRole,languages: List<String>): ImportData {
        require(role == CollectionRole.Editor && ctx.space.owner == RecordOwner.Collection) { "role" }
        val plants = store.list(ctx.space,"plants")
        val related = store.list(ctx.space,if(kind==ImportKind.Plants) "ownFields" else "propagations")
        return snapshot(ctx,kind,languages,plants,related)
    }
    companion object {
        internal fun snapshot(ctx: WriteContext,kind: ImportKind,languages: List<String>,plants: List<RawRecord>,related: List<RawRecord>): ImportData {
            require(ctx.space.owner == RecordOwner.Collection)
            val da = languages.firstOrNull()?.substringBefore('-').equals("da",true)
            fun valid(rows: List<RawRecord>,table: String) {
                val ids = mutableSetOf<String>()
                for (raw in rows) {
                    require(raw.key.space==ctx.space && raw.key.kind==table && raw.data.idAt("id")==guid(raw.key.id) && ids.add(raw.key.id))
                    if (!raw.live(ctx) || table=="ownFields") continue
                    names(raw.data,table=="propagations",da)
                    if(table=="plants") {
                        status(raw.data)
                        raw.data.text("acquiredOn")?.let { require(Regex("""[0-9]{4}(-[0-9]{2}(-[0-9]{2})?)?""").matches(it)
                            && ImportCells.date(it,DateOrder.DayFirst,LocalDate(9999,12,31))!=null) }
                    } else raw.data.text("startedOn")?.let(LocalDate::parse)
                }
            }
            valid(plants,"plants"); valid(related,if(kind==ImportKind.Plants) "ownFields" else "propagations")
            val fields = if(kind==ImportKind.Plants) related else emptyList()
            val definitions = if (kind == ImportKind.Plants) {
                val (disputed, agreed) = fields.partition { it.data.isDeletedToOne() }
                ImportDefinitions(OwnFieldsPageLoader.rows(ctx.space, agreed, plants, ctx.zone, da),
                    agreed.filter(RawRecord::isDeleted), disputed)
            } else ImportDefinitions.Empty
            return ImportData(ctx.space,kind,languages,da,plants,if(kind==ImportKind.Propagations) related else emptyList(),fields,definitions)
        }
    }
}

private data class Names(val nick:String?,val genus:String?,val species:String?,val cultivar:String?,val qualifier:String?,val note:String?,val batch:Boolean,val da:Boolean) {
    private val plant get() = Plant("",nickname=nick,genus=genus,species=species,cultivar=cultivar,nameQualifier=NameQualifier.entries.firstOrNull { it.name==qualifier },nameNote=note)
    val botanical get() = plant.copy(nickname=null).takeIf { listOf(genus,species,cultivar,note).any { v->!v.isNullOrBlank() } }
        ?.displayName(if(da) "da" else "en")
    val display get() = nick?.trim()?.takeIf(String::isNotEmpty) ?: botanical ?: if(batch) Propagation("",nameQualifier=plant.nameQualifier)
        .displayName(if(da) "da" else "en") else plant.displayName(if(da) "da" else "en")
    fun similar(other: Names): Boolean {
        fun clean(s:String?)=s?.let(DotNetText::trim)?.ifEmpty { null }?.let(DotNetText::lower)
        fun known(n:Names)=n.species.takeIf { PlantNames.showSpecies(n.qualifier) }
        return clean(nick)!=null && clean(nick)==clean(other.nick) || clean(genus)!=null && clean(genus)==clean(other.genus) &&
            clean(known(this))==clean(known(other)) && clean(cultivar)==clean(other.cultivar) && qualifier==other.qualifier && clean(note)==clean(other.note)
    }
}
private fun <T:Enum<T>> enumWire(raw:JsonObject,name:String,default:String?,entries:List<T>):String? {
    val e=raw.webField(name) ?: return default
    if(e==JsonNull) { require(default==null);return null }
    require(e is JsonPrimitive)
    if(e.isString) DotNetEnum.parse(e.content,entries,ignoreCase=true)?.let { return it.name }
    val number=requireNotNull(e.content.trim().toIntOrNull()) { "Invalid "+name+"." }
    return entries.getOrNull(number)?.name ?: number.toString()
}
private fun status(r:JsonObject)=enumWire(r,"status","Active",PlantStatus.entries)
private fun names(r:JsonObject,batch:Boolean,da:Boolean)=Names(r.text("nickname"),r.text("genus"),r.text("species"),r.text("cultivar"),
    r.webField("nameQualifier").string?.let { DotNetEnum.parse(it, NameQualifier.entries)?.name },r.text("nameNote"),batch,da)

data class CellProblem(val resource: String, val value: String, val fieldName: String? = null)
enum class ParentMatch { NotGiven, Found, NotFound, Several }
class ImportRow internal constructor(val line:Int,val id:String,val name:String,val fields:JsonObject,val place:String?,
    val care: List<Pair<CareKind,LocalDate>>,val own:Map<OwnTarget,String>,val problems:List<CellProblem>,val parent:ParentMatch,
    val parentName:String?,val looksLikeYours:Boolean,val alreadyAdded:Boolean,val cantAdd:String?) {
    val tickedByDefault get() = cantAdd==null && !looksLikeYours && !alreadyAdded
    val canChoose get() = cantAdd==null && !alreadyAdded
}

object ImportPreview {
    /** The dictionary and everyday names stay in memory; no lookup or file transfer is necessary. */
    internal fun readName(input:String?,dict:PlantDictionary,everyday:Map<String,List<NameSuggestion>>): Pair<MutableMap<String,JsonElement>,String?> {
        val fields=mutableMapOf<String,JsonElement>()
        val words=input.orEmpty().split(' ').filter(String::isNotEmpty)
        if(words.isEmpty()) return fields to null
        fun put(key:String,v:String?) { if(v!=null) fields[key]=JsonPrimitive(v) }
        val genus=dict.genera.firstOrNull { it.key==nameKey(words[0]) }
        if(genus==null) {
            for(n in minOf(6,words.size) downTo 1) {
                val matches=everyday[nameKey(words.take(n).joinToString(" "))].orEmpty().distinctBy { Triple(it.genus,it.species,it.cultivar) }
                if(matches.size>1) break
                val match=matches.singleOrNull() ?: continue
                put("genus",match.genus);put("species",match.species);put("cultivar",match.cultivar)
                return fields to words.drop(n).joinToString(" ").ifEmpty { null }
            }
            put("nickname",words.joinToString(" "));return fields to null
        }
        var used=1
        fun longest(entries: List<NameEntry>):NameEntry? {
            for(n in minOf(6,words.size-used) downTo 1) {
                val key=nameKey(words.drop(used).take(n).joinToString(" "))
                val found=entries.firstOrNull { it.key==key } ?: continue
                used+=n;return found
            }
            return null
        }
        put("genus",genus.name.genus)
        val species=longest(dict.species(genus.genus).toList())
        if(species!=null) {put("genus",species.name.genus);put("species",species.name.species)}
        val cultivars=dict.cultivars(genus.genus).filter { species==null || it.species==null || it.species==species.species }.toList()
        longest(cultivars)?.let { c->put("cultivar",c.name.cultivar);if(species==null) put("species",cultivars.filter { it.key==c.key }.map { it.name.species }.distinct().singleOrNull()) }
        return fields to words.drop(used).joinToString(" ").ifEmpty { null }
    }

    private fun roundFour(n:String):String {
        val frac=n.substringAfter('.',"")
        if(frac.length<=4) return n
        val digits=(n.substringBefore('.')+frac.take(4)).toMutableList()
        if(frac[4]>='5') {
            var i=digits.lastIndex
            while(i>=0 && digits[i]=='9') {digits[i]='0';i--}
            if(i<0) digits.add(0,'1') else digits[i]=digits[i]+1
        }
        val s=digits.joinToString("").padStart(5,'0')
        return (s.dropLast(4)+"."+s.takeLast(4)).trimEnd('0').trimEnd('.')
    }

    fun rows(data:ImportData,sheet:ImportSheet,matches:List<ColumnMatch>,order:DateOrder,ctx:WriteContext,
             dictionary:PlantDictionary=PlantDictionary.Empty,everyday:Map<String,List<NameSuggestion>> = emptyMap()):List<ImportRow> {
        require(ctx.space==data.space)
        val batch=data.kind==ImportKind.Propagations
        val today=ctx.now.toLocalDateTime(ctx.zone).date
        val same=FieldNames(data.danish)
        val typed=mutableMapOf<Column,Int>(); val about=mutableListOf<Int>(); val targets=mutableMapOf<Int,OwnTarget>()
        for(i in sheet.headings.indices) {
            val m=matches.getOrNull(i)?:ColumnMatch(Column.AboutLine)
            when {
                m.field==Column.Skip -> Unit
                m.field==Column.OwnField && m.own!=null && !batch -> targets[i]=m.own
                m.field==Column.AboutLine || m.field==Column.OwnField || m.field in typed -> about+=i
                else -> typed[m.field]=i
            }
        }
        val existing=if(batch) data.propagations else data.plants
        val byId=existing.associateBy { it.key.id }
        val known=existing.filter { it.live(ctx) }.map { r->(if(batch) r.data.text("startedOn")?:"0001-01-01" else r.data.text("acquiredOn")) to names(r.data,batch,data.danish) }
        val parents=if(batch) data.plants.filter { it.live(ctx) && status(it.data)=="Active" }.map { it to names(it.data,false,data.danish) } else emptyList()
        return sheet.rows.mapIndexed { index,cells->
            fun get(c:Column)=typed[c]?.let { cells[it] }?.takeIf(String::isNotEmpty)
            val issues=mutableListOf<CellProblem>()
            val unread=mutableSetOf<Int>()
            fun issue(c:Column,key:String) {get(c)?.let { issues+=CellProblem(key,it);unread+=typed.getValue(c) } }
            val (f, tail)=if(get(Column.Genus)==null) readName(get(Column.Name),dictionary,everyday) else mutableMapOf<String,JsonElement>() to null
            fun set(key:String,value:String?) { if(value!=null) f[key]=JsonPrimitive(value) }
            set("genus",get(Column.Genus));set("species",get(Column.Species));set("cultivar",PlantNames.cultivar(get(Column.Cultivar)))
            set("nameNote",get(Column.NameNote))
            get(Column.NameSure)?.let { raw-> when(val q=raw.trim().trimEnd('.').trim().lowercase()) {
                "cf","aff","sp" -> set("nameQualifier",q.replaceFirstChar { it.uppercaseChar() })
                "unknown","name lost","lost","?"->set("nameQualifier","Unknown")
                else->issue(Column.NameSure,"ProblemNameSure")
            } }
            val name=get(Column.Name);val nick=get(Column.Nickname)
            val alternate=name!=null && if(get(Column.Genus)!=null) !same.equal(name,names(JsonObject(f),batch,data.danish).botanical.orEmpty()) else "nickname" in f
            if (nick!=null) {set("nickname",nick);if(alternate && name!=null && !same.equal(nick,name)) unread+=typed.getValue(Column.Name)}
            else if(get(Column.Genus)!=null && alternate) set("nickname",name)
            // The problems are listed in the order the columns are read here, which is the web's
            get(Column.Number)?.let { val n=PlantRecordRules.collectionNumber(it);if(n==null || !PlantRecordRules.validNumber(n)) issue(Column.Number,"ProblemNumber") else set("collectionNumber",n) }
            val care=mutableListOf<Pair<CareKind,LocalDate>>()
            fun day(c:Column,ck:CareKind?=null) = get(c)?.let { v->
                val d=ImportCells.date(v,order,today)
                when {
                    d==null->issue(c,"ProblemDate")
                    (d+when(d.length){4->"-01-01";7->"-01";else->""})>today.toString()->issue(c,"ProblemFuture")
                    c!=Column.GotOn && d.length!=10->issue(c,"ProblemWholeDay")
                    ck!=null->care+=ck to LocalDate.parse(d)
                    else->set(if(batch)"startedOn" else "acquiredOn",d)
                }
            }
            day(Column.GotOn);day(Column.StartedOn)
            if(batch && "startedOn" !in f) set("startedOn",today.toString())
            for((c,key,table) in listOf(Triple(Column.Method,"type",ImportWords.method),Triple(Column.Origin,"origin",ImportWords.origin),
                Triple(Column.Raised,"raisedAs",ImportWords.raised),Triple(Column.Medium,"medium",ImportWords.medium),Triple(Column.Status,"status",ImportWords.status))) {
                val v=get(c)?:continue;val word=ImportCells.value(table,v);if(word==null) issue(c,"Problem"+c.name) else set(key,word)
            }
            set("source",get(Column.Source))
            get(Column.Price)?.let { val n=ImportCells.price(it);if(n==null) issue(Column.Price,"ProblemPrice") else f["pricePaid"]=Json.parseToJsonElement(n) }
            get(Column.HowMany)?.let { val n=it.takeIf { v->v.all { c->c in '0'..'9' } }?.toIntOrNull()
                if(n==null||n<1) issue(Column.HowMany,"ProblemHowMany") else if(batch||n!=1) f[if(batch)"initialCount" else "count"]=JsonPrimitive(n) }
            day(Column.LastWatered,CareKind.Watered);day(Column.LastFed,CareKind.Fertilised);day(Column.LastRepotted,CareKind.Repotted)
            get(Column.Tags)?.let { v-> f["tags"]=JsonArray(v.split(';',',','|').map { tag->tag.split(' ').map(DotNetText::trim).filter(String::isNotEmpty).joinToString(" ") }.filter(String::isNotEmpty).distinctBy(DotNetText::ignoreCaseKey).map(::JsonPrimitive)) }
            var parent=ParentMatch.NotGiven;var parentName:String?=null
            get(Column.Parent)?.let { v->
                val pick=parents.filter { it.second.nick?.let { n->same.equal(n.trim(),v) }==true }.ifEmpty {
                    parents.filter { it.second.botanical?.let { n->same.equal(n,v) }==true } }
                parent=when(pick.size){0->ParentMatch.NotFound;1->ParentMatch.Found;else->ParentMatch.Several}
                if(pick.size==1) {set("parentPlantId",pick[0].first.key.id);parentName=pick[0].second.display}
                else unread+=typed.getValue(Column.Parent)
            }
            val own=mutableMapOf<OwnTarget,String>()
            for((i,t) in targets) if(cells[i].isNotEmpty()) {
                val input=cells[i]
                var problem:String?=null
                val value=when(t.kind) {
                    FieldKind.Number -> runCatching { FieldValues.normalize(t.kind,t.choices,t.link,t.several,input,data.danish) }.getOrNull()
                        ?:ImportCells.price(input)?.let { roundFour(it) }?:run {problem="ProblemOwnNumber";null}
                    FieldKind.Date -> {
                        val date=ImportCells.date(input,order,today)
                        if(date==null) {problem="ProblemOwnDate";null} else if(date.length!=10) {problem="ProblemOwnWholeDay";null} else date
                    }
                    else -> {
                        val parts=if(t.several && t.kind==FieldKind.Choice) {
                            if ('\n' in input || '\r' in input) input.replace('\r','\n').lines()
                            else if(t.choices.any { same.equal(it.trim(),input) }) listOf(input) else input.split(';',',')
                        } else listOf(input)
                        runCatching { FieldValues.normalize(t.kind,t.choices,t.link,t.several,parts.joinToString("\n"),data.danish) }
                            .getOrElse { problem="ProblemOwnTooLong";null }
                    }
                }
                if(value!=null) own[t]=value else problem?.let { unread+=i;issues+=CellProblem(it,input,t.name) }
            }
            val lines=listOfNotNull(get(Column.AboutIt),tail,get(Column.PottedWith)?.let { "Potted with "+it })+
                (about+unread.sorted()).mapNotNull { i->cells[i].takeIf(String::isNotEmpty)?.let { sheet.headings[i]+": "+it } }
            set("notes",lines.joinToString("\n").ifEmpty { null })
            val fields=JsonObject(f);val n=names(fields,batch,data.danish);
            // A row whose record was removed, as after Undo, is added as a new record, as on the web
            var removed=0;var id=sheet.rowId(data.kind,index)
            while(byId[id]?.live(ctx)==false) id=sheet.rowId(data.kind,index,++removed)
            val date=fields.text(if(batch)"startedOn" else "acquiredOn")
            val dup=known.any { (whenAdded,prior)->whenAdded==date && if(batch) same.equal(n.display,prior.display) else n.similar(prior) }
            val cant=when {
                n.nick.isNullOrBlank() && n.genus.isNullOrBlank() && n.qualifier!="Unknown"->"CantAddNoName"
                n.qualifier in listOf("Cf","Aff") && n.species.isNullOrBlank()->"ErrQualifierNeedsSpecies"
                n.qualifier=="Sp" && n.genus.isNullOrBlank()->"ErrQualifierNeedsGenus"
                else->null
            }
            ImportRow(sheet.rowNumbers[index],id,n.display,fields,get(Column.Place)?.split('/')?.map(DotNetText::trim)?.filter(String::isNotEmpty)?.joinToString(" / ")?.ifEmpty { null },
                care,own,issues,parent,parentName,dup,id in byId,cant)
        }
    }
}
