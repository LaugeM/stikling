package app.stikling.imports

import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.problems.Body
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.core.fields.FieldKind
import app.stikling.core.imports.*
import app.stikling.edits.sheetOwner
import app.stikling.moving.*
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal fun readSheet(resolver:ContentResolver,uri:Uri):String {
    require(uri.scheme=="content")
    val bytes=ByteArrayOutputStream()
    requireNotNull(resolver.openInputStream(uri)).use { input ->
        val b=ByteArray(8192)
        while(true){val n=input.read(b);if(n<0)break;require(bytes.size()+n<=ImportSheet.maxBytes){"ImportFileTooBig"};bytes.write(b,0,n)}
    }
    return ImportSheet.decode(bytes.toByteArray())
}

internal fun ReceiptFile.storeSource(text: String): String? = try {
    save(text)
    if (load() == text) null else "Import.CantSave"
} catch (_: Exception) {
    "Import.CantSave"
}

private data class PlanInput(
    val data: ImportData, val source: String, val headings: Boolean, val custom: String, val order: DateOrder,
)

@Composable
internal fun ImportScreen(collection:CollectionView,kind:ImportKind,onBack:()->Unit,
    planner: CoroutineDispatcher = Dispatchers.Default, backLabel: Int? = null) {
    // Switching the sheet type never replaces or rewrites a pasted sheet for the other type.
    key(collection.space, kind) {
        var selected by rememberSaveable { mutableStateOf(kind.name) }
        val panes = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
        val parent = backLabel ?: if (kind == ImportKind.Plants) R.string.plants else R.string.propagate
        panes.SaveableStateProvider(selected) {
            ImportPane(collection, ImportKind.valueOf(selected), onBack, planner, parent) { selected = it.name }
        }
    }
}

