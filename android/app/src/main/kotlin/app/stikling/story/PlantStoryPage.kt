package app.stikling.story

import android.content.Context
import android.print.PrintManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.stikling.*
import app.stikling.R
import app.stikling.problems.BackButton
import app.stikling.problems.Buttons
import app.stikling.problems.Heading
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Title
import app.stikling.core.plants.*
import app.stikling.plants.LocalPhoto
import kotlinx.coroutines.*

private val choiceSaver = listSaver<StorySelection, Any>(
    save = { listOf(ArrayList(it.photos),ArrayList(it.notes),it.words,it.showPhotos,it.showNotes,it.showAbout,it.showOrigin,it.showOffspring) },
    restore = { a -> StorySelection((a[0] as List<*>).filterIsInstance<String>().toSet(),
        (a[1] as List<*>).filterIsInstance<String>().toSet(),a[2] as String,a[3] as Boolean,a[4] as Boolean,
        a[5] as Boolean,a[6] as Boolean,a[7] as Boolean) },
)

/** Open from the plant menu. This is a private paper draft, not an edit of the plant. */
@Composable
internal fun PlantStoryPage(collection: CollectionView, plantId: String, onBack: () -> Unit) {
    StoryHost(collection,plantId,R.string.plant_story_not_found,onBack,pinned=true, read={ src ->
        PlantHistoryPages(src.store,src.owner.space,src.zone).story(plantId,src.language)
    }) { story, owner, app, dates ->
        val resources=LocalResources.current
        var choice by rememberSaveable(stateSaver=choiceSaver) { mutableStateOf(story.firstChoice()) }
        val paper=remember(story,choice) { story.paper(choice) }
        val lines=remember(paper,resources,dates) { paper.lines(resources,dates) }
        val scope=rememberCoroutineScope()
        val context=LocalContext.current
        var preparing by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        var missing by remember { mutableIntStateOf(0) }
        val canPrint={ app.sync.state.value.active?.let { it.space==owner.space && it.person==owner.person } == true }
        val printAction: () -> Unit = {
            if (!preparing && canPrint()) {
                preparing=true; failed=false; missing=0
                scope.launch {
                    try {
                        val printable = withContext(Dispatchers.IO) {
                            paper.printablePhotos(
                                decode = { id ->
                                    if (!canPrint()) throw CancellationException()
                                    localStoryBitmap(app.media,owner.space,id) { chosen ->
                                        if (!canPrint()) throw CancellationException()
                                        app.sync.fetchFullPhoto(owner.space,chosen)
                                    }
                                },
                                release = { it.recycle() },
                            )
                        }
                        if (canPrint()) {
                            missing = printable.missing
                            val title=resources.getString(R.string.plant_story_page_title,story.plant.name)
                            val adapter=StoryPrint(context.applicationContext, title, printable.paper.lines(resources, dates),
                                app.media, owner.space, dates, canPrint,
                                resources.getString(R.string.st_history_load_failed) + " " + resources.getString(R.string.ci_try_again))
                            (context.getSystemService(Context.PRINT_SERVICE) as PrintManager).print(title,adapter,null)
                        }
                    } catch(e: CancellationException) { throw e }
                    catch(_: Exception) { failed=true }
                    finally { preparing=false }
                }
            }
        }
        StoryList {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    BackButton(story.plant.name, onBack)
                    Title(stringResource(R.string.plant_story_heading))
                    Muted(stringResource(R.string.plant_story_intro))
                    if (story.showsNothingYet) Muted(stringResource(R.string.plant_story_nothing_yet))
                }
            }
            item {
                Panel {
                    OutlinedTextField(choice.words,{choice=choice.copy(words=it)},Modifier.fillMaxWidth(),
                        label={Text(stringResource(R.string.plant_story_your_words))},
                        supportingText={Text(stringResource(R.string.plant_story_your_words_hint))},minLines=2)
                    if (story.hasLegend) Heading(stringResource(R.string.plant_story_what_goes_on))
                    if(story.photos.isNotEmpty()) Pick(stringResource(R.string.st_history_photos),choice.showPhotos){choice=choice.copy(showPhotos=it)}
                    if(story.notes.isNotEmpty()) Pick(stringResource(R.string.st_history_notes),choice.showNotes){choice=choice.copy(showNotes=it)}
                    if(story.about!=null) Pick(stringResource(R.string.st_history_about_it),choice.showAbout){choice=choice.copy(showAbout=it)}
                    if(!story.origin.isEmpty) Pick(stringResource(R.string.st_history_came_from),choice.showOrigin){choice=choice.copy(showOrigin=it)}
                    if(story.hasOffspringSection) Pick(stringResource(R.string.plant_story_come_from_it),choice.showOffspring){choice=choice.copy(showOffspring=it)}
                }
            }
            if (choice.showPhotos && story.photos.isNotEmpty()) {
                item { PickTools(stringResource(R.string.plant_story_choose_photos),choice.photos.size,story.photos.size){choice=story.choosePhotos(choice,it)} }
                items(story.photos.size, key={"p:"+story.photos[it].id}) { i ->
                    val photo=story.photos[i]; val label=stringResource(R.string.plant_story_photo_from,dates.day(photo.day))
                    Panel {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            LocalPhoto(app.media,owner.space,PlantPicture(photo.id,null,null),label,Modifier.size(48.dp),inRow=true)
                            Pick(label,photo.id in choice.photos){choice=choice.togglePhoto(photo.id)}
                        }
                    }
                }
            }
            if (choice.showNotes && story.notes.isNotEmpty()) {
                item { PickTools(stringResource(R.string.plant_story_choose_notes),choice.notes.size,story.notes.size){choice=story.chooseNotes(choice,it)} }
                items(story.notes.size,key={"n:"+story.notes[it].pickId}) { i ->
                    val n=story.notes[i]
                    Panel { Pick(dates.day(n.day)+" · "+n.text,n.pickId in choice.notes){choice=choice.toggleNote(n.pickId)} }
                }
            }
            item { Heading(stringResource(R.string.plant_story_paper_label)) }
            items(lines.size) { i ->
                Column(Modifier.fillMaxWidth().background(Color.White).padding(horizontal=16.dp,vertical=5.dp)) {
                    when(val block=lines[i]) {
                        is PaperLine.Words -> Text(block.text,color=Color.Black)
                        is PaperLine.Heading -> Text(block.text,color=Color.Black,style=MaterialTheme.typography.titleLarge)
                        is PaperLine.Pictures -> for (row in block.photos.chunked(block.columns)) {
                            Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                                row.forEach { photo -> val date=dates.day(photo.day)
                                    Column(Modifier.weight(1f)) {
                                        LocalPhoto(app.media,owner.space,PlantPicture(photo.id,null,stringResource(R.string.plant_story_photo_from,date)),
                                            date,Modifier.fillMaxWidth().aspectRatio(1f),large=true)
                                        Text(date,color=Color.Black)
                                    }
                                }
                                repeat(block.columns-row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
            }
            item {
                PrimaryButton(stringResource(R.string.st_history_sitter_print), enabled = !preparing, onClick = printAction)
                if(preparing) Text(stringResource(R.string.plant_story_getting_ready))
                if(missing>0) Text(pluralStringResource(R.plurals.plant_story_photos_missing,missing,missing))
                if(failed) Text(stringResource(R.string.st_history_print_failed))
            }
        }
    }
}

@Composable
private fun Pick(label:String, value:Boolean, onChange:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).toggleable(value=value,role=Role.Checkbox,onValueChange=onChange),
        verticalAlignment=Alignment.CenterVertically) {
        Checkbox(value,null); Spacer(Modifier.width(8.dp)); Text(label)
    }
}
@Composable
private fun PickTools(title:String, selected:Int, total:Int, choose:(Boolean)->Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Heading(title)
        Muted(stringResource(R.string.st_history_picked_of,selected,total))
        Buttons {
            StoryLink(stringResource(R.string.st_history_choose_all)){choose(true)}
            StoryLink(stringResource(R.string.st_history_choose_none)){choose(false)}
        }
    }
}
