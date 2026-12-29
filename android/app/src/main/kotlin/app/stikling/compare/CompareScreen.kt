package app.stikling.compare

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
import app.stikling.edits.sheetOwner
import app.stikling.moving.*
import java.util.UUID
import kotlinx.coroutines.*

/** More → Compare. A detail callback handles only relative local plant/propagation links. The public lookup is injectable. */
@Composable
internal fun CompareScreen(collection:CollectionView,onBack:()->Unit,onSubject:(String)->Unit,
    lookup:suspend (String)->PublicLookup = ::publicCompare) {
    val context=LocalContext.current
    TransferHost(collection,"compare","Compare.Heading",R.string.more,false,onBack){s,w,dir->
        val source=rememberSaveable{UUID.randomUUID().toString()}
        val replyToken=rememberSaveable{UUID.randomUUID().toString()}
        val file=remember(source){TransferDraft(dir,source,s.active.sheetOwner)}
        val replyFile=remember(replyToken){TransferDraft(dir,replyToken,s.active.sheetOwner)}
        var loaded by remember{mutableStateOf(false)}
        var input by remember{mutableStateOf("")}
        var submitted by rememberSaveable{mutableStateOf(false)}
        var plain by rememberSaveable{mutableStateOf("")}
        var localRevision by remember{mutableIntStateOf(0)}
        var lookupRevision by remember{mutableIntStateOf(0)}
        var busy by remember{mutableStateOf(false)}
        var note by rememberSaveable{mutableStateOf("")};var noteFor by rememberSaveable{mutableStateOf("")}
        var mine by remember(s){mutableStateOf<MyCompareList?>(null)}
        var covers by remember(s){mutableStateOf(emptyMap<String,String>())}
        var phase by remember(s){mutableStateOf<ComparePageState>(ComparePageState.Input())}
        var replyOpen by rememberSaveable{mutableStateOf(false)}
        var reply by remember{mutableStateOf("")}
        val scope=rememberCoroutineScope()
        val words=remember(w){ComparePhrase{name,count,args->
            val k="Compare."+name+(if(count==null)"" else if(count==1)"_One" else "_Other")
            val full=if(k in transferStrings)k else listOf("Shared.","Propagations.","PublicPage.").map{it+name}.firstOrNull{it in transferStrings}
            if(full==null)"" else w.get(full,*args.toTypedArray())
        }}
        LaunchedEffect(s){try{input=withContext(Dispatchers.IO){file.load().orEmpty()};reply=withContext(Dispatchers.IO){replyFile.load().orEmpty()};loaded=true}
            catch(e:CancellationException){throw e}catch(_:Exception){note="Compare.Failed"}}
        LaunchedEffect(s,collection.revision,localRevision){try{mine=withContext(Dispatchers.IO){s.comparing()}}
            catch(e:CancellationException){throw e}catch(_:Exception){note="Compare.Failed"}}
        LaunchedEffect(loaded,submitted,plain,lookupRevision){
            if(!loaded)return@LaunchedEffect
            if(!submitted){covers=emptyMap();phase=ComparePageState.Input();return@LaunchedEffect}
            try {
                val p=withContext(Dispatchers.Default){ComparePage.submit(input,s.dictionary,s.everyday)}
                phase=when{p is ComparePageState.Input && p.choice!=null && plain.isNotEmpty()->ComparePage.choose(p,plain=="have")
                    else->p}
                if(p is ComparePageState.Loading){
                    val got=lookup(p.address);covers=got.covers;phase=ComparePage.accepted(phase,p.address,got.list,got.offline,got.code)
                }
            }catch(e:CancellationException){throw e}catch(_:Exception){phase=ComparePageState.Failed(CompareLookup.Failed)}
        }
        fun change(){submitted=false;plain="";replyOpen=false;reply="";replyFile.clear();note=""}
        fun storeReply(value:String){try{replyFile.save(value);reply=value}catch(_:Exception){note="Compare.Failed"}}
        fun copy():Boolean = try{requireNotNull(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(ClipData.newPlainText("",reply));true}
            catch(_:Exception){false}
        fun write(label:String,subject:String,task:suspend ()->Unit){
            if(busy)return;busy=true;scope.launch{
                try{withContext(Dispatchers.IO){task()};noteFor=subject;note=label;localRevision++}
                catch(e:CancellationException){throw e}catch(_:Exception){note="Compare.Failed"}finally{busy=false}
            }
        }
        if(note.isNotEmpty())Notice(w.get(note,noteFor))
        when(val p=phase){
            is ComparePageState.Input->{
                Muted(w.get("Compare.Intro"))
                Panel {
                    OutlinedTextField(input,{ if(it.toByteArray().size<=1024*1024)try{file.save(it);input=it;change()}catch(_:Exception){note="Compare.Failed"} },
                        Modifier.fillMaxWidth(),label={Text(w.get("Compare.InputLabel"))},minLines=4)
                    Muted(w.get("Compare.InputHint"))
                }
                if(p.errorKey!=null)Notice(w.get("Compare."+p.errorKey))
                if(p.choice!=null){Text(w.get("Compare.PlainQuestion"));TButton(w.get("Compare.PlainHave")){plain="have"};TButton(w.get("Compare.PlainWant")){plain="want"}}
                else TPrimary(w.get("Compare.Go"),loaded && !busy){submitted=true;lookupRevision++}
            }
            is ComparePageState.Loading->Notice(w.get("Compare.Loading"))
            is ComparePageState.Failed->{Notice(w.get("Compare."+p.outcome.name));TPrimary(w.get("Compare.PasteInstead")){change()}}
            is ComparePageState.Result->{
                val own=mine?:return@TransferHost
                val result=remember(own,p.list){own.compare(p.list,s.dictionary)}
                Text(p.list.title?:w.get("Compare.TheirList"),style=MaterialTheme.typography.titleLarge); Muted(result.counts(words))
                TButton(w.get("Compare.Change"),!busy){change()}
                if(result.nothingMatches)Panel { Body(w.get("Compare.NothingTitle")); Muted(w.get("Compare.NothingBody")) }
                Text(w.get("Compare.ForYou"),style=MaterialTheme.typography.titleLarge); if(result.forYou.isEmpty())Muted(w.get("Compare.NoneForYou"))
                result.forYou.forEach { item ->
                    Panel {
                        CompareCover(collection.space,item.plant.coverId,item.plant.coverId?.let(covers::get),false,item.plant.propagation)
                        Body(item.plant.named.name)
                        item.difference(words)?.let { Muted(it) }
                        item.plant.spareText(words)?.let { Muted(it) }
                    }
                }
                Text(w.get("Compare.ForThem"),style=MaterialTheme.typography.titleLarge)
                if(!p.list.wishlistShared)Muted(w.get(if(p.fromPage)"Compare.NoWishlistPage" else "Compare.NoWishlistList"))
                else if(result.forThem.isEmpty())Muted(w.get("Compare.NoneForThem"))
                result.forThem.forEach{item->
                    Panel {
                        CompareCover(collection.space,item.coverId,null,true,item.propagation);TButton(item.display){onSubject(item.href)};item.difference(words)?.let{Muted(it)}
                        if(own.mayEdit && item.mayMark && !item.spare)TButton(w.get("Compare.MarkLabel",item.display),!busy){
                            write("Compare.MarkedUpForSwap",item.display){s.write{
                                val fresh=s.comparing()
                                val m=fresh.compare(p.list,s.dictionary).forThem.singleOrNull {it.id==item.id && it.mayMark && !it.spare && it.wish==item.wish}
                                check(m!=null);fresh.markForSwap(m,s.context()) to Unit
                            }}
                        }
                    }
                }
                if(result.more.isNotEmpty())Text(w.get("Compare.More",result.more.size))
                result.more.forEach{plant->
                    Panel {
                        CompareCover(collection.space,plant.coverId,plant.coverId?.let(covers::get),false,plant.propagation);Body(plant.named.name);plant.spareText(words)?.let{Muted(it)}
                        if(own.mayEdit)TButton(w.get("Compare.AddLabel",plant.named.name),!busy){write("Compare.AddedToWishlist",plant.named.name){s.write{
                            val fresh=s.comparing()
                            check(plant in fresh.compare(p.list,s.dictionary).more)
                            listOf(fresh.addWish(plant,s.context())) to Unit
                        }}}
                    }
                }
                if(p.list.unread.isNotEmpty())Panel { Body(w.count("Compare.Unread",p.list.unread.size)); p.list.unread.forEach{Muted(it)} }
                TPrimary(w.get("Compare.ReplyTitle")) { if(!replyOpen && reply.isEmpty())storeReply(result.reply(words));replyOpen=!replyOpen }
                if(replyOpen){
                    OutlinedTextField(reply,::storeReply,Modifier.fillMaxWidth(),label={Text(w.get("Compare.ReplyLabel"))},minLines=3)
                    TButton(w.get("Compare.Copy")){note=if(copy())"Shared.ShareCopied" else "Shared.ShareFailed"}
                    TButton(w.get("Shared.ShareButton")){try{context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND)
                        .setType("text/plain").putExtra(Intent.EXTRA_TEXT,reply),null))}catch(_:Exception){note="Shared.ShareFailed"}}
                    CompareInput.contact(p.list.contact)?.let{address->TButton(w.get("Compare.AskForSwap")){
                        try{when(replyAction(address,copy())){
                            ReplyAction.OpenHttpsAfterCopy->context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(address)))
                            ReplyAction.ComposeMailAfterCopy->context.startActivity(Intent(Intent.ACTION_SENDTO,
                                Uri.parse("mailto:"+Uri.encode(address,"@")+"?body="+Uri.encode(reply))))
                            ReplyAction.CopyFailed->note="Shared.ShareFailed"
                            ReplyAction.Sheet->Unit
                        }}catch(_:Exception){note="Shared.ShareFailed"}
                    }}
                }
            }
        }
    }
}