@Composable
private fun ImportPane(collection: CollectionView, kind: ImportKind, onBack: () -> Unit,
    planner: CoroutineDispatcher, parent: Int, selectKind: (ImportKind) -> Unit) {
    val plants=kind==ImportKind.Plants
    val showList = LocalImportList.current
    val title=if(plants)"Account.ImportTitle" else "Tidy.ImportPropsTitle"
    TransferHost(collection,kind.name,title,parent,true,onBack) { s,w,root->
        val resolver=LocalContext.current.contentResolver
        val scope=rememberCoroutineScope()
        val token=rememberSaveable { UUID.randomUUID().toString() }
        val receiptKey=rememberSaveable { UUID.randomUUID().toString() }
        val file=remember(token){TransferDraft(root,token,s.active.sheetOwner+kind.name)}
        val receiptFile=remember(root,receiptKey,s.active.sheetOwner,kind){importReceiptStore(root,s.active.sheetOwner,kind,receiptKey)}
        var source by remember { mutableStateOf("") };var initial by remember { mutableStateOf(false) }
        var stage by rememberSaveable { mutableIntStateOf(0) };var headings by rememberSaveable { mutableStateOf(true) }
        val defaultOrder = ImportCells.defaultOrder(listOf(LocalConfiguration.current.locales[0].toLanguageTag())).name
        var custom by diskDraft(root,s.active.sheetOwner,"")
        var orderName by rememberSaveable { mutableStateOf(defaultOrder) }
        var reviewed by rememberSaveable { mutableStateOf("") }
        fun newSource() {
            headings=true
            orderName=defaultOrder
            reviewed=""
        }
        var decisions by diskDraft(root,s.active.sheetOwner,"{}");var page by rememberSaveable { mutableIntStateOf(0) }
        var error by rememberSaveable { mutableStateOf("") };var busy by remember { mutableStateOf(false) }
        var refresh by remember { mutableIntStateOf(0) };var data by remember(s) { mutableStateOf<ImportData?>(null) }
        val request = remember(s,token,refresh,collection.revision) { Any() }
        var loaded by remember { mutableStateOf<Any?>(null) }
        var receipt by remember { mutableStateOf<ImportChanges?>(null) }
        var undoSafe by remember { mutableStateOf(false) }
        var uncertain by remember { mutableStateOf<ImportRecovery?>(null) }
        fun fail(ex:Exception){error=if(ex.message=="ImportFileTooBig")"Account.ImportFileTooBig" else "Account.ImportCantRead"}
        fun reset() {
            if (busy) return
            busy=true
            scope.launch {
                try {
                    // The receipt can contain many rows. Its compare-and-clear must not block the UI.
                    withContext(Dispatchers.IO) { receiptFile.clear(); file.clear() }
                    newSource();stage=0;custom="";decisions="{}";error="";page=0;source="";receipt=null;undoSafe=false;uncertain=null
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { initial=false;error="Import.UncertainAdd" }
                finally { busy=false;refresh++ }
            }
        }
        fun keepSource(value:String){if(value.toByteArray().size>ImportSheet.maxBytes){error="Account.ImportFileTooBig";return}
            file.storeSource(value)?.let { error=it; return }
            newSource();source=value;custom="";decisions="{}";error=""
        }
        LaunchedEffect(request){
            try{
                data=withContext(Dispatchers.IO){s.importing(kind)}
                loaded=request
                if(!initial) {
                    source=withContext(Dispatchers.IO){file.load().orEmpty()}
                    val pending=withContext(Dispatchers.IO){
                        val journal=receiptFile.load()?.let{ImportJournal.decode(s.active.space,it)}
                        if (journal != null && journal.finishedOnEarlierVisit(stage)) {
                            receiptFile.clear()
                            null
                        } else journal
                    }
                    if(pending!=null){
                        val (result,safe)=withContext(Dispatchers.IO){s.restoreImport(pending)}
                        receipt=pending.receipt;undoSafe=safe;uncertain=null
                        when(result){
                            ImportRecovery.Imported->{stage=3;error=importResultError(error,result);initial=true
                                if(pending.phase!=ImportPhase.Imported)
                                    withContext(Dispatchers.IO){receiptFile.save(ImportJournal(pending.receipt,ImportPhase.Imported).encode())}}
                            ImportRecovery.Undone->{stage=4;error="";initial=true
                                if(pending.phase!=ImportPhase.Undone)
                                    withContext(Dispatchers.IO){receiptFile.save(ImportJournal(pending.receipt,ImportPhase.Undone).encode())}}
                            ImportRecovery.NotWritten->{withContext(Dispatchers.IO){receiptFile.clear()};stage=2;receipt=null
                                error=if(plants)"Account.ImportAddFailedNone" else "Tidy.ImportAddFailedNone"}
                            ImportRecovery.UnknownAdd,ImportRecovery.UnknownUndo->{stage=5;uncertain=result;error=""}
                        }
                    } else if(stage in 3..5){stage=5;receipt=null;uncertain=ImportRecovery.UnknownAdd}
                    else if(error=="Import.UncertainAdd"){error=if(plants)"Account.ImportAddFailedNone" else "Tidy.ImportAddFailedNone"}
                    if(stage in 1..2 && source.isEmpty()) {
                        stage=0
                        error="DraftLost"
                    }
                    initial=true
                } else if(stage==3 || stage==4){
                    receipt?.let{ result->
                        val phase=if(stage==3)ImportPhase.Imported else ImportPhase.Undone
                        val (recovered,safe)=withContext(Dispatchers.IO){s.restoreImport(ImportJournal(result,phase))}
                        undoSafe=safe
                        if(recovered==ImportRecovery.UnknownAdd || recovered==ImportRecovery.UnknownUndo) {
                            stage=5;uncertain=recovered;error=""
                        }
                    }
                }
            }catch(e:CancellationException){throw e}catch(e:Exception){fail(e)}
        }
        val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            if(uri!=null && !busy){busy=true;scope.launch{
                try {
                    val text=withContext(Dispatchers.IO){readSheet(resolver,uri)}
                    val problem = pickedSheetError(text,plants) ?: withContext(Dispatchers.IO){file.storeSource(text)}
                    if(problem != null) error=problem
                    else {
                        newSource()
                        source=text
                        custom=""
                        decisions="{}"
                        error=""
                        stage=1
                    }
                }
                catch(e:CancellationException){throw e}catch(e:Exception){fail(e)}finally{busy=false}
            }}
        }
        if(error.isNotEmpty()){Notice(w.get(error));TButton(w.get("Retry")){error="";refresh++}}
        val current=data?:return@TransferHost
        if(!initial)return@TransferHost
        if(stage==0){
            ImportKindChoice(kind, enabled = !busy, select = selectKind)
            ImportIntroduction(w.get(if(plants)"Account.ImportIntro" else "Tidy.ImportPropsIntro"))
            TPrimary(w.get("Account.ImportChooseFile"),!busy){picker.launch(arrayOf("text/*","application/csv","application/vnd.ms-excel"))}
            Panel {
                OutlinedTextField(source,::keepSource,Modifier.fillMaxWidth(),label={Text(w.get("Account.ImportPasteLabel"))},minLines=4)
                TButton(w.get("Account.ImportUseCells"),ImportReview.mayPaste(source,busy)){stage=1}
            }
            return@TransferHost
        }
        if(stage in 3..5){
            val result=receipt
            val n=result?.added?.size
            when{
                stage==3 && result!=null && n!=null->{
                    Notice(w.count(if(plants)"Account.ImportAdded" else "Tidy.ImportAdded",n))
                    result.skippedLines.forEach{Text(w.get("Account.ImportRowName",it,""))}
                    if(!undoSafe && n>0)Notice(w.get("Import.UndoConflict"))
                    TButton(w.get("Account.ImportUndo"),!busy && n>0 && undoSafe){if(!busy){busy=true;scope.launch{
                        try { withContext(Dispatchers.IO){
                            s.undo(result){ reversal->receiptFile.save(ImportJournal(result,ImportPhase.Undoing,reversal).encode()) }
                            receiptFile.save(ImportJournal(result,ImportPhase.Undone).encode())
                        };stage=4;undoSafe=false }
                        catch(e:CancellationException){throw e}catch(_:Exception){error="Account.ImportUndoFailed";initial=false;refresh++}
                        finally{busy=false}
                    }}}
                }
                stage==4 && n!=null->Notice(w.get(if(plants && n==1)"Account.ImportUndone_Plant" else if(plants)"Account.ImportUndone_Plants"
                    else if(n==1)"Tidy.ImportUndone_One" else "Tidy.ImportUndone_Other",n))
                uncertain==ImportRecovery.UnknownUndo->Notice(w.get("Import.UncertainUndo"))
                else->Notice(w.get("Import.UncertainAdd"))
            }
            if(stage==5)TButton(w.get("Retry"),!busy){initial=false;refresh++}
            TButton(w.get("Account.ImportImportMore"),!busy){reset()}
            TPrimary(w.get(if(plants)"Account.ImportGoToPlants" else "Tidy.ImportGoToPropagations"),!busy) { if (showList == null) onBack() else showList(kind, onBack) }
            return@TransferHost
        }
        if (custom == LostDraft || decisions == LostDraft) {
            Notice(w.get("DraftLost"))
            TPrimary(w.get("Account.ImportStartAgain")) { reset() }
            return@TransferHost
        }
        // A short loading page would clamp the scroll position to zero. Keep the
        // previous page while refreshing, but never submit its stale rows.
        val review = stage == 2
        val input = PlanInput(current, source, headings, custom, DateOrder.valueOf(orderName))
        val displayed = key(review) {
            produceState<Pair<PlanInput, Result<ImportPlan>>?>(null, input) {
                val result = withContext(planner) {
                    runCatching { s.planImport(input.data,input.source,input.headings,input.custom,input.order,review) }
                }
                value = input to result
            }.value
        }
        val ready = loaded === request && displayed?.first == input
        val computed = displayed?.second
        if (computed == null) {
            Notice(w.get("Shared.Loading"))
            return@TransferHost
        }
        val plan = computed.getOrNull()
        if (plan == null || plan.sheet.rows.isEmpty()) {
            val message = when {
                computed.exceptionOrNull()?.message == "SheetLimit" -> "SheetLimit"
                computed.exceptionOrNull()?.message == "UnclosedQuote" -> "Import.UnclosedQuote"
                plan == null -> "Account.ImportCantRead"
                else -> emptySheetMessage(plants)
            }
            Notice(w.get(message))
            if (message == "Import.UnclosedQuote") TPrimary(w.get("Common.Back")) { stage=0 }
            else TPrimary(w.get("Account.ImportStartAgain")) { reset() }
            return@TransferHost
        }
        val sheet=plan.sheet
        val matches=plan.matches
        val actual=plan.dates
        fun update(i:Int,m:ColumnMatch){if (!ready) return;custom=JsonArray(ImportActions.change(matches,i,m).map(::encodeMatch)).toString();decisions="{}"}
        if(stage==1){
            Text(w.get("Account.ImportYourColumns"),style=MaterialTheme.typography.titleLarge)
            TButton((if(headings)"✓ " else "")+w.get("Account.ImportFirstRowHeadings")){headings=!headings;custom="";decisions="{}"}
            sheet.headings.forEachIndexed{i,h->
                Panel {
                    Text(h,style=MaterialTheme.typography.titleMedium); Muted(sheet.samples(i).joinToString(" · "))
                    val m=matches[i];val fields=if(plants)ImportColumns.plantGroups.flatten() else ImportColumns.propagationFields
                    val options=fields.filterNot { it==Column.OwnField }.map { c ->
                        val group=if(c in listOf(Column.Parent,Column.StartedOn,Column.Method))"ImportPropagations." else "Account."
                        c.name to w.get(group+"Field"+c.name)
                    }+(if(plants && h.isNotBlank() && current.definitions.offersNewField(h,current.danish)) listOf("new" to w.get(if(m.own?.restoring!=null)"Import.RestoreField" else "Account.ImportNewField",h)) else emptyList())+
                        (if(plants) current.definitions.live.map{"own:"+it.id to it.name} else emptyList())
                    Choice(h,m.own?.existingId?.let{"own:"+it} ?: if(m.own!=null)"new" else m.field.name,options){id->
                        val target=when{ id=="new" -> OwnTarget(h.trim().take(app.stikling.core.fields.OwnFieldsPageRules.maxNameLength),FieldKind.Text)
                            id.startsWith("own:")->current.definitions.live.single{it.id==id.removePrefix("own:")}.let{OwnTarget(it.name,it.kind,it.id,it.choices,it.isLink,it.severalPicks)}
                            else->null }
                        update(i,if(target==null)ColumnMatch(Column.valueOf(id)) else ColumnMatch(Column.OwnField,target))
                    }
                    val own=m.own
                    if(own!=null && current.definitions.mayChooseKind(own))Choice(w.get("Account.ImportKindOfField"),own.kind.name,FieldKind.entries.map{it.name to w.get("Account.ImportKind"+it.name)}){
                        update(i,m.copy(own=own.copy(kind=FieldKind.valueOf(it))))
                    }
                }
            }
            if(actual.ask)Choice(w.get("Account.ImportDatesInFile"),orderName,DateOrder.entries.map{it.name to w.get("Account.Import"+it.name)}){orderName=it}
            if(!ImportReview.hasName(matches))Notice(w.get("Account.ImportNoNameColumn"))
            TPrimary(w.get(if(plants)"Account.ImportNextCheck" else "Tidy.ImportNextCheck",w.count(if(plants)"Common.Plant" else "Tidy.ImportPropagation",sheet.rows.size)),ImportReview.mayAdvance(sheet,busy || !ready)){page=0;stage=2}
            TButton(w.get("Account.ImportStartAgain")){reset()}
            return@TransferHost
        }
        if (reviewed.isEmpty()) {
            if (ready) LaunchedEffect(plan.stamp) { reviewed=plan.stamp }
            return@TransferHost
        }
        if (reviewed != plan.stamp) {
            Notice(w.get("Import.ReviewChanged"))
            TPrimary(w.get("Account.ImportBackToColumns"), !busy) {
                reviewed=""
                page=0
                decisions=buildJsonObject { plan.rows.forEach { put(it.id,false) } }.toString()
                stage=1
            }
            return@TransferHost
        }
        val rows=plan.rows
        val overrides=Json.parseToJsonElement(decisions).jsonObject
        val selected=rows.filter{it.canChoose && (overrides[it.id]?.jsonPrimitive?.boolean ?: it.tickedByDefault)}
        fun tick(id:String,t:Boolean){decisions=JsonObject(overrides+(id to JsonPrimitive(t))).toString()}
        Text(w.get(if(plants)"Account.ImportPlantsLabel" else "Tidy.ImportPropagationsLabel"))
        Muted(w.get("Account.ImportTicked",selected.size,rows.size))
        TButton(w.get("Account.ImportTickAll")){decisions=buildJsonObject { rows.filter{it.canChoose}.forEach{put(it.id,true)} }.toString()}
        TButton(w.get("Account.ImportUntickAll")){decisions=buildJsonObject { rows.forEach{put(it.id,false)} }.toString()}
        val last=(rows.size-1).coerceAtLeast(0)/25
        rows.drop(page.coerceIn(0,last)*25).take(25).forEach { r->
            Panel {
                val info=listOfNotNull(r.line.toString(),r.name,r.place,r.parentName).joinToString(" · ")
                TButton((if(r in selected)"✓ " else "")+info,r.canChoose){tick(r.id,r !in selected)}
                if(r.looksLikeYours || r.alreadyAdded)Body(w.get("Account.ImportLooksLikeYours"))
                r.cantAdd?.let{Muted(w.importProblem(it))}
                r.problems.forEach{p->Muted(w.importProblem(p.resource,p.value,p.fieldName.orEmpty()))}
                val botanical=listOf("genus","species","cultivar").mapNotNull{key->r.fields[key]?.jsonPrimitive?.contentOrNull}.joinToString(" ")
                if(botanical.isNotBlank() && botanical!=r.name)Muted(botanical)
                r.fields[if(plants)"acquiredOn" else "startedOn"]?.jsonPrimitive?.contentOrNull?.let{Muted(if(plants)w.get("Account.ImportGot",s.date(it)) else s.date(it))}
                r.care.forEach{(kind,on)->val label=when(kind.name){"Watered"->"ImportCareWatered";"Fertilised"->"ImportCareFed";else->"ImportCareRepotted"}
                    Muted(w.get("Account.ImportCareDate",w.get("Account."+label),s.date(on.toString())))}
                r.own.forEach{(field,value)->Muted(field.name+": "+value)}
                r.fields["notes"]?.jsonPrimitive?.contentOrNull?.let{Muted(w.get("Account.ImportAboutIt",it))}
            }
        }
        if(page>0)TButton(w.get("Common.Back")){page--}
        if(page<last)TButton(w.get("Moving.Next")){page++}
        TPrimary(if(selected.isEmpty())w.get("Account.ImportTickToAdd") else if(plants)w.get("Account.ImportAddPlants",w.count("Common.Plant",selected.size)) else w.count("Tidy.ImportAdd",selected.size),
            selected.isNotEmpty() && !busy && ready){ if(!busy && ready){busy=true;scope.launch{
                try{ val done=withContext(Dispatchers.IO){
                        val added=s.add(kind,sheet,matches,actual.order,selected){r->receiptFile.begin(ImportJournal(r).encode())}
                        receiptFile.save(ImportJournal(added,ImportPhase.Imported).encode())
                        added
                    }
                    receipt=done;stage=3;undoSafe=true }
                catch(e:CancellationException){throw e}catch(_:Exception){error="Import.UncertainAdd";initial=false;refresh++}finally{busy=false}
            }} }
        TButton(w.get("Account.ImportBackToColumns"),!busy){reviewed="";stage=1}
    }
}
/** Separate the lead from the instructions visually, keeping the complete original paragraph as one spoken line. */
@Composable
private fun ImportIntroduction(paragraph: String) {
    val split = paragraph.indexOf(". ")
    if (split < 0) {
        Muted(paragraph)
        return
    }
    Column(
        Modifier.clearAndSetSemantics { text = AnnotatedString(paragraph) },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Muted(paragraph.substring(0, split + 1))
        Body(paragraph.substring(split + 2))
    }
}

private fun Words.importProblem(key:String,vararg values:Any?):String {
    val full=listOf("Account.","ImportPropagations.").map{it+key}.firstOrNull{it in transferStrings}
    return if(full!=null)get(full,*values) else get("Account.ImportCantAdd")
}
