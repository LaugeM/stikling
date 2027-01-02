package app.stikling.core.compare

import app.stikling.core.care.SubjectType
import app.stikling.core.crosses.*
import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.shelves.Variegation
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.*
import app.stikling.core.today.*
import kotlinx.datetime.*
import kotlinx.serialization.json.*

/** Language keys are identities, never on-screen fallbacks. An unfamiliar numeric status is shown verbatim. */
data class CompareLabel(val key: String, val values: List<String> = emptyList(), val raw: Boolean = false)
data class ComparedLeaf(val on: LocalDate, val rating: String)
data class ComparedMeasure(val kind: String?, val ownId: String?, val ownName: String?, val length: Boolean, val value: String)
data class ComparedVerdict(val key: String, val reason: String?, val rating: Int?)
data class SeedlingColumn(val id: String, val name: String, val href: String, val propagation: Boolean,
    val photoId: String?, val traits: List<String>, val age: CompareLabel, val status: CompareLabel,
    val leaf: ComparedLeaf?, val measurements: List<ComparedMeasure>, val verdict: ComparedVerdict?)
data class SeedlingComparison(val cross: BreedingCross?, val columns: List<SeedlingColumn>) {
    val needTwo get() = columns.size < 2
    val hasVerdictRow get() = columns.any { it.verdict != null }
}
data class PairCounts(val sown:Int, val cameUp:Int, val alive:Int, val kept:Int, val passed:Int) {
    fun positive() = listOf("CountSown" to sown,"CountCameUp" to cameUp,"CountAlive" to alive,"CountKept" to kept,"CountPassed" to passed).filter { it.second>0 }
}
data class SeedQuantity(val value:String, val grams:Boolean, val about:Boolean)
data class ComparedCross(val id:String,val name:String,val pollinated:LocalDate,val outcome:String?,val pods:Int?,val amount:SeedQuantity?,val counts:PairCounts,
    val unreadablePods: Boolean = false) {
    val href get()="crosses/"+id
}
data class ComparedPair(val title:String,val rows:List<ComparedCross>,val took:Int,val counts:PairCounts) { val count get()=rows.size }

/** These views are read-only even for an editor. The pair page never loads photos or journals. */
class CrossComparisonLoader(private val store:RecordStore, private val space:RecordSpace, private val zone:TimeZone) {
    suspend fun load(includeSeedlingDetails:Boolean,language:String,role:CollectionRole):CrossComparison {
        val kinds=CrossComparison.base + if(includeSeedlingDetails) CrossComparison.details else emptyList()
        return CrossComparison(space,kinds.flatMap { store.list(space,it) },zone,language,role)
    }
}
private enum class CompareVerdict { Keep, Pass, Undecided }
private enum class QuantityUnit { Seeds, Grams }
private fun guidInQuery(s:String):String? {
    val t=s.trim().let { if((it.startsWith('{') && it.endsWith('}')) || (it.startsWith('(') && it.endsWith(')'))) it.substring(1,it.length-1) else it }
    return guid(if(t.length==32) t.substring(0,8)+"-"+t.substring(8,12)+"-"+t.substring(12,16)+"-"+t.substring(16,20)+"-"+t.substring(20) else t)
}
/** Local comparison addresses keep the record kind: a GUID alone need not be unique across kinds. */
fun seedlingChoice(key: RecordKey) = key.kind + "~" + key.id

/** Old web-shaped GUIDs are accepted only when they identify exactly one eligible child. */
fun selectedSeedlings(young: BreedingSeedlings, query: String?): Set<String> {
    val candidates = (young.batches + young.plants).map { it.key }.distinct().groupBy { it.id }
    return query.orEmpty().split(',').mapNotNullTo(linkedSetOf()) { raw ->
        val token = raw.trim()
        val id = guidInQuery(token.substringAfter('~')) ?: return@mapNotNullTo null
        val keys = candidates[id].orEmpty()
        val match = if ('~' in token) keys.singleOrNull { it.kind == token.substringBefore('~') } else keys.singleOrNull()
        match?.let(::seedlingChoice)
    }
}

