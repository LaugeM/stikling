package app.stikling.crosses

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.core.compare.SeedQuantity
import app.stikling.core.compare.show
import app.stikling.core.crosses.*
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.problems.Buttons
import app.stikling.problems.Heading
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.SecondaryButton
import app.stikling.problems.Title
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

internal fun BreedingUi.amount(row:RawRecord, field:String):String? {
    val raw = row.data.webField(field)?.takeUnless { it == kotlinx.serialization.json.JsonNull } ?: return null
    val number = breedingAmountNumber(raw) ?: return t("ErrAmount")
    if (number == "0" || number.startsWith('-')) return null
    val grams = seedAmountInGrams(row.data.webField(field + "Unit"))
    return SeedQuantity(number, grams, row.data.word(field + "IsAbout") == "true").show(w, w.language == "da")
}
internal fun BreedingUi.pollenLine(sample: BreedingPollen):String = listOfNotNull(
    sample.raw.data.word("collectedOn")?.let { runCatching { BreedingForms.pollenAge(LocalDate.parse(it),now) }.getOrNull() }
        ?.let { age -> if(age.unit=="today") t("PollenAgeToday") else w.get("PollenAge"+age.unit.replaceFirstChar{it.uppercase()},age.count,listOf(age.count.toString())) }?.let{ t("PollenCollected",it) },
    sample.raw.data.word("keptIn")?.let{ kept -> t("Kept"+(listOf("Freezer","Fridge","Room").getOrNull(kept.toIntOrNull() ?: -1) ?: kept)) },
    sample.raw.data.word("amount"),sample.raw.data.word("usedUpOn")?.let { t("UsedUp") }).joinToString(" · ")

@Composable internal fun BreedingLists(ui:BreedingUi)=with(ui) {
    val section=route.name
    val links = listOf(Triple("crosses", "LogTitle", p.crosses.size), Triple("lots", "LotsTitle", p.lots.size), Triple("pollen", "PollenTitle", p.pollen.size))
    val current = links.first { it.first == section }
    Title(t(current.second))
    if (current.third == 0) {
        Muted(t(when (section) { "crosses" -> "LogEmpty"; "lots" -> "LotsEmpty"; else -> "PollenEmpty" }))
    } else {
        VisualIntro(stringResource(when (section) {
            "crosses" -> R.string.r7_cross_intro_log
            "lots" -> R.string.r7_cross_intro_lots
            else -> R.string.r7_cross_intro_pollen
        }))
    }
    if (p.mayEdit) when (section) {
        "crosses" -> MainAction(t("RecordCross")) { open("crosses/new") }
        "lots" -> MainAction(t("AddLot")) { open("seedlots/new") }
        "pollen" -> MainAction(t("AddPollen")) { open("pollen/new") }
    }
    Buttons {
        for ((target, label, count) in links) if (section != target) {
            SecondaryButton(t(label) + " (" + count + ")", true, { open(if (target == "lots") "seedlots" else target) })
        }
    }
    when(section){
        "crosses"->{
            var choice by rememberSaveable { mutableStateOf(BreedingFilter.All.name) }
            FieldChoice(t("FilterLabel"),choice,BreedingFilter.entries.map{it.name to t("Filter"+it.name)},true){choice=it.orEmpty()}
            val rows=p.log(BreedingFilter.valueOf(choice))
            if (rows.isEmpty() && p.crosses.isNotEmpty()) Muted(t("FilterNone"))
            for(c in rows) {
                val row=p.logRow(c,now)
                val age=row.daysWaiting?.let{if(it==0)t("Today") else w.get("DaysAgo",it,listOf(it.toString()))}
                val outcome=c.outcome?.let{t("Outcome"+it)}
                RecordRow(listOfNotNull(c.fullName,w.day(c.raw.data.word("pollinatedOn")),outcome ?: age,
                    row.sown.takeIf{it>0}?.let{t("CountSown",it)},row.alive.takeIf{it>0}?.let{t("CountAlive",it)}).joinToString(" · ")){
                    open("crosses/"+c.raw.key.id)
                }
            }
        }
        "lots"->{
            for((used,rows) in listOf(false to p.have,true to p.usedUp)){
                if (used && rows.isNotEmpty()) Heading(t("UsedUpHeading",rows.size))
                for(l in rows) RecordRow(listOfNotNull(l.title,l.cross?.takeIf{!l.raw.data.word("genus").isNullOrBlank()}?.let{t("LotFrom",it.name)},
                    if(l.isUsedUp)t("UsedUp") else amount(l.raw,"amount"),
                    l.raw.data.word("sowBy")?.takeIf{l.showAmountAndDeadline}?.let{t("SowByDate",w.day(it))},
                    l.sowingCount.takeIf{it>0}?.let{w.get("SownCount",it,listOf(it.toString()))},
                    l.latestTestPercent?.let{t("TestedPercent",it)}).joinToString(" · ")){open("seedlots/"+l.raw.key.id)}
            }
        }
        "pollen"->{
            for(sample in p.pollen){
                val label=listOf(sample.from.label,pollenLine(sample)).filter(String::isNotBlank).joinToString(" · ")
                if(p.mayEdit) RecordRow(label){open("pollen/"+sample.raw.key.id+"/edit")} else RecordRow(label)
            }
        }
        else -> Unit
    }
}

