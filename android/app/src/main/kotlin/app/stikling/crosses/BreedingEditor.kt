package app.stikling.crosses

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.crosses.*
import app.stikling.core.edits.EditUnit
import app.stikling.core.model.PromiseOf
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.guid
import app.stikling.edits.EditWords
import app.stikling.edits.NewerVersion
import app.stikling.plantform.GuardForm
import app.stikling.plants.DayField
import app.stikling.problems.Heading
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.Title
import app.stikling.promises.*
import kotlin.uuid.Uuid
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

internal val fieldLabels=mapOf("name" to "WorkingName","podParentName" to "PodParent","podParentPlantId" to "PodParent","pollenParentPlantId" to "PollenParent","pollenParentName" to "PollenParent","pollinatedOn" to "PollinatedOn","method" to "Method","pollenIsStored" to "PollenKind","pollenId" to "WhichPollen","bagged" to "Bagged","flowersPollinated" to "FlowersPollinated","note" to "Note","outcome" to "Outcome","podsSet" to "PodsSet","seedRipeOn" to "SeedRipeOn","seedAmount" to "SeedAmount","seedAmountUnit" to "Unit","seedAmountIsAbout" to "AmountIsAbout","genus" to "HeaderGenus","species" to "HeaderSpecies","cultivar" to "HeaderCultivar","crossId" to "LotCross","source" to "LotSource","sellerId" to "LotSource","collectedOn" to "LotCollectedOn","sowBy" to "LotSowBy","amount" to "LotAmount","amountUnit" to "Unit","amountIsAbout" to "AmountIsAbout","usedUpOn" to "LotUsedUpOn","fromPlantId" to "PollenFrom","fromName" to "PollenFrom","keptIn" to "PollenKeptIn","testedOn" to "TestedOn","sown" to "TestSown","cameUp" to "TestCameUp")

@Composable internal fun FieldChoice(label:String,value:String?,options:List<Pair<String,String>>,enabled:Boolean,
    empty:String?=null,choose:(String?)->Unit){
    var show by rememberSaveable { mutableStateOf(false) }
    Command(label+": "+(options.firstOrNull{it.first==value}?.second ?: empty ?: "—"),enabled){show=true}
    if(show && enabled) AlertDialog(onDismissRequest={show=false},title={Text(label)},text={
        LazyColumn(Modifier.heightIn(max=360.dp)) {
            if(empty!=null) item {Command(empty){choose(null);show=false}}
            items(options){(id,name)->Command(name){choose(id);show=false}}
        }
    },confirmButton={},dismissButton={TextButton(onClick={show=false}){Text(androidx.compose.ui.res.stringResource(android.R.string.cancel))}})
}
@Composable internal fun SwitchRow(label:String,on:Boolean,enabled:Boolean,change:(Boolean)->Unit){
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
        Checkbox(on,onCheckedChange=change,enabled=enabled,modifier=Modifier.semantics{contentDescription=label});Text(label)
    }
}
@Composable internal fun Input(label:String,value:String,enabled:Boolean,single:Boolean=true,onValue:(String)->Unit){
    OutlinedTextField(value=value,onValueChange=onValue,enabled=enabled,singleLine=single,label={Text(label)},modifier=Modifier.fillMaxWidth())
}

