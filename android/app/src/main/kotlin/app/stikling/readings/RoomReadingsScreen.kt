package app.stikling.readings

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.stikling.problems.Body
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Title
import app.stikling.StiklingApplication
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.core.lights.*
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.plants.DayField
import kotlinx.datetime.LocalDate

private val meterLabels=linkedMapOf("day" to R.string.r7_readingdate,"time" to R.string.room_readings_reading_time,
    "lux" to R.string.r7_readinglight,"temperatureC" to R.string.r7_readingtemperature,"humidityPercent" to R.string.r7_readinghumidity,
    "window" to R.string.room_readings_reading_window,"notes" to R.string.r7_readingnote)
private val numberBoxes=listOf("lux","temperatureC","humidityPercent")
private fun RoomMeterForm.boxes()=mapOf("day" to day.toString(),"time" to time.orEmpty(),"lux" to light.orEmpty(),
    "temperatureC" to temperature.orEmpty(),"humidityPercent" to humidity.orEmpty(),"window" to window.orEmpty(),"notes" to notes.orEmpty())
internal fun RoomLightGuess.guessText()=when(this){RoomLightGuess.Low->R.string.room_readings_reading_guess_low
    RoomLightGuess.Medium->R.string.room_readings_reading_guess_medium;RoomLightGuess.BrightIndirect->R.string.room_readings_reading_guess_bright_indirect
    RoomLightGuess.DirectSun->R.string.room_readings_reading_guess_direct_sun}

@Composable
internal fun RoomReadingsScreen(collection:CollectionView,placeId:String,onBack:()->Unit){
    val app=LocalContext.current.applicationContext as StiklingApplication
    RoomReadingsScreen(collection,placeId,{app.records.open()},onBack)
}

@Composable
internal fun RoomReadingsScreen(collection:CollectionView,placeId:String,openStore:suspend ()->RecordStore,onBack:()->Unit){
    RoomReadingsAt(collection, placeId.substringBefore('/'), placeId.substringAfter('/', "").ifEmpty { null }, openStore, onBack)
}

