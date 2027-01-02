package app.stikling.crosses

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.core.compare.SeedQuantity
import app.stikling.core.compare.seedlingChoice
import app.stikling.core.compare.selectedSeedlings
import app.stikling.core.compare.show
import app.stikling.core.crosses.*
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.problems.Chips
import app.stikling.problems.Label
import app.stikling.problems.Heading
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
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
    breedingOption("keptIn", sample.raw.data.word("keptIn"))?.let { t("Kept" + it) },
).joinToString(" · ")

/** SeedLotCard is the same card on the list and under a cross. */
internal fun BreedingUi.lotLabel(lot: BreedingLot) = listOfNotNull(
    lot.title, lot.cross?.takeIf { !lot.raw.data.word("genus").isNullOrBlank() }?.let { t("LotFrom", it.name) },
    if (lot.isUsedUp) t("UsedUp") else amount(lot.raw, "amount"),
    lot.raw.data.word("sowBy")?.takeIf { lot.showAmountAndDeadline }?.let { t("SowByDate", w.day(it)) },
    lot.sowingCount.takeIf { it > 0 }?.let { w.get("SownCount", it, listOf(it.toString())) },
    lot.latestTestPercent?.let { t("TestedPercent", it) },
).joinToString(" · ")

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
    Label(t("BreedingTabsLabel"))
    Chips(links.map { (target, key, count) -> target to (t(key) + " (" + count + ")") }, { it == section }, { target ->
        if (target != section) open(if (target == "lots") "seedlots" else target)
    })
    when(section){
        "crosses"->{
            var choice by rememberSaveable { mutableStateOf(BreedingFilter.All.name) }
            if (p.crosses.isNotEmpty()) FieldChoice(t("FilterLabel"),choice,BreedingFilter.entries.map{it.name to t("Filter"+it.name)},true){choice=it.orEmpty()}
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
                for(l in rows) RecordRow(lotLabel(l)) { open("seedlots/"+l.raw.key.id) }
            }
        }
        "pollen"->{
            for(sample in p.pollen){
                val label = listOfNotNull(sample.from.label, sample.raw.data.word("usedUpOn")?.let { t("UsedUp") },
                    pollenLine(sample), sample.raw.data.word("amount")).filter(String::isNotBlank).joinToString(" · ")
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
    Title(c.name)
    if (c.name != c.title) Muted(c.title)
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
        if(c.self) Text(t("SelfShort"))
        o.word("pollinatedOn")?.let { runCatching { LocalDate.parse(it).daysUntil(now) }.getOrNull() }?.let{Text(if(it<=0)t("Today") else w.get("DaysAgo",it,listOf(it.toString())))}
        Fact(t("Method"), breedingOption("method", o.word("method"))?.let { t("Method" + it) })
        Fact(t("PollenKind"),t(if(o.word("pollenIsStored")=="true") "PollenStored" else "PollenFresh"))
        d.usedPollen?.let { sample -> val label=listOf(sample.from.label, pollenLine(sample)).filter(String::isNotBlank).joinToString(" · ")
            if(p.mayEdit) RecordRow(label){open("pollen/"+sample.raw.key.id+"/edit")} else RecordRow(label) }
        Fact(t("Bagged"),o.word("bagged")?.let{t(if(it=="true")"Yes" else "No")})
        Fact(t("FlowersPollinated"),o.word("flowersPollinated")); Fact(t("Note"),o.word("note"))
    }
    val parents = if (c.self) listOf(c.pod) else listOf(c.pod, c.pollen)
    val traits = parents.map { parent ->
        parent to (parent.plant?.data?.webField("traits") as? JsonArray).orEmpty().mapNotNull {
            (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
        }
    }
    if (traits.any { it.second.isNotEmpty() }) Panel {
        Heading(t("TraitsHeading"))
        for ((parent, names) in traits) Fact(parent.label, names.joinToString(" · ").ifBlank { t("NoTraits") })
    }
    Panel {
        Heading(t("OutcomeHeading"));Fact(t("Outcome"),c.outcome?.let{t("Outcome"+it)})
        Fact(t("PodsSet"),o.word("podsSet"));Fact(t("SeedRipeOn"),w.day(o.word("seedRipeOn")));Fact(t("SeedAmount"),amount(c.raw,"seedAmount"))
        d.young.batches.mapNotNull{it.data.word("startedOn")}.minOrNull()?.let { Fact(t("SownOn"),w.day(it)) }
        if(d.showEmptyOutcome) Text(t("OutcomeEmpty"))
    }
    Panel {
        Heading(t("LotsHeading"))
        d.young.lots.forEach { RecordRow(lotLabel(it)) { open("seedlots/"+it.raw.key.id) } }
        when {
            d.showFirstLot -> { Muted(t("MakeLotHint")); Command(t("MakeLot")) { open("seedlots/new?cross="+id) } }
            d.showAnotherLot -> Command(t("AnotherLot")){open("seedlots/new?cross="+id+"&another=true")}
            p.mayEdit -> Muted(t("NoLotYet"))
        }
    }
    val y=d.young
    if (y.lots.isEmpty() && y.batches.isEmpty()) return@with
    Heading(t("SeedlingsHeading"))
    listOf("CountSown" to y.sown,"CountCameUp" to y.cameUp,"CountAlive" to y.alive,"CountKept" to y.kept,"CountPassed" to y.passed).filter { it.second > 0 || it.first == "CountAlive" && y.sown == 0 }.forEach { Text(t(it.first,it.second)) }
    var pressedPick by rememberSaveable { mutableStateOf(false) }
    // With one seedling left there is no button to stop picking, so its card opens it again
    val picking=pressedPick && d.canPickForCompare
    var selected by rememberSaveable { mutableStateOf("") }
    val picks = selectedSeedlings(y, selected)
    if(d.canPickForCompare) {
        Command(t(if(picking) "CompareDone" else "CompareStart")){pressedPick=!picking;selected=""}
        if(picking) Command(t("CompareGo",picks.size),picks.size>=2){open("crosses/"+id+"/compare?ids="+picks.joinToString(","))}
    }
    val commonNames = everydayNames()
    for ((heading, group) in listOf("SownHeading" to y.batches, "PlantsHeading" to y.plants)) {
        if (group.isEmpty()) continue
        Heading(t(heading, group.size))
        for (r in group) {
            val card = p.childCard(r)
            val facts = remember(p, r, now, commonNames) { p.cardFacts(r, now, commonNames) }
            val choice = seedlingChoice(r.key)
            SeedlingCard(card, picking, choice in picks, cardNotes(facts)) {
                if (!picking) open(card.href)
                else selected = (if (choice in picks) picks-choice else picks+choice).joinToString(",")
            }
        }
    }
}