@Composable internal fun CrossDetails(ui:BreedingUi):Unit = with(ui) {
    val c=p.crosses.firstOrNull{it.raw.key.id==route.id}
    if(c==null){Text(t("NotFound"));return@with}
    val d=p.detail(c);val o=c.raw.data;val id=c.raw.key.id
    Title(c.fullName)
    val pollinated = w.day(o.word("pollinatedOn"))
    if (pollinated != null) Muted(t("PollinatedOn") + ": " + pollinated)
    else VisualIntro(stringResource(R.string.r7_cross_intro_log))
    if(p.mayEdit) MainAction(t("Edit"),!job.busy){open("crosses/"+id+"/edit")}
    if(d.showQuickOutcome) for((took,label) in listOf(true to "QuickTook",false to "QuickDidNotTake")) Command(t(label),!job.busy){run({session.outcome(c.raw,took)},{})}
    if(d.pairCount>1) Command(t("PairLink",d.pairCount)){open("crosses/"+id+"/pair")}
    Panel {
        Heading(t("ParentsHeading"))
        for((k,parent) in listOf("PodParent" to c.pod,"PollenParent" to c.pollen)){
            val label=t(k)+": "+parent.label
            if(parent.plant==null) Text(label) else Command(label){open("plants/"+parent.plant!!.key.id)}
        }
        if(c.self) Text(t("SelfNote"))
        o.word("pollinatedOn")?.let { runCatching { LocalDate.parse(it).daysUntil(now) }.getOrNull() }?.takeIf{it>=0}?.let{Text(if(it==0)t("Today") else w.get("DaysAgo",it,listOf(it.toString())))}
        Fact(t("Method"),o.word("method")?.let{v->t("Method"+(listOf("Brush","ByHand","Other").getOrNull(v.toIntOrNull() ?: -1) ?: v))})
        Fact(t("PollenKind"),t(if(o.word("pollenIsStored")=="true") "PollenStored" else "PollenFresh"))
        d.usedPollen?.let { sample -> val label=sample.from.label+" · "+pollenLine(sample)
            if(p.mayEdit) RecordRow(label){open("pollen/"+sample.raw.key.id+"/edit")} else RecordRow(label) }
        Fact(t("Bagged"),o.word("bagged")?.let{t(if(it=="true")"Yes" else "No")})
        Fact(t("FlowersPollinated"),o.word("flowersPollinated")); Fact(t("Note"),o.word("note"))
    }
    Panel {
        Heading(t("TraitsHeading"))
        for(parent in listOf(c.pod,c.pollen)){val vals=parent.plant?.data?.webField("traits") as? kotlinx.serialization.json.JsonArray
            Fact(parent.label,vals?.mapNotNull{ (it as? kotlinx.serialization.json.JsonPrimitive)?.content }?.joinToString(" · ")?.takeIf(String::isNotBlank) ?: t("NoTraits"))}
    }
    Panel {
        Heading(t("OutcomeHeading"));Fact(t("Outcome"),c.outcome?.let{t("Outcome"+it)})
        Fact(t("PodsSet"),o.word("podsSet"));Fact(t("SeedRipeOn"),w.day(o.word("seedRipeOn")));Fact(t("SeedAmount"),amount(c.raw,"seedAmount"))
        d.young.batches.mapNotNull{it.data.word("startedOn")}.minOrNull()?.let { Fact(t("SownOn"),w.day(it)) }
        if(d.showEmptyOutcome) Text(t("OutcomeEmpty"))
    }
    Panel {
        Heading(t("LotsHeading"))
        d.young.lots.forEach{Command(it.title){open("seedlots/"+it.raw.key.id)}}
        when {
            d.showFirstLot -> { Muted(t("MakeLotHint")); Command(t("MakeLot")) { open("seedlots/new?cross="+id) } }
            d.showAnotherLot -> Command(t("AnotherLot")){open("seedlots/new?cross="+id+"&another=true")}
            p.mayEdit -> Muted(t("NoLotYet"))
        }
    }
    Heading(t("SeedlingsHeading"))
    val y=d.young
    listOf("CountSown" to y.sown,"CountCameUp" to y.cameUp,"CountAlive" to y.alive,"CountKept" to y.kept,"CountPassed" to y.passed).filter{it.second>0}.forEach{Text(t(it.first,it.second))}
    var pressedPick by rememberSaveable { mutableStateOf(false) }
    // With one seedling left there is no button to stop picking, so its card opens it again
    val picking=pressedPick && d.canPickForCompare
    var selected by rememberSaveable { mutableStateOf("") }
    val rows=y.batches+y.plants;val liveIds=rows.map{it.key.id}.toSet()
    val picks=selected.split(",").filter{it in liveIds}
    if(d.canPickForCompare) {
        Command(t(if(picking) "CompareDone" else "CompareStart")){pressedPick=!picking;selected=""}
        if(picking) Command(t("CompareGo",picks.size),picks.size>=2){open("crosses/"+id+"/compare?ids="+picks.joinToString(","))}
    }
    for(r in rows) {
        val card = p.childCard(r)
        SeedlingCard(card, picking, card.id in picks) {
            if (!picking) open(card.href)
            else selected = (if (card.id in picks) picks-card.id else picks+card.id).joinToString(",")
        }
    }
}
