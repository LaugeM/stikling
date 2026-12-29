package app.stikling.labels

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stikling.*
import app.stikling.R
import app.stikling.core.labels.*
import kotlinx.coroutines.*
import kotlinx.datetime.TimeZone

/** Open l/{code}. Replaces a successful lookup; does not open a camera or initiate sync unless the user chooses Retry. */
@Composable internal fun LabelLink(code:String?,accountAvailable:Boolean,onReplace:(String)->Unit,onNavigate:(String)->Unit){
    val app=LocalContext.current.applicationContext as StiklingApplication
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val revision by app.collectionView.collectAsStateWithLifecycle()
    val active=sync.active; val replace by rememberUpdatedState(onReplace)
    key(code,active?.space,active?.person){
        var timeout by remember {mutableStateOf(false)}
        LaunchedEffect(Unit){delay(20_000);timeout=true}
        var attempt by remember{mutableIntStateOf(0)}
        var verdict by remember {mutableStateOf<LabelDestination?>(null)}
        var fail by remember {mutableStateOf(false)}
        val access=LabelAccess(accountAvailable,sync.signedIn,sync.running,sync.lastSuccess!=null,sync.failed || sync.tooOld || sync.unreachable,if(timeout)20_000 else 0)
        LaunchedEffect(active,access,revision,attempt){fail=false
            try {
                val next=if(LabelRoutes.parseCode(code)==null)LabelDestination.Bad else if(active==null)access.withoutCollection(code) else
                    LabelPageLoader(app.records.open(),active.space,TimeZone.currentSystemDefault()).open(code,access)
                if(app.sync.state.value.active==active)verdict=next
            }catch(e:CancellationException){throw e}catch(_:Exception){verdict=null;fail=true}
        }
        LaunchedEffect(verdict){(verdict as? LabelDestination.Open)?.let{replace(it.path)}}
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            val v=verdict
            if(fail){Text(stringResource(R.string.ci_load_failed));Button(onClick={attempt++}){Text(stringResource(R.string.plants_retry))};return@Column}
            val r=when(v){LabelDestination.Bad->R.string.labels_link_bad_title to R.string.labels_link_bad_text
                LabelDestination.Deleted->R.string.labels_link_deleted_title to R.string.labels_link_deleted_text
                LabelDestination.SyncFailed->R.string.labels_link_sync_failed_title to R.string.labels_link_sync_failed_text
                is LabelDestination.SignedOut->R.string.labels_link_signed_out_title to R.string.labels_link_signed_out_text
                LabelDestination.NotMine->R.string.labels_link_not_mine_title to R.string.labels_link_not_mine_text
                else->R.string.labels_link_waiting_title to R.string.labels_link_waiting_text}
            Text(stringResource(r.first),style=MaterialTheme.typography.headlineMedium);Text(stringResource(r.second))
            if(v is LabelDestination.SignedOut){v.signInPath?.let{path->Button(onClick={onNavigate(path)}){Text(stringResource(R.string.sign_in))}}
                Text(stringResource(R.string.labels_link_about));TextButton(onClick={onNavigate("")}){Text(stringResource(R.string.labels_link_about_link))}}
            when(v){
                LabelDestination.Bad->TextButton(onClick={onNavigate("")}){Text(stringResource(R.string.labels_link_go_to_stikling))}
                LabelDestination.Deleted,LabelDestination.NotMine->TextButton(onClick={onNavigate("plants")}){Text(stringResource(R.string.labels_link_go_to_plants))}
                LabelDestination.SyncFailed->Button(onClick={if(app.sync.state.value.active==active)app.sync.refresh()}){Text(stringResource(R.string.sync_retry))}
                LabelDestination.Waiting,null->LinearProgressIndicator(Modifier.fillMaxWidth())
                else->Unit
            }
        }
    }
}
