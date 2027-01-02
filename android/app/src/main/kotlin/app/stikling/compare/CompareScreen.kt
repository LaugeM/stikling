package app.stikling.compare

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.stikling.FormSheet
import app.stikling.LocalMenuLabel
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.platform.LocalContext
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.problems.Body
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.core.compare.*
import app.stikling.moving.*
import kotlinx.coroutines.*

/** More → Compare. A detail callback handles only relative local plant/propagation links. The public lookup is injectable. */
@Composable
internal fun CompareScreen(collection:CollectionView,onBack:()->Unit,onSubject:(String)->Unit,
    lookup:suspend (String)->PublicLookup = ::publicCompare,
    readMine:suspend (TransferSession)->MyCompareList = { it.comparing() }) {
    val context=LocalContext.current
    TransferHost(collection,"compare","Compare.Heading",LocalMenuLabel.current,false,onBack){s,w,_->
        val visit = LocalCompareVisit.current ?: rememberCompareRoute().visit(s.active)
        val file = visit.input
        val replyFile = visit.answer
        var loaded by remember(visit){mutableStateOf(false)}
        var draftReadFailed by remember(visit){mutableStateOf(false)}
        var draftAttempt by remember { mutableIntStateOf(0) }
        val inputFailed by file.failed.collectAsState()
        val replyFailed by replyFile.failed.collectAsState()
        var input by remember{mutableStateOf("")}
        var submitted by rememberSaveable{mutableStateOf(false)}
        var plain by rememberSaveable{mutableStateOf("")}
        var localRevision by remember{mutableIntStateOf(0)}
        var lookupRevision by remember{mutableIntStateOf(0)}
        var busy by remember{mutableStateOf(false)}
        var note by rememberSaveable{mutableStateOf("")};var noteFor by rememberSaveable{mutableStateOf("")}
        var mine by remember(s){mutableStateOf<MyCompareList?>(null)}
        var mineFailed by remember(s){mutableStateOf(false)}
        var covers by remember(s){mutableStateOf(emptyMap<String,String>())}
        var phase by remember(s){mutableStateOf<ComparePageState>(ComparePageState.Input())}
        var replyOpen by rememberSaveable{mutableStateOf(false)}
        var reply by remember{mutableStateOf("")}
        val scope=rememberCoroutineScope()
        val words=remember(w){ComparePhrase{name,count,args->
            val k="Compare."+name+(if(count==null)"" else if(count==1)"_One" else "_Other")
            val full=if(k in transferStrings)k else listOf("Shared.","Propagations.","PublicPage.").map{it+name}.firstOrNull{it in transferStrings}
            if (name == "KeptInStikling") w.res.getString(R.string.offer_text_keptinstikling)
            else if(full==null)"" else w.get(full,*args.toTypedArray())
        }}
        LaunchedEffect(visit, draftAttempt) {
            draftReadFailed = false
            try {
                input = file.load(); reply = replyFile.load()
                if (input.isEmpty()) submitted = false
                loaded = true
            } catch (e: CancellationException) { throw e } catch (_: Exception) { draftReadFailed = true }
        }
        LaunchedEffect(s, collection.revision, localRevision) {
            try {
                mine = withContext(Dispatchers.IO) { readMine(s) }
                mineFailed = false
            } catch (e: CancellationException) { throw e } catch (_: Exception) { mineFailed = true }
        }
        LaunchedEffect(loaded,submitted,plain,lookupRevision){
            if(!loaded)return@LaunchedEffect
            if(!submitted){covers=emptyMap();phase=ComparePageState.Input();return@LaunchedEffect}
            try {
                val p=withContext(Dispatchers.Default){ComparePage.submit(input,s.dictionary,s.everyday)}
                phase=when{p is ComparePageState.Input && p.choice!=null && plain.isNotEmpty()->ComparePage.choose(p,plain=="have")
                    else->p}
                if(p is ComparePageState.Loading){
                    val got=lookup(p.address);currentCoroutineContext().ensureActive();covers=got.covers;phase=ComparePage.accepted(phase,p.address,got.list,got.offline,got.code)
                }
            }catch(e:CancellationException){throw e}catch(_:Exception){phase=ComparePageState.Failed(CompareLookup.Failed)}
        }
        fun change(){
            submitted=false; plain=""; replyOpen=false; note=""
            if (reply.isNotEmpty()) { reply=""; replyFile.set("") }
        }
        fun storeReply(value: String) { reply=value; replyFile.set(value) }
        fun copy(text: String):Boolean = try{requireNotNull(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(ClipData.newPlainText("",text));true}
            catch(_:Exception){false}
        fun write(label:String,subject:String,task:suspend ()->Unit){
            if(busy)return;busy=true;scope.launch{
                try{withContext(Dispatchers.IO){task()};noteFor=subject;note=label;localRevision++}
                catch(e:CancellationException){throw e}catch(_:Exception){note="Compare.Failed"}finally{busy=false}
            }
        }
        if (draftReadFailed || inputFailed || replyFailed) {
            Notice(w.get("Compare.Failed"))
            TButton(stringResource(R.string.plants_retry)) {
                if (draftReadFailed) draftAttempt++ else { file.retry(); replyFile.retry() }
            }
        }
        if(note.isNotEmpty())Notice(w.get(note,noteFor))
        when(val p=phase){
            is ComparePageState.Input->{
                Muted(w.get("Compare.Intro"))
                Panel {
                    OutlinedTextField(input, {
                        if (it.length > 1024*1024) note = "Compare.Failed"
                        else { input=it; file.set(it); change() }
                    }, Modifier.fillMaxWidth(), label={Text(w.get("Compare.InputLabel"))}, isError=p.errorKey!=null, minLines=4, enabled=loaded)
                    Muted(w.get("Compare.InputHint"))
                }
                if(p.errorKey!=null)Notice(w.get("Compare."+p.errorKey))
                if(p.choice!=null){Text(w.get("Compare.PlainQuestion"));TButton(w.get("Compare.PlainHave")){plain="have"};TButton(w.get("Compare.PlainWant")){plain="want"}}
                else TPrimary(w.get("Compare.Go"),loaded && !busy){submitted=true;lookupRevision++}
            }
            is ComparePageState.Loading->Notice(w.get("Compare.Loading"))
            is ComparePageState.Failed->{Notice(w.get("Compare."+p.outcome.name));TPrimary(w.get("Compare.PasteInstead")){change()}}
            is ComparePageState.Result->{
                if (mineFailed) {
                    Notice(if (mine == null) w.get("Compare.Failed") else stringResource(R.string.collection_compare_old_results))
                    TButton(stringResource(R.string.plants_retry)) { localRevision++ }
                    TButton(w.get("Compare.Change")) { change() }
                    // Never expose actions from an old local snapshot as current.
                    return@TransferHost
                }
                val own=mine ?: run { Notice(w.get("Compare.Loading")); return@TransferHost }
                val compared by produceState<Result<FriendComparison>?>(null, own, p.list) {
                    value = try {
                        Result.success(withContext(Dispatchers.Default) { own.compare(p.list, s.dictionary) })
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { Result.failure(e) }
                }
                val result = compared?.getOrNull() ?: run {
                    if (compared?.isFailure == true) {
                        Notice(w.get("Compare.Failed"))
                        TButton(w.get("Compare.Change")) { change() }
                    } else Notice(w.get("Compare.Loading"))
                    return@TransferHost
                }
                Text(p.list.title?.takeUnless { it.isBlank() }?:w.get("Compare.TheirList"),style=MaterialTheme.typography.titleLarge); Muted(result.counts(words))
                TButton(w.get("Compare.Change"),!busy){change()}
                if(result.nothingMatches)Panel { Body(w.get("Compare.NothingTitle")); Muted(w.get("Compare.NothingBody")) }
                else {
                    Text(w.get("Compare.ForYou"),style=MaterialTheme.typography.titleLarge); if(result.forYou.isEmpty())Muted(w.get("Compare.NoneForYou"))
                    CompareRows(result.forYou) { item ->
                        Panel {
                            CompareCover(collection.space,item.plant.coverId,item.plant.coverId?.let(covers::get),false,item.plant.propagation)
                            Body(item.plant.named.name)
                            Muted(item.plant.spareText(words) ?: w.get("Compare.TheyHaveIt"))
                            item.difference(words)?.let { Muted(it) }
                        }
                    }
                    Text(w.get("Compare.ForThem"),style=MaterialTheme.typography.titleLarge)
                    if(!p.list.wishlistShared)Muted(w.get(if(p.fromPage)"Compare.NoWishlistPage" else "Compare.NoWishlistList"))
                    else if(result.forThem.isEmpty())Muted(w.get("Compare.NoneForThem"))
                    CompareRows(result.forThem) { item ->
                        Panel {
                            CompareCover(collection.space,item.coverId,null,true,item.propagation);TButton(item.display){onSubject(item.href)}
                            if (item.spare) Muted(w.get(if (item.cuttingsToSpare) "Shared.SwapMarkCuttings" else "Shared.SwapMarkUpForSwap"))
                            Muted(w.get("Compare.TheyWant", item.wish.name))
                            item.difference(words)?.let{Muted(it)}
                            if(own.mayEdit && item.mayMark && !item.spare)TButton(w.get("Compare.MarkLabel",item.display),!busy){
                                write("Compare.MarkedUpForSwap",item.display){s.write{
                                    val fresh=s.comparing()
                                    val m=fresh.compare(p.list,s.dictionary).markablePlantFor(item)
                                    check(m!=null);fresh.markForSwap(m,s.context()) to Unit
                                }}
                            }
                        }
                    }
                }
                var moreOpen by rememberSaveable { mutableStateOf(result.nothingMatches) }
                var unreadOpen by rememberSaveable { mutableStateOf(false) }
                if (result.more.isNotEmpty()) Disclosure(w.get("Compare.More", result.more.size), moreOpen) { moreOpen = !moreOpen }
                if (moreOpen) CompareRows(result.more) { plant ->
                    Panel {
                        CompareCover(collection.space,plant.coverId,plant.coverId?.let(covers::get),false,plant.propagation);Body(plant.named.name);plant.spareText(words)?.let{Muted(it)}
                        if(own.mayEdit)TButton(w.get("Compare.AddLabel",plant.named.name),!busy){write("Compare.AddedToWishlist",plant.named.name){s.write{
                            val fresh=s.comparing()
                            check(plant in fresh.compare(p.list,s.dictionary).more)
                            listOf(fresh.addWish(plant,s.context())) to Unit
                        }}}
                    }
                }
                if (p.list.unread.isNotEmpty()) {
                    Disclosure(w.count("Compare.Unread", p.list.unread.size), unreadOpen) { unreadOpen = !unreadOpen }
                    if (unreadOpen) CompareRows(p.list.unread) { Muted(it) }
                }
                val contact = CompareInput.contact(p.list.contact)
                var sheetStatus by rememberSaveable { mutableStateOf("") }
                TPrimary(w.get(if (contact == null) "Compare.SendReply" else "Compare.AskForSwap")) {
                    val message = result.reply(words)
                    if (contact == null) {
                        storeReply(message)
                        sheetStatus = ""
                        replyOpen = true
                    } else {
                        try {
                            when (replyAction(contact, copy(message))) {
                                ReplyAction.CopyFailed -> note = "Shared.ShareFailed"
                                ReplyAction.OpenHttpsAfterCopy -> {
                                    note = "Compare.CopiedPaste"
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(contact)))
                                }
                                ReplyAction.ComposeMailAfterCopy -> {
                                    note = "Compare.CopiedPaste"
                                    context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + Uri.encode(contact, "@") + "?body=" + Uri.encode(message.replace("\n", "\r\n")))))
                                }
                                ReplyAction.Sheet -> Unit
                            }
                        } catch (_: Exception) { note = "Shared.ShareFailed" }
                    }
                }
                if (replyOpen) FormSheet(close = { replyOpen = false }) {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        app.stikling.problems.Heading(w.get("Compare.ReplyTitle"))
                        OutlinedTextField(reply, { storeReply(it) }, Modifier.fillMaxWidth(),
                            label = { Text(w.get("Compare.ReplyLabel")) }, minLines = 3)
                        TPrimary(w.get("Shared.ShareButton")) {
                            try {
                                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND)
                                    .setType("text/plain").putExtra(Intent.EXTRA_TEXT, reply), null))
                                sheetStatus = ""
                            } catch (_: Exception) { sheetStatus = "Shared.ShareFailed" }
                        }
                        TButton(w.get("Compare.Copy")) { sheetStatus = if(copy(reply)) "Shared.ShareCopied" else "Shared.ShareFailed" }
                        if (sheetStatus.isNotEmpty()) Notice(w.get(sheetStatus))
                        TButton(stringResource(R.string.act_close)) { replyOpen = false }
                    }
                }
            }
        }
    }
}