class CrossComparison(space:RecordSpace, rows:List<RawRecord>, private val zone:TimeZone, private val language:String, role:CollectionRole) {
    companion object {
        val base = listOf("plants","propagations","crosses","seedLots")
        val details = listOf("photos","leaves","timeline","measurements","ownMeasureKinds")
    }
    init { require(space.owner==RecordOwner.Collection && rows.all { it.key.space==space && it.key.kind in base+details }) }
    private val byKind=rows.groupBy { it.key.kind }
    // Normalize only the in-memory view so two spellings of a known field bind to the last value just as in C#.
    private fun asBookRow(r:RawRecord):RawRecord {
        if(r.webId()==r.key.id) return r
        val copy=JsonObject(r.data.filterKeys { !it.isWebField("id") }+("id" to JsonPrimitive(r.webId())))
        return RawRecord.read(r.key.space,r.key.kind,copy.toString())
    }
    private val book=BreedingPages(space,rows.filter { it.key.kind in base }.map(::asBookRow),zone,language,role)
    private fun live(kind:String)=byKind[kind].orEmpty().filter { it.data.text("deletedAt")==null }
    /** A known owner type wins over a bare GUID, including a pot, wish or place whose GUID
     * happens to match a seedling. An old row with no type may still name one unambiguous child. */
    private fun RawRecord.belongsTo(id: String, type: SubjectType, legacyMeasurement: Boolean = false): Boolean {
        if (data.idAt("subjectId") != id) return false
        val raw = data.webField("subjectType")?.takeUnless { it == JsonNull } ?: return id !in book.ambiguousSubjectIds
        val actual = (raw as? JsonPrimitive)?.contentOrNull?.let { DotNetEnum.parse(it, SubjectType.entries, true) }
        if (actual == type) return true
        // The existing web golden vector has historical measurements stamped with the default
        // Plant type on a propagation's own timeline entry. This exception never applies to photos.
        return legacyMeasurement && type == SubjectType.Propagation && actual == SubjectType.Plant && id !in book.ambiguousSubjectIds
    }
    private fun typeOf(batch: Boolean) = if (batch) SubjectType.Propagation else SubjectType.Plant
    private fun newestLeaf(row:RawRecord,batch:Boolean):ComparedLeaf? {
        val bound=row.data.text("acquiredOn")?.let(::LooseDate)
        val parent=if(batch) null else row.data.idAt("fromPropagationId")
        fun inRange(d:LocalDate)=bound==null || when(bound.text.length) {
            4->d.year<=bound.start.year
            7->d.year<bound.start.year || (d.year==bound.start.year && d.month.ordinal<=bound.start.month.ordinal)
            else->d<=bound.start
        }
        val l=live("leaves").filter { leaf->
            leaf.belongsTo(row.webId(), typeOf(batch)) ||
                (parent != null && leaf.belongsTo(parent, SubjectType.Propagation) && inRange(leaf.day("on") ?: MIN_DAY))
        }.maxWithOrNull(compareBy<RawRecord> { it.day("on")?:MIN_DAY }.thenBy { it.stamp("createdAt",zone) })?:return null
        return ComparedLeaf(l.day("on")?:MIN_DAY,l.data.webField("rating").string?.let { DotNetEnum.parse(it,Variegation.entries) }?.name?:"Medium")
    }
    private val photosById by lazy { byKind["photos"].orEmpty().associateBy { it.webId() } }
    private fun photoFor(row: RawRecord, type: SubjectType): String? {
        val id = row.webId()
        chosenSeedlingCover(row, photosById, book.ambiguousSubjectIds)?.let { return it }
        // Without an explicit cover only the subject's own newest photo is eligible.
        return live("photos").filter { it.isLiveForLinks() && it.belongsTo(id, type) && it.data.bool("isReference") != true }
            .maxByOrNull { it.stamp("takenAt", zone) }?.webId()
    }
    private val kindNames by lazy { MeasurementForm.kindNames(byKind["ownMeasureKinds"].orEmpty()) }
    private fun readings(id:String, type: SubjectType):List<ComparedMeasure> {
        val entries=live("timeline").filter { it.belongsTo(id, type) }.mapTo(mutableSetOf()) { it.webId() }
        val rows=live("measurements").filter { it.belongsTo(id, type, legacyMeasurement = true) && it.data.idAt("entryId") in entries }
        val readings=rows.mapNotNull { r->
            val v=MeasurementForm.byEntry(listOf(r),zone,language.startsWith("da",true),kindNames).values.firstOrNull()?.firstOrNull() ?: return@mapNotNull null
            val m=ComparedMeasure(v.kind?.name,v.ownKindId,v.name,v.length,MeasurementAmount.readStored(v.value).display)
            m to r.stamp("measuredAt",zone)
        }
        return readings.groupBy { it.first.kind?:it.first.ownId }.values.map { g->g.maxBy { it.second }.first }
    }
    private fun column(r:RawRecord,c:BreedingCross,batch:Boolean,today:LocalDate):SeedlingColumn {
        val o=r.data; val id=r.webId(); val s=r.subjectModel(batch)
        val work=c.raw.data.text("name")?.let(DotNetText::trim)?.takeIf { it.isNotEmpty() && batch && o.text("nickname").isNullOrBlank() && o.text("cultivar").isNullOrBlank() }
        val name=(work?.let { it+" · " }?:"")+s.displayName(language,list=batch)
        val age=if(batch) {
            val days=maxOf(0,(r.day("startedOn")?:MIN_DAY).daysUntil(today))
            if(days==0) CompareLabel("AgeStartedToday") else CompareLabel("AgeDay",listOf(days.toString()))
        } else {
            val start=o.text("acquiredOn")?.let(::LooseDate)?.start ?:r.stamp("createdAt",zone).toLocalDateTime(zone).date
            CompareLabel(PollenText.age(start,today,language),raw=true)
        }
        val status=if(batch) {
            val stage=o.enumField("stage",PropagationStage.entries,PropagationStage.Started)?.name
            val seed=(s as Propagation).type==PropagationType.Seed
            if(stage==null) CompareLabel(o.webField("stage").toString().trim('"'),raw=true)
            else CompareLabel("Stage"+when { seed && stage=="Started"->"Sown"; seed && stage=="Rooting"->"Germinating"; seed && stage=="Rooted"->"Sprouted"; else->stage })
        } else {
            val status=o.enumField("status",PlantStatus.entries,PlantStatus.Active)
            when {
                o.bool("livesElsewhere")==true -> o.text("livesWith")?.let(DotNetText::trim)?.takeIf(String::isNotEmpty)?.let { CompareLabel("StatusLivesWith",listOf(it)) }?:CompareLabel("StatusNotYours")
                status==PlantStatus.Active && o.idAt("pottedWithPlantId")!=null -> CompareLabel("StatusPottedWithOther")
                status!=null -> CompareLabel("Status"+status.name)
                else -> CompareLabel(o.webField("status").toString().trim('"'),raw=true)
            }
        }
        val verdict=o.webField("verdict").string?.let { DotNetEnum.parse(it, CompareVerdict.entries) }?.let { v ->
            ComparedVerdict(when(v){CompareVerdict.Keep->"VerdictKept";CompareVerdict.Pass->"VerdictPassed";else->"VerdictUndecided"},
                o.text("verdictReason")?.let(DotNetText::trim)?.takeIf(String::isNotEmpty),(o.webField("verdictRating") as? JsonPrimitive)?.intOrNull)
        }
        val traits=(o.webField("traits") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
        return SeedlingColumn(id,name,(if(batch)"propagations/" else "plants/")+id,batch,photoFor(r, typeOf(batch)), traits, age, status, newestLeaf(r,batch), readings(id, typeOf(batch)), verdict)
    }
    fun seedlings(crossId:String,ids:String?,today:LocalDate):SeedlingComparison {
        val c=book.crosses.firstOrNull { it.raw.webId()==guidInQuery(crossId) }?:return SeedlingComparison(null,emptyList())
        val young=book.seedlings(c)
        val want=selectedSeedlings(young, ids)
        return SeedlingComparison(c,young.batches.filter { seedlingChoice(it.key) in want }.map { column(it,c,true,today) }+
            young.plants.filter { seedlingChoice(it.key) in want }.map { column(it,c,false,today) })
    }
    fun pair(crossId:String):ComparedPair? {
        val c=book.crosses.firstOrNull { it.raw.webId()==guidInQuery(crossId) }?:return null
        val rows=book.pair(c).map { x->
            val r=x.raw; val o=r.data; val y=book.seedlings(x)
            val qty=breedingAmountNumber(o.webField("seedAmount"))?.takeIf { !it.startsWith('-') && it.any { ch->ch in '1'..'9' } }
            val pods = o.webField("podsSet")?.takeUnless { it == JsonNull }
            val count = (pods as? JsonPrimitive)?.intOrNull
            ComparedCross(r.webId(),x.fullName,r.day("pollinatedOn")?:MIN_DAY,x.outcome, count,
                qty?.let { SeedQuantity(it,o.enumField("seedAmountUnit",QuantityUnit.entries)==QuantityUnit.Grams,o.bool("seedAmountIsAbout")==true) },
                PairCounts(y.sown,y.cameUp,y.alive,y.kept,y.passed), unreadablePods = pods != null && count == null)
        }
        return ComparedPair(c.title,rows,rows.count { it.outcome=="Took" },PairCounts(rows.sumOf{it.counts.sown},rows.sumOf{it.counts.cameUp},rows.sumOf{it.counts.alive},rows.sumOf{it.counts.kept},rows.sumOf{it.counts.passed}))
    }
}
