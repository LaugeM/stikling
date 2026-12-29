package app.stikling.numbers

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.problems.PrimaryButton
import app.stikling.core.stats.*
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** [photos] is what the pictures on the cards were when the video was made. */
private data class ReadyVideo(val specs: List<YearArtwork>, val media: YearMediaAccess, val photos: String, val file: File)

/** No private losses enter this function: it receives only the deck and the safe photo metadata. */
@Composable
internal fun YearDeckActions(year: Int, cards: List<YearCardWords>, card: YearCardWords, photos: YearDeckMedia,
    media: YearMediaAccess, saveController: YearSaveController, revision: Long? = null, photoRevision: Long = 0) {
    val context = LocalContext.current
    val exporter = remember(media) { YearFiles(media) }
    val scope = rememberCoroutineScope()
    val prefs = remember(context) { context.getSharedPreferences("number-card-options", 0) }
    // Format is a device-only choice. The rest is saved in this year's owner-keyed composition.
    var formatName by rememberSaveable { mutableStateOf(prefs.getString("year-format", YearCardFormat.Story.name) ?: YearCardFormat.Story.name) }
    val format = YearCardFormat.entries.firstOrNull { it.name == formatName } ?: YearCardFormat.Story
    var excluded by rememberSaveable(year) { mutableStateOf(emptyList<String>()) }
    var swaps by rememberSaveable(year) { mutableStateOf(emptyList<String>()) }
    val candidateIds = photos.collage.map { it.id }
    val chosen = yearCollage(candidateIds, swaps, format)
    val ids = cards.map { it.id }
    val included = includedYearCards(ids,excluded.toSet())
    fun spec(words: YearCardWords) = YearArtwork(words,photos.forCard(words.id,chosen),format)
    val visible = spec(card)
    val selected = cards.filter { it.id in included }.map(::spec)
    val snapshot=YearSaveSnapshot(year,selected,media,revision)
    SideEffect { saveController.publish(snapshot) }
    val currentSnapshot by rememberUpdatedState(snapshot)
    val currentSelected by rememberUpdatedState(selected)
    val currentVisible by rememberUpdatedState(visible)
    val currentMedia by rememberUpdatedState(media)
    var drawn by remember(visible,media) { mutableStateOf<DrawnYearArtwork?>(null) }
    var drawing by remember(visible,media) { mutableStateOf(true) }
    var ready by remember { mutableStateOf<ReadyVideo?>(null) }
    val matchingVideo = ready?.takeIf { it.specs == selected && it.media == media }
    var working by remember { mutableStateOf<Job?>(null) }
    var videoProgress by remember { mutableStateOf<Float?>(null) }
    var message by remember { mutableStateOf<Int?>(null) }
    val busy = working != null || saveController.busy
    val capable = remember(format) { yearVideoAvailable(visible) }
    LaunchedEffect(ids,chosen) {
        excluded=excluded.filter { it in ids }
        if (swaps!=chosen) swaps=chosen
    }
    LaunchedEffect(selected,media) {
        if (ready?.specs != selected || ready?.media != media) {
            ready=null // An explicitly shared file may still be read by the receiving app.
        }
    }
    // A photo that arrives is drawn in place of the card as it was, without the buttons jumping.
    LaunchedEffect(visible,media,photoRevision) {
        try {
            drawn=withContext(Dispatchers.IO) { drawYearArtwork(visible,432,media::photo) }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { drawn=null }
        drawing=false
    }
    LaunchedEffect(photoRevision,ready) {
        val video=ready ?: return@LaunchedEffect
        val now=try { withContext(Dispatchers.IO) { video.media.photoIdentity(video.specs.photoIds()) } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
        if (now!=video.photos) ready=null
    }

    suspend fun saveFile(file: File,mime: String) {
        media.checkOwner()
        saveController.save(file,mime,currentSnapshot)
    }
    // The picker has its own copy of what is saved, so the exported ones aren't needed after that.
    suspend fun drop(files: List<File>) = withContext(NonCancellable+Dispatchers.IO) {
        files.firstOrNull()?.parentFile?.deleteRecursively()
    }
    fun share(files: List<File>,mime: String) {
        media.checkOwner()
        context.startActivity(Intent.createChooser(yearShareIntent(context,files,mime),null))
    }
    fun start(error: Int = R.string.numbers_year_export_failed, action: suspend () -> Unit) {
        if (working!=null || saveController.busy) return
        message=null
        // Start after assigning the Job, so synchronous actions neither leave it stuck nor start twice.
        val job=scope.launch(start=kotlinx.coroutines.CoroutineStart.LAZY) {
            try { media.checkOwner(); action() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { message=error }
            finally { working=null;videoProgress=null }
        }
        working=job
        job.start()
    }
    if (!busy) NumbersPicker(stringResource(R.string.numbers_year_size),format,YearCardFormat.entries,{it.label}) { formatPick ->
        formatName=formatPick.name;prefs.edit().putString("year-format",formatName).apply()
    } else Text(stringResource(R.string.numbers_year_size)+": "+format.label)

    // The place is kept while the card is drawn, so the buttons below don't jump when you go to the next card.
    val place=Modifier.fillMaxWidth().aspectRatio(format.width.toFloat()/format.height)
    if (drawing) Spacer(place)
    drawn?.let { picture ->
        Image(picture.bitmap.asImageBitmap(),contentDescription=null,modifier=place)
        if (picture.missing>0) Text(stringResource(R.string.numbers_year_missing))
    }
    if (card.id=="collage" && candidateIds.size>chosen.size) {
        Text(stringResource(R.string.numbers_year_swap_hint))
        chosen.forEachIndexed { index,_ ->
            OutlineButton(stringResource(R.string.numbers_year_swap_number,index+1),onClick={
                swaps=swapYearPhoto(candidateIds,chosen,index)
            },enabled=!busy)
        }
    }
    if (card.id !in included) Text(stringResource(R.string.numbers_year_left_out))
    OutlineButton(stringResource(if (card.id in included) R.string.numbers_year_leave_out else R.string.numbers_year_put_back),
        { excluded=if (card.id in excluded) excluded-card.id else excluded+card.id },enabled=!busy)
    val one=card.id in included && drawn!=null
    PrimaryButton(stringResource(R.string.numbers_year_save), enabled = !busy && one, onClick = {
        start {
            val files=exporter.images(year,listOf(visible))
            try {
                check(currentVisible==visible && visible in currentSelected)
                saveFile(files.single(),"image/jpeg")
            } finally { drop(files) }
        }
    })
    OutlineButton(stringResource(R.string.numbers_year_share),{
        start {
            val files=exporter.images(year,listOf(visible))
            check(currentVisible==visible && visible in currentSelected)
            share(files,"image/jpeg")
        }
    },enabled=!busy && one)
    if (selected.isNotEmpty()) {
        OutlineButton(stringResource(R.string.numbers_year_save_all,selected.size),{
            start {
                val files=exporter.images(year,selected)
                try {
                    val zip=exporter.archive(year,files)
                    check(currentSelected==selected)
                    saveFile(zip,"application/zip")
                } finally { drop(files) }
            }
        },enabled=!busy)
        Text(stringResource(R.string.numbers_year_save_archive))
        OutlineButton(stringResource(R.string.numbers_year_share_all,selected.size),{
            start {
                val files=exporter.images(year,selected)
                check(currentSelected==selected);share(files,"image/jpeg")
            }
        },enabled=!busy)
    }
    if (selected.size>=2) {
        if (!capable) Text(stringResource(R.string.numbers_year_video_unsupported))
        else if (matchingVideo==null) OutlineButton(stringResource(R.string.numbers_year_make_video),{
            start(R.string.numbers_year_video_failed) {
                videoProgress=0f
                val pictures=withContext(Dispatchers.IO) { media.photoIdentity(selected.photoIds()) }
                val file=exporter.movie(year,selected) { videoProgress=it }
                if (currentSelected!=selected || currentMedia!=media) { file.delete();return@start }
                ready=ReadyVideo(selected,media,pictures,file)
            }
        },enabled=!busy)
        else {
            OutlineButton(stringResource(R.string.numbers_year_save_video),{ start { check(currentSelected==matchingVideo.specs);saveFile(matchingVideo.file,"video/mp4") } },enabled=!busy)
            OutlineButton(stringResource(R.string.numbers_year_share_video),{ start { check(currentSelected==matchingVideo.specs);share(listOf(matchingVideo.file),"video/mp4") } },enabled=!busy)
        }
    }
    videoProgress?.let { p ->
        Text(stringResource(R.string.numbers_year_making_video))
        LinearProgressIndicator(progress={p},modifier=Modifier.fillMaxWidth())
        OutlineButton(stringResource(R.string.numbers_year_cancel),{ working?.cancel() })
    }
    message?.let { Text(stringResource(it),Modifier.semantics { liveRegion=LiveRegionMode.Polite }) }
}
