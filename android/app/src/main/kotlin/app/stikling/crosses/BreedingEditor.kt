package app.stikling.crosses

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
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
import app.stikling.core.model.PromiseOf
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.guid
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
    Row(Modifier.fillMaxWidth().toggleable(value = on, enabled = enabled, role = Role.Checkbox, onValueChange = change)
        .heightIn(min = 48.dp), horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
        Checkbox(on,onCheckedChange=null,enabled=enabled);Text(label)
    }
}
@Composable internal fun Input(
    label: String, value: String, enabled: Boolean, single: Boolean = true,
    keyboard: KeyboardType = KeyboardType.Text, placeholder: String? = null, problem: String? = null, onValue: (String) -> Unit,
) {
    val feedback = if (problem == null) Modifier else {
        val show = remember { BringIntoViewRequester() }
        LaunchedEffect(problem) { show.bringIntoView() }
        Modifier.bringIntoViewRequester(show).semantics { error(problem); liveRegion = LiveRegionMode.Polite }
    }
    OutlinedTextField(value = value, onValueChange = onValue, enabled = enabled, singleLine = single,
        label = { Text(label) }, placeholder = placeholder?.let { { Text(it) } },
        isError = problem != null, supportingText = problem?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        modifier = Modifier.fillMaxWidth().then(feedback))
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
    val openingFields = remember(original) { Json.parseToJsonElement(original).jsonObject }
    val sourceAtOpen by rememberSaveable { mutableStateOf(snap?.takeIf { kind == SeedRecordKind.Lot }?.let(p::lotSource)) }
    val derivedAtOpen by rememberSaveable { mutableStateOf(lotStart?.derived?.id) }
    val redirectAtOpen by rememberSaveable { mutableStateOf(lotStart?.redirect) }
    val tombstoneAtOpen by rememberSaveable { mutableStateOf(BreedingEditRules.previousLotJson(lotStart)) }
    var draft by rememberSaveable{mutableStateOf(original)}
    var more by rememberSaveable{mutableStateOf(BreedingForms.more(kind,defaults))}
    var discard by rememberSaveable{mutableStateOf(false)};var deleteSnapshot by rememberSaveable { mutableStateOf<String?>(null) }
    val obj=Json.parseToJsonElement(draft).jsonObject
    val quantity = kind.quantityField()
    val openingQuantityText by rememberSaveable { mutableStateOf(quantity?.let {
        BreedingForms.displayedAmount(openingFields, it, w.language) ?: openingFields.word(it).orEmpty()
    }) }
    var typedQuantity by rememberSaveable { mutableStateOf<String?>(null) }
    val changed = draft != original || (typedQuantity != null && typedQuantity != openingQuantityText)
    val enabled=!job.busy
    val leave={ if(!job.busy) { if(changed) discard=true else back() } }
    SideEffect { job.question.opened(token) }
    BackHandler(enabled=changed || job.busy){if(!job.busy) leave()}
    GuardForm("crosses/"+token,p.space.id,null,changed,false,back,saving=job.busy)
    if (redirectAtOpen != null && !changed && !job.busy) { LaunchedEffect(redirectAtOpen) { open("seedlots/" + redirectAtOpen) }; return@with }

    fun value(k:String)=obj.word(k)
    fun putAll(add:Map<String,JsonElement>) {draft=JsonObject(obj+add).toString();job.error=null}
    fun setText(k:String,v:String?) {putAll(mapOf(k to (v?.takeIf{it.isNotBlank()}?.let(::JsonPrimitive) ?: JsonNull)))}
    fun label(k:String)=t(fieldLabel(kind, k))
    val save:()->Unit={
        val invalidInput=when{
            listOf("pollinatedOn","collectedOn","usedUpOn","sowBy","seedRipeOn").any{ key->value(key)?.let{runCatching{ LocalDate.parse(it) }.isFailure}==true } -> "BadDate"
            (kind==SeedRecordKind.Cross && value("pollinatedOn")==null || kind==SeedRecordKind.Pollen && value("collectedOn")==null) -> "BadDate"
            else -> null}
        val amountProblem = if (quantity == null || typedQuantity == null || typedQuantity == openingQuantityText) null else
            BreedingEditRules.quantityInputProblem(typedQuantity.orEmpty(), openingQuantityText, obj[quantity + "Unit"])
        if(invalidInput!=null) job.error=t(invalidInput)
        else if (quantity != null && amountProblem != null) {
            job.amountError = t(errorKey(amountProblem))
            job.error = if (amountProblem == "amount") t("FieldError", label(quantity)) else null
        } else{
            val safe=job.question.answers
            var id:String?=null
            run({id=session.save(kind,opened,token,obj,route,safe,original,derivedAtOpen,tombstoneAtOpen,sourceAtOpen)},{
                if(snap!=null || kind==SeedRecordKind.Pollen) back() else open((if(kind==SeedRecordKind.Cross)"crosses/" else "seedlots/")+id)
            })
        }
    }
    val words = editWords(kind)
    PageBack(enabled, click = leave)
    Title(t(when(kind){SeedRecordKind.Cross->if(snap==null)"EditNewTitle" else "EditTitle";SeedRecordKind.Lot->if(snap==null)"LotEditNewTitle" else "LotEditTitle";else->if(snap==null)"PollenEditNewTitle" else "PollenEditTitle"}))
    if (kind == SeedRecordKind.Cross && snap == null) Muted(t("EditIntro"))
    else VisualIntro(stringResource(when (kind) {
        SeedRecordKind.Cross -> R.string.r7_cross_intro_log
        SeedRecordKind.Lot -> R.string.r7_cross_intro_lots
        else -> R.string.r7_cross_intro_pollen
    }))
    NewerVersion(job.question,words,enabled,{job.question.bringBack();save()},removed)
    val fields=@Composable { k:String ->
        val heading=label(k)
        when(k){
            "podParentPlantId","pollenParentPlantId","fromPlantId"->{
                val options = BreedingForms.parentOptions(p, obj, k, t("ParentGone"), w::parentElsewhere)
                FieldChoice(heading,guid(value(k)),options,enabled,t("NotInApp")) { chosen ->
                    putAll(BreedingForms.chooseParent(p,obj,k,chosen))
                }
            }
            "podParentName","pollenParentName","fromName" -> {
                val idField=if(k=="fromName") "fromPlantId" else k.removeSuffix("Name")+"PlantId"
                if(BreedingForms.canTypeParent(obj,idField)) {
                    Input(t("TypedNameLabel",heading),value(k).orEmpty(),enabled,placeholder=t("TypedNamePlaceholder")){typed->if(typed.length<=100)setText(k,typed)}
                }
            }
            "crossId"-> FieldChoice(heading,BreedingForms.referenceId(obj,k),p.lotCrossOptions.map{it.raw.key.id to it.name},enabled,t("LotNoCross")){setText(k,it)}
            "pollenId"->FieldChoice(heading,BreedingForms.referenceId(obj,k),p.storedPollen(snap).map{it.raw.key.id to listOfNotNull(it.from.label, pollenLine(it).ifBlank { it.raw.data.word("amount").orEmpty() }.takeIf(String::isNotBlank)).joinToString(" · ")},enabled,t("NotFromStore")){id->putAll(BreedingForms.pickPollen(p.pollen.firstOrNull{it.raw.key.id==id}))}
            "pollenIsStored" -> FieldChoice(heading, if (value(k)=="true") "stored" else "fresh",
                listOf("fresh" to t("PollenFresh"), "stored" to t("PollenStored")), enabled) {
                putAll(BreedingForms.setStored(it == "stored"))
            }
            "seedAmountIsAbout","amountIsAbout"->SwitchRow(heading,value(k)=="true",enabled){putAll(mapOf(k to JsonPrimitive(it)))}
            "bagged"->FieldChoice(heading,value(k),listOf("true" to t("Yes"),"false" to t("No")),enabled,t("NotSaid")){putAll(mapOf(k to (it?.let{v->JsonPrimitive(v=="true")} ?: JsonNull)))}
            "keptIn","method","outcome","amountUnit","seedAmountUnit"->{
                val (prefix, options) = breedingChoices.getValue(k)
                val empty = when (k) { "outcome" -> t("OutcomeNotKnown"); "seedAmountUnit", "amountUnit" -> null; else -> t("NotSaid") }
                FieldChoice(heading, breedingOption(k, value(k)), options.map { it to t(prefix+it) }, enabled, empty) { setText(k,it) }
            }
            "source"->{
                val sameSource = snap != null && obj["sellerId"] == openingFields["sellerId"] && obj[k] == openingFields[k]
                val sourceShown = if (sameSource) sourceAtOpen ?: value(k) else value(k)
                Input(heading,sourceShown.orEmpty(),enabled,placeholder=t("LotSourcePlaceholder")){typed->if(typed.length <= 100) putAll(mapOf("source" to JsonPrimitive(typed),"sellerId" to JsonNull))}
                if(p.sellerNames.isNotEmpty())FieldChoice(heading,sourceShown,p.sellerNames.distinct().map{it to it},enabled,t("NotSaid")){choice->
                    // The web datalist selects text, not an arbitrary identity among namesakes.
                    putAll(mapOf("source" to (choice?.let(::JsonPrimitive) ?: JsonNull),"sellerId" to JsonNull))}
            }
            in breedingDates -> {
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
            kind.quantityField() -> {
                // Preserve the exact input separately from JSON: even a stored string "12.000" is
                // shown as "12" at opening, and typing "12.000" afterwards is a new, ambiguous token.
                Input(heading, typedQuantity ?: openingQuantityText.orEmpty(), enabled, keyboard = KeyboardType.Decimal, problem = job.amountError) {
                    typedQuantity = it
                    job.amountError = null
                    if (it == openingQuantityText) putAll(mapOf(k to (openingFields[k] ?: JsonNull))) else setText(k, it)
                }
            }
            else -> Input(heading, value(k) ?: obj[k]?.takeIf { it != JsonNull && k in setOf("podsSet", "flowersPollinated") }?.toString().orEmpty(), enabled, k!="note",
                keyboard = if (k == "flowersPollinated" || k == "podsSet") KeyboardType.Number else KeyboardType.Text,
                placeholder = when {
                    k == "name" -> t("WorkingNamePlaceholder")
                    kind == SeedRecordKind.Cross && k == "note" -> t("NotePlaceholder")
                    kind == SeedRecordKind.Pollen && k == "amount" -> t("PollenAmountPlaceholder")
                    else -> null
                }){input->
                val lim=when {k=="name" || kind==SeedRecordKind.Pollen && k=="amount"->80; kind==SeedRecordKind.Pollen && k=="genus"->60; else->Int.MAX_VALUE}
                if(input.length<=lim)setText(k,input)
            }
        }
    }
    when (kind) {
        SeedRecordKind.Cross -> {
            Panel {
                Heading(t("EditParents"))
                for (k in listOf("podParentPlantId", "podParentName", "pollenParentPlantId", "pollenParentName")) fields(k)
                if (p.isSelf(obj)) Muted(t("SelfNote"))
                fields("name"); Muted(t("WorkingNameHint"))
            }
            Panel {
                Heading(t("EditHow")); fields("pollinatedOn")
                Command(t("EditMore"), enabled) { more = !more }
                Muted(listOfNotNull(breedingOption("method", value("method"))?.let { t("Method" + it) },
                    t("PollenStored").takeIf { value("pollenIsStored") == "true" }).joinToString(" · ").ifBlank { t("FormSectionNotSet") })
                if (more) {
                    for (k in listOf("method", "pollenIsStored")) fields(k)
                    if (value("pollenIsStored") == "true" && p.storedPollen(snap).isNotEmpty()) fields("pollenId")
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
            LotNameFields(ui, obj) { changes ->
                if (enabled) putAll(changes.mapValues { (_, text) ->
                    text.takeIf { it.isNotBlank() }?.let(::JsonPrimitive) ?: JsonNull
                })
            }
            Muted(t("LotNameHint")); fields("crossId"); Muted(t("LotCrossHint"))
            Heading(t("LotWhere"))
            for (k in listOf("source", "collectedOn", "sowBy", "amount", "amountUnit", "amountIsAbout")) fields(k)
            if (snap != null) { fields("usedUpOn"); Muted(t("LotUsedUpHint")) }
            fields("note")
        }
        SeedRecordKind.Pollen -> Panel {
            Heading(t("PollenWhat"))
            fields("fromPlantId"); fields("fromName"); fields("genus"); Muted(t("PollenGenusHint"))
            for (k in listOf("collectedOn", "keptIn")) fields(k)
            Command(t("PollenMore"), enabled) { more = !more }
            Muted(value("amount")?.takeIf(String::isNotBlank) ?: t("FormSectionNotSet"))
            if (more) { fields("amount"); fields("usedUpOn"); Muted(t("PollenUsedUpHint")); fields("note") }
        }
        else -> Unit
    }
    MainAction(t("Save"), enabled, save)
    Command(t("Cancel"), enabled, leave)
    if (snap != null) Command(t("Delete"), enabled) {
        deleteSnapshot = job.nextDelete?.takeIf { it.key == snap.key }?.json ?: existing?.json ?: snap.json
        job.nextDelete = null
    }
    if(discard) Confirm(t("DiscardChanges"),t("Discard"),t("Cancel"),{discard=false;back()},{discard=false})
    deleteSnapshot?.let { json ->
        val shown = RawRecord.read(p.space, kind.wire, json)
        val title = t(when(kind){SeedRecordKind.Cross->"DeleteConfirm";SeedRecordKind.Lot->"LotDeleteConfirm";else->"PollenDeleteConfirm"})
        val yes = { deleteSnapshot = null; remove(kind, shown, removed) }
        val no = { deleteSnapshot = null }
        if (opened == json) Confirm(title, t("Delete"), t("Cancel"), yes, no)
        else AlertDialog(onDismissRequest = no, title = { Text(title) }, text = {
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                item { Text(stringResource(R.string.newer_title)) }
                items(breedingReviewUnits(kind)) { unit -> Fact(words.heading(unit), words.value(unit, shown.data)) }
            }
        }, confirmButton = { TextButton(onClick = yes) { Text(t("Delete")) } },
            dismissButton = { TextButton(onClick = no) { Text(t("Cancel")) } })
    }
    if(kind==SeedRecordKind.Pollen && snap!=null){val promises=rememberPromises(PromiseOf.Pollen,snap.key.id,true,true);PromisesCard(promises);PromisesSheets(promises)}
}