@Composable
private fun RoomReadingsAt(collection: CollectionView, placeId: String, pointId: String?,
    openStore: suspend () -> RecordStore, onBack: () -> Unit) {
    val route = "readings:" + placeId + (pointId?.let { "/$it" } ?: "")
    RoomsHost(collection,route,onBack,stringResource(R.string.rooms_title),
        waitForSnapshot=true,openStore=openStore){s,a,lang->
        val draft=rememberRoomDraft(s.active.person)
        RoomGuard(s,a,draft,"room-reading")
        CloseWhenSaved(a,draft)
        Snapshot(s,collection.revision,a.refresh,lang,{s.meter(placeId,lang.startsWith("da"))}){snapshot->
            // A room removed elsewhere still has its open form, so what was typed isn't gone with it
            val page=snapshot?.page
            val unitsCode = page?.units?.let {
                (if (it.inches) "i" else "") + (if (it.fahrenheit) "f" else "")
            }.orEmpty()
            fun editReading(row: RoomMeterRow, source: RawRecord) {
                val currentPage = requireNotNull(page)
                val values = currentPage.open(s.now(), row).boxes().mapValues { (key, value) ->
                    boxShown(key, value, lang.startsWith("da"))
                }
                draft.start(source, values, unitsCode, currentPage.placeName)
            }
            // A point opens only its own editor. Check it against the fresh snapshot and return
            // to the chart when the draft closes, including after a rotation.
            if (pointId != null) {
                var visited by rememberSaveable { mutableStateOf(draft.open) }
                if (!draft.open) {
                    LaunchedEffect(pointId, page) {
                        if (!s.current()) return@LaunchedEffect
                        val row = page?.rows?.find { it.id == pointId }
                        val source = snapshot?.sources?.get(pointId)
                        if (visited || page?.mayEdit != true) onBack()
                        else if (pointId == "new") {
                            draft.start(null,page.open(s.now()).boxes(),unitsCode,page.placeName)
                            visited = true
                        } else if (row == null || source == null) onBack()
                        else {
                            editReading(row, source)
                            visited = true
                        }
                    }
                    return@Snapshot
                }
            }
            val editing=draft.open && (page?.mayEdit ?: s.active.canEdit)
            if(page==null && !editing){Text(stringResource(R.string.rooms_gone));return@Snapshot}
            val placeName=page?.placeName ?: draft.place
            val title = stringResource(R.string.room_readings_readings_page_title,placeName)
            val dates=snapshot?.dates ?: RoomShelfDates(lang.startsWith("da"))
            RoomParent(if (editing && pointId == null) title else placeName)
            Title(title)
            if(editing){
                val f=draft.values
                val date=runCatching {LocalDate.parse(f.getValue("day"))}.getOrNull()
                val units=PlantFormUnits("i" in draft.data.box("units"),"f" in draft.data.box("units"),lang.startsWith("da"))
                val boxProblems=numberBoxes.mapNotNull { name -> numberProblem(name,f[name].orEmpty())?.let { name to it } }.toMap()
                fun number(name:String)=f[name]?.let(::typedNumber)
                val form=date?.let {RoomMeterForm(it,f["time"],number("lux"),number("temperatureC"),number("humidityPercent"),
                    f["window"],f["notes"])}
                val labels=meterLabels.mapValues { (name,res) ->
                    stringResource(res)+when(name){"lux"->if(units.inches)" (fc)" else " (lux)"
                        "temperatureC"->if(units.fahrenheit)" (°F)" else " (°C)";"humidityPercent"->" (%)";else->""}
                }
                if(page==null) Text(stringResource(R.string.rooms_gone),Modifier.live())
                Panel {
                    for((name,label) in labels) {
                        if(name=="day"){
                            val today=s.now().date
                            DayField(label,date?.let(dates::day).orEmpty(),date ?: today,today,today){
                                if(!a.busy)draft.set("day",it.toString())
                            }
                            continue
                        }
                        BoxField(draft,name,label,if(name=="window")60 else if(name=="notes") Int.MAX_VALUE else 256,actions=a,
                            number=name in numberBoxes,problem=boxProblems[name]?.let { stringResource(it) })
                        if(name=="time"){
                            Muted(stringResource(R.string.room_readings_reading_time_hint))
                            if(form?.validTime()==false)Text(stringResource(R.string.r7_readingtimeinvalid),Modifier.live())
                        }
                        if(name=="lux" && "lux" !in boxProblems) units.readRoomValues(number("lux"),null,null).lux?.let {
                            Text(stringResource(roomLightGuess(it).guessText()))
                        }
                        if(name=="window")page?.windows.orEmpty().forEach { nameHint->
                            RoomTextButton(enabled=!a.busy,onClick={if(!a.busy)draft.set("window",nameHint)}){Text(nameHint)}
                        }
                    }
                }
                val problems=if(form==null)emptyList() else readingProblems(page?.placeId ?: placeId,form.day,s.now().date,
                    units.readRoomValues(form.light,form.temperature,form.humidity))
                    // A box that can't be read says so itself, and isn't missing
                    .filterNot { it==RoomReadingProblem.NeedsValue && boxProblems.isNotEmpty() }
                problems.forEach { p->Text(stringResource(when(p){
                    RoomReadingProblem.Future->R.string.room_readings_reading_future
                    RoomReadingProblem.NeedsPlace->R.string.room_readings_reading_needs_place
                    RoomReadingProblem.NeedsValue->R.string.room_readings_reading_needs_value
                    RoomReadingProblem.LuxRange->R.string.room_readings_reading_lux_range
                    RoomReadingProblem.TemperatureRange->R.string.room_readings_reading_temperature_range
                    RoomReadingProblem.HumidityRange->R.string.room_readings_reading_humidity_range
                })) }
                val opening=draft.form
                FormControls(draft,a,label={ labels[it] ?: it },shown={ field,value ->
                    if(field=="day") runCatching { dates.day(LocalDate.parse(value)) }.getOrDefault(value)
                    else boxShown(field,units.boxText(field,value),lang.startsWith("da"))
                },save={answer->
                    if(form!=null){
                        val touched=f.filter { (k,v)->draft.initial.box(k)!=v }.keys
                        val id=draft.id;val raw=draft.raw(s,"placeReadings")
                        a.run(asks=true,result={RoomDone(opening)}){s.meterSave(id,placeId,raw,units,form,touched,answer)}
                    }
                },enabled=page!=null&&form!=null&&form.validTime()&&problems.isEmpty()&&boxProblems.isEmpty(),
                    remove=if(!draft.existing || page==null)null else ({
                        val raw=requireNotNull(draft.raw(s,"placeReadings"))
                        a.run(result={RoomDone(opening)}){s.removeMeter(raw.key.id,placeId,raw)}
                    }))
            }else if(page!=null){
                Muted(stringResource(R.string.room_readings_readings_hint,page.placeName))
                if(page.mayEdit) PrimaryButton(stringResource(R.string.room_readings_reading_add), true, {
                    draft.start(null,page.open(s.now()).boxes(),unitsCode,page.placeName)
                })
                if(page.rows.isEmpty())Text(stringResource(R.string.room_readings_readings_empty,page.placeName))
                for(row in page.rows){ key(row.id){
                    Panel {
                        Text(dates.reading(row.day,row.time), style=MaterialTheme.typography.titleMedium)
                        Body(row.values.labels(page.units).joinToString(" · "))
                        row.lightGuess?.let { Muted(stringResource(it.guessText())) }
                        row.detailWindow?.let { Muted(it) }; row.shownNotes?.let { Body(it) }
                        if(page.mayEdit) RoomTextButton(onClick={
                            editReading(row, snapshot.sources.getValue(row.id))
                        }){ Text(stringResource(R.string.room_readings_reading_correct))}
                    }
                }}
            }
        }
    }
}
