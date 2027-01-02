package app.stikling.crosses

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.KeyboardType
import app.stikling.R
import app.stikling.core.compare.*
import app.stikling.core.crosses.*
import app.stikling.core.model.PromiseOf
import app.stikling.core.plants.PlantPicture
import app.stikling.core.storage.RawRecord
import app.stikling.plantform.GuardForm
import app.stikling.plants.DayField
import app.stikling.plants.LocalPhoto
import app.stikling.problems.Heading
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.Title
import app.stikling.promises.*
import app.stikling.settings.LocalUnits
import kotlin.uuid.Uuid
import kotlinx.datetime.LocalDate

@Composable internal fun Comparisons(ui:BreedingUi):Unit = with(ui) {
    val model=compare ?: return@with
    val id=route.id ?: return@with
    if(route.name=="pair"){
        val pair=model.pair(id)
        if(pair==null){Text(t("NotFound"));return@with}
        Title(t("PairTitle")); Muted(pair.title)
        Text(pair.totalLine(w))
        for(c in pair.rows){
            Panel {
                Command(c.name){open(c.href)}
                Text(w.day(c.pollinated.toString()).orEmpty())
                Fact(t("Outcome"), c.outcome?.let { t("Outcome" + it) } ?: t("OutcomeNotKnown"))
                c.pods?.let{Text(w.get("PairPods",it,listOf(it.toString())))}
                if (c.unreadablePods) Fact(t("PodsSet"), t("ErrCount"))
                c.amount?.let{Text(t("PairSeed",it.show(w,w.language=="da")))}
                c.counts.positive().forEach{(key,n)->Text(t(key,n))}
            }
        }
    }else{
        val selection=model.seedlings(id,route.ids,now)
        val cross=selection.cross
        Title(t("CompareTitle")); cross?.let { Muted(it.name) }
        if(selection.needTwo){Text(t("CompareNeedTwo"));MainAction(t("CompareBack")){open("crosses/"+id)};return@with}
        val inches=LocalUnits.current.inches
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val width = if (LocalDensity.current.fontScale >= 1.5f) maxWidth else
                if (maxWidth < 500.dp) maxWidth * 0.84f else (maxWidth - 12.dp) / 2
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (c in selection.columns) Column(Modifier.width(width)) {
                    CompareCard(ui, c, selection.hasVerdictRow, inches)
                }
            }
        }
    }
}

@Composable
private fun CompareCard(ui: BreedingUi, c: SeedlingColumn, hasVerdict: Boolean, inches: Boolean) = with(ui) {
    Panel {
        Heading(c.name)
        val photo = c.photoId
        if (photo == null) Text(t("CompareNoPhoto")) else {
            val label = stringResource(R.string.plants_photo, c.name)
            LocalPhoto(app.media, p.space, PlantPicture(photo, null, null), c.name,
                Modifier.fillMaxWidth().height(192.dp).clickable(role = Role.Button) { open(c.href) }
                    .semantics { contentDescription = label }, large = true, inRow = true, fetchFull = { app.sync.fetchFullPhoto(p.space, it) })
        }
        Command(c.name){open(c.href)}
        Text(t(if(c.propagation)"CompareKindSeedling" else "CompareKindPlant"))
        Fact(t("TraitsHeading"),c.traits.joinToString(" · ").ifBlank{t("NoTraits")})
        Fact(t("CompareAge"),c.age.show(w));Fact(t("CompareStatus"),c.status.show(w))
        Fact(t("CompareLeaf"),c.leaf?.show(w){w.day(it.toString()).orEmpty()} ?: t("CompareNothing"))
        if(hasVerdict) Fact(t("CompareVerdict"),c.verdict?.show(w) ?: t("CompareNothing"))
        Fact(t("CompareMeasure"),c.measurements.joinToString(" · "){it.show(w,inches,w.language=="da",if(inches) "in" else "cm")}.ifBlank{t("CompareNothing")})
    }
}