@Composable internal fun BreedingEdit(ui:BreedingUi):Unit = with(ui) {
    val kind=when(route.name){"crossEdit"->SeedRecordKind.Cross;"lotEdit"->SeedRecordKind.Lot;else->SeedRecordKind.Pollen}
    if(!p.mayEdit){PageBack();Title(t("ReadOnly"));return@with}
    val existing=when(kind){SeedRecordKind.Cross->p.crosses.map{it.raw};SeedRecordKind.Pollen->p.pollen.map{it.raw};else->p.lots.map{it.raw}}.firstOrNull{it.key.id==route.id}
    val lotStart=if(kind==SeedRecordKind.Lot && route.id==null) BreedingForms.newLot(p,now,route.cross,route.another) else null
    val token=rememberSaveable{Uuid.random().toString()}
    val opened by rememberSaveable { mutableStateOf(existing?.json) }
    val snap=opened?.let{RawRecord.read(p.space,kind.wire,it)}
    if(route.id!=null && snap==null){
        PageBack();Text(t(when(kind){SeedRecordKind.Cross->"NotFound";SeedRecordKind.Lot->"LotNotFound";else->"PollenNotFound"}));return@with
    }
    val defaults=remember(token){when{
        snap!=null -> breedingFields(kind,snap.data)
        kind==SeedRecordKind.Cross -> BreedingForms.newCross(p,now,route.pod,route.donor,route.stored)
        kind==SeedRecordKind.Pollen -> BreedingForms.newPollen(p,now,route.pod)
        else -> requireNotNull(lotStart).fields
    }}
    val original=rememberSaveable{defaults.toString()}
    val derivedAtOpen by rememberSaveable { mutableStateOf(lotStart?.derived?.id) }
    val tombstoneAtOpen by rememberSaveable { mutableStateOf(BreedingEditRules.previousLotJson(lotStart)) }
    var draft by rememberSaveable{mutableStateOf(original)}
    var more by rememberSaveable{mutableStateOf(BreedingForms.more(kind,defaults))}
    var discard by rememberSaveable{mutableStateOf(false)};var deleting by rememberSaveable{mutableStateOf(false)}
    val obj=Json.parseToJsonElement(draft).jsonObject
    val changed=draft!=original
    val enabled=!job.busy
    val leave={ if(!job.busy) { if(changed) discard=true else back() } }
    SideEffect { job.question.opened(token) }
    BackHandler(enabled=changed || job.busy){if(!job.busy) leave()}
    GuardForm("crosses/"+token,p.space.id,null,changed,false,back,saving=job.busy)
    if(lotStart?.redirect!=null && !changed && !job.busy){LaunchedEffect(lotStart.redirect){open("seedlots/"+lotStart.redirect)};return@with}

    fun value(k:String)=obj.word(k)
    fun putAll(add:Map<String,JsonElement>) {draft=JsonObject(obj+add).toString();job.error=null}
    fun setText(k:String,v:String?) {putAll(mapOf(k to (v?.takeIf{it.isNotBlank()}?.let(::JsonPrimitive) ?: JsonNull)))}
    fun label(k:String)=t(fieldLabels[k] ?: "NotSaid")
    val save:()->Unit={
        val invalidInput=when{
            listOf("pollinatedOn","collectedOn","usedUpOn","sowBy","seedRipeOn").any{ key->value(key)?.let{runCatching{ LocalDate.parse(it) }.isFailure}==true } -> "BadDate"
            (kind==SeedRecordKind.Cross && value("pollinatedOn")==null || kind==SeedRecordKind.Pollen && value("collectedOn")==null) -> "BadDate"
            listOf("flowersPollinated","podsSet").any{value(it)?.toIntOrNull()==null && value(it)!=null} -> "ErrCount"
            else -> null}
        if(invalidInput!=null) job.error=t(invalidInput) else{
            val dateFields=JsonObject(obj.mapValues{(k,v)->if(k in setOf("flowersPollinated","podsSet") && v!=JsonNull) JsonPrimitive(v.jsonPrimitive.int) else v})
            val safe=job.question.answers
            var id:String?=null
            run({id=session.save(kind,opened,token,dateFields,route,safe,original,derivedAtOpen,tombstoneAtOpen)},{
                if(snap!=null || kind==SeedRecordKind.Pollen) back() else open((if(kind==SeedRecordKind.Cross)"crosses/" else "seedlots/")+id)
            })
        }
    }
    val words=object:EditWords {
        override fun heading(unit:EditUnit)=unit.fields.map(::label).distinct().joinToString(" / ")
        override fun value(unit:EditUnit,values:JsonObject)=unit.fields.mapNotNull{values.word(it)}.distinct().joinToString(" · ").ifBlank{null}
        override fun reason(reason:Any)=t(errorKey(reason.toString()))
    }
    PageBack(enabled, click = leave)
    Title(t(when(kind){SeedRecordKind.Cross->if(snap==null)"EditNewTitle" else "EditTitle";SeedRecordKind.Lot->if(snap==null)"LotEditNewTitle" else "LotEditTitle";else->if(snap==null)"PollenEditNewTitle" else "PollenEditTitle"}))
    if (kind == SeedRecordKind.Cross && snap == null) Muted(t("EditIntro"))
    else VisualIntro(stringResource(when (kind) {
        SeedRecordKind.Cross -> R.string.r7_cross_intro_log
        SeedRecordKind.Lot -> R.string.r7_cross_intro_lots
        else -> R.string.r7_cross_intro_pollen
    }))
    NewerVersion(job.question,words,enabled,{job.question.bringBack();save()},back)
    val fields=@Composable { k:String ->
        val heading=if(kind==SeedRecordKind.Pollen && k=="amount")t("PollenAmount") else label(k)
        when(k){
            "podParentPlantId","pollenParentPlantId","fromPlantId"->{
                val options=BreedingForms.parentOptions(p,obj,k,t("ParentGone"))
                FieldChoice(heading,guid(value(k)),options,enabled,t("NotInApp")) { chosen ->
                    putAll(BreedingForms.chooseParent(p,obj,k,chosen))
                }
            }
            "podParentName","pollenParentName","fromName" -> {
                val idField=if(k=="fromName") "fromPlantId" else k.removeSuffix("Name")+"PlantId"
                if(BreedingForms.canTypeParent(obj,idField)) {
                    Input(t("TypedNameLabel",heading),value(k).orEmpty(),enabled){typed->if(typed.length<=100)setText(k,typed)}
                }
            }
            "crossId"-> FieldChoice(heading,value(k),p.lotCrossOptions.map{it.raw.key.id to it.fullName},enabled,t("LotNoCross")){setText(k,it)}
            "pollenId"->FieldChoice(heading,value(k),p.storedPollen(snap).map{it.raw.key.id to it.from.label+" · "+pollenLine(it)},enabled,t("NotFromStore")){id->putAll(BreedingForms.pickPollen(p.pollen.firstOrNull{it.raw.key.id==id}))}
            "pollenIsStored"->SwitchRow(t("PollenStored"),value(k)=="true",enabled){putAll(BreedingForms.setStored(it))}
            "seedAmountIsAbout","amountIsAbout"->SwitchRow(heading,value(k)=="true",enabled){putAll(mapOf(k to JsonPrimitive(it)))}
            "bagged"->FieldChoice(heading,value(k),listOf("true" to t("Yes"),"false" to t("No")),enabled,t("NotSaid")){putAll(mapOf(k to (it?.let{v->JsonPrimitive(v=="true")} ?: JsonNull)))}
            "keptIn","method","outcome","amountUnit","seedAmountUnit"->{
                val (prefix,options)=when(k){"keptIn"->"Kept" to listOf("Freezer","Fridge","Room");"method"->"Method" to listOf("Brush","ByHand","Other");"outcome"->"Outcome" to listOf("Took","DidNotTake");else->"Unit" to listOf("Seeds","Grams")}
                val wire=value(k)?.let{options.getOrNull(it.toIntOrNull() ?: -1) ?: it} ?: if(k.endsWith("Unit")) "Seeds" else null
                FieldChoice(heading,wire,options.map{it to t(prefix+it)},enabled,t("NotSaid")){setText(k,it)}
            }
            "source"->{
                val sourceShown=if(snap!=null && value("sellerId")!=null && value(k)==snap.data.word(k))
                    p.lotSource(snap) ?: value(k) else value(k)
                Input(heading,sourceShown.orEmpty(),enabled){typed->putAll(mapOf("source" to JsonPrimitive(typed),"sellerId" to JsonNull))}
                if(p.sellerNames.isNotEmpty())FieldChoice(heading,value(k),p.sellerNames.distinct().map{it to it},enabled,t("NotSaid")){choice->
                    putAll(mapOf("source" to (choice?.let(::JsonPrimitive) ?: JsonNull),"sellerId" to (p.knownSeller(choice)?.let{JsonPrimitive(it.key.id)} ?: JsonNull)))}
            }
            in dateFields -> {
                val currentDate=value(k)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                val desc=w.day(value(k)) ?: t("NotSaid")
                if(!enabled)Fact(heading,desc) else {
                    val last=if(k in setOf("collectedOn","pollinatedOn")) now else null
                    val from=when{ k=="seedRipeOn"->value("pollinatedOn"); k=="usedUpOn" && kind==SeedRecordKind.Pollen->value("collectedOn");else->null }
                    DayField(heading,desc,currentDate ?: now,now,last,from?.let { runCatching { LocalDate.parse(it) }.getOrNull() }) {setText(k,it.toString())}
                    val required=k=="pollinatedOn" || k=="collectedOn" && kind==SeedRecordKind.Pollen
                    if(currentDate!=null && !required)Command(heading+": "+t("NotSaid")){setText(k,null)}
                }
            }
            else -> Input(heading,value(k).orEmpty(),enabled,k!="note"){input->
                val lim=when {k=="name" || kind==SeedRecordKind.Pollen && k=="amount"->80; else->Int.MAX_VALUE}
                if(input.length<=lim)setText(k,input)
            }
        }
    }
    when (kind) {
        SeedRecordKind.Cross -> {
            Panel {
                Heading(t("EditParents"))
                for (k in listOf("podParentPlantId", "podParentName", "pollenParentPlantId", "pollenParentName", "name", "pollinatedOn")) fields(k)
                Command(t("EditMore"), enabled) { more = !more }
                if (more) {
                    for (k in listOf("method", "pollenIsStored")) fields(k)
                    if (value("pollenIsStored") == "true") fields("pollenId")
                    for (k in listOf("bagged", "flowersPollinated", "note")) fields(k)
                }
            }
            if (snap != null) Panel {
                Heading(t("EditOutcome"))
                for (k in listOf("outcome", "podsSet", "seedRipeOn", "seedAmount", "seedAmountUnit", "seedAmountIsAbout")) fields(k)
            }
        }
        SeedRecordKind.Lot -> Panel {
            Heading(t("LotWhat"))
            for (k in listOf("genus", "species", "cultivar", "crossId", "source", "collectedOn", "sowBy", "amount", "amountUnit", "amountIsAbout", "usedUpOn", "note")) fields(k)
        }
        SeedRecordKind.Pollen -> Panel {
            Heading(t("PollenWhat"))
            for (k in listOf("fromPlantId", "fromName", "genus", "species", "collectedOn", "keptIn")) fields(k)
            Command(t("PollenMore"), enabled) { more = !more }
            if (more) for (k in listOf("amount", "usedUpOn", "note")) fields(k)
        }
        else -> Unit
    }
    MainAction(t("Save"), enabled, save)
    if(snap!=null) Command(t("Delete"),enabled){deleting=true}
    if(discard) Confirm(t("DiscardChanges"),t("Discard"),t("Cancel"),{discard=false;back()},{discard=false})
    if(deleting && snap!=null) Confirm(t(when(kind){SeedRecordKind.Cross->"DeleteConfirm";SeedRecordKind.Lot->"LotDeleteConfirm";else->"PollenDeleteConfirm"}),t("Delete"),t("Cancel"),{
        deleting=false;run({session.remove(kind,snap)},back)},{deleting=false})
    if(kind==SeedRecordKind.Pollen && snap!=null){val promises=rememberPromises(PromiseOf.Pollen,snap.key.id,true,true);PromisesCard(promises);PromisesSheets(promises)}
}
private val dateFields=setOf("pollinatedOn","seedRipeOn","sowBy","collectedOn","usedUpOn")