@Composable internal fun LotDetails(ui:BreedingUi):Unit = with(ui){
    val lot=p.lots.firstOrNull{it.raw.key.id==route.id}
    var opening by rememberSaveable{mutableStateOf<String?>(null)}
    var originalDay by rememberSaveable{mutableStateOf(now.toString())}
    var day by rememberSaveable{mutableStateOf(now.toString())}
    var sown by rememberSaveable{mutableStateOf("")}
    var up by rememberSaveable{mutableStateOf("")}
    var note by rememberSaveable{mutableStateOf("")}
    var discard by rememberSaveable{mutableStateOf(false)}
    var conflictFor by rememberSaveable { mutableStateOf<String?>(null) }
    val close = { opening=null; discard=false; conflictFor=null; job.error=null; Unit }
    val start = {
        job.error=null; originalDay=now.toString(); day=originalDay; sown=""; up=""; note=""
        opening=Uuid.random().toString(); Unit
    }
    val dirty=opening!=null && (sown.isNotEmpty() || up.isNotEmpty() || note.isNotEmpty() || day!=originalDay)
    val leave:()->Unit = {
        if(!job.busy) {
            if(opening==null) back() else if(dirty) discard=true else close()
        }
    }
    // Both visible and system Back go through exactly the same draft and saving protection.
    BackHandler(enabled=opening!=null || job.busy){leave()}
    opening?.let { token->GuardForm("germination/"+token,p.space.id,null,dirty,false,close,saving=job.busy) }
    PageBack(!job.busy, returningToDraftOwner = lot?.title?.takeIf { opening != null }, click = leave)
    if(discard)Confirm(t("DiscardChanges"),t("Discard"),t("Cancel"),close,{discard=false})
    if(lot==null){Text(t("LotNotFound"));return@with}
    val id=lot.raw.key.id;val o=lot.raw.data;val used=lot.isUsedUp
    val enabled=opening==null && !job.busy
    Title(lot.title)
    val stock = amount(lot.raw, "amount")
    if (!stock.isNullOrBlank()) Muted(t("LotAmount") + ": " + stock)
    else VisualIntro(stringResource(R.string.r7_cross_intro_lots))
    if(p.mayEdit){
        Command(t("Edit"),enabled){open("seedlots/"+id+"/edit")}
        if (opening == null) MainAction(t("SowFromLot"), enabled) { open("propagations/new?lot="+id) }
        else Command(t("SowFromLot"), enabled) { open("propagations/new?lot="+id) }
        Command(t(if(used)"MarkNotUsedUp" else "MarkUsedUp"),enabled){run({session.used(lot.raw,!used)},{})}
    }
    lot.cross?.let{Command(t("LotCross")+": "+it.fullName,enabled){open("crosses/"+it.raw.key.id)}}
    val source=p.lotSource(lot.raw);val seller=p.seller(o.word("sellerId"))
    if(seller!=null && source!=null) Command(t("LotSource")+": "+source,enabled){open("sellers/"+seller.key.id)} else Fact(t("LotSource"),source)
    for((k,l) in listOf("collectedOn" to "LotCollectedOn","sowBy" to "LotSowBy","usedUpOn" to "LotUsedUpOn"))Fact(t(l),w.day(o.word(k)))
    if(lot.testPercents.isNotEmpty())Fact(t("GerminationLabel"),lot.testPercents.joinToString(", "){(percent,on)->t("GerminationResult",percent,w.day(on))})
    Fact(t("Note"),o.word("note"))
    Heading(t("TestsHeading"))
    if(lot.tests.isEmpty())Text(t("TestsEmpty"))
    var confirm by rememberSaveable {mutableStateOf<String?>(null)}
    for(test in lot.tests){
        Panel {
            Text(w.day(test.data.word("testedOn")).orEmpty()+" · "+t("TestLine",test.data.word("cameUp"),test.data.word("sown"),BreedingForms.testPercent(test)))
            test.data.word("note")?.let{Text(it)}
            if(p.mayEdit)Command(t("Delete"),enabled){confirm=test.json}
        }
    }
    confirm?.let{json -> if(p.mayEdit)Confirm(t("TestDeleteConfirm"),t("Delete"),t("Cancel"),{
        confirm=null;remove(SeedRecordKind.Test,RawRecord.read(p.space,SeedRecordKind.Test.wire,json)) { }
    },{confirm=null})}
    if(p.mayEdit && opening==null)Command(t("TestAdd"),!job.busy,start)
    opening?.let { token->if(p.mayEdit){
        Panel {
            Heading(t("TestFormHeading"))
            if(job.busy)Fact(t("TestedOn"),w.day(day)) else DayField(t("TestedOn"),w.day(day).orEmpty(),LocalDate.parse(day),now,now){day=it.toString()}
            Input(t("TestSown"),sown,!job.busy,keyboard = KeyboardType.Number){sown=it}
            Input(t("TestCameUp"),up,!job.busy,keyboard = KeyboardType.Number){up=it}
            Input(t("Note"),note,!job.busy,false){note=it}
            Muted(t("TestFormHint"))
            if (conflictFor == token) {
                Text(stringResource(R.string.germination_changed), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                Command(stringResource(R.string.germination_new), !job.busy) {
                    // Reuse the draft, not the id of a changed or removed test.
                    opening = Uuid.random().toString(); conflictFor = null
                }
            }
            MainAction(t("Save"),!job.busy && conflictFor != token){
                val d=runCatching{ LocalDate.parse(day) }.getOrNull();val n=sown.toIntOrNull();val count=up.toIntOrNull()
                when{d==null -> job.error=t("BadDate");d>now -> job.error=t("ErrFuture");n==null || n<1->job.error=t("ErrTestSown");
                    count==null || count !in 0..n ->job.error=t("ErrTestCameUp");else->{
                        var disputed = false
                        run({
                            try { session.test(lot.raw.key.id,token,d,n,count,note) }
                            catch (_: GerminationReceiptChanged) { disputed = true }
                        }, { if (disputed) conflictFor = token else close() })
                    }}
            }
            Command(t("Cancel"),!job.busy,leave)
        }
    }}
    val promises=rememberPromises(PromiseOf.SeedLot,id,true,true);PromisesCard(promises);PromisesSheets(promises)
    LotSowings(lot, enabled)
}
