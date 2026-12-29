package app.stikling.readings

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import app.stikling.problems.Body
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Title
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.core.lights.*
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.edits.FormQuestion
import kotlinx.datetime.LocalDate

private val meterLabels=linkedMapOf("day" to R.string.r7_readingdate,"time" to R.string.room_readings_reading_time,
    "lux" to R.string.r7_readinglight,"temperatureC" to R.string.r7_readingtemperature,"humidityPercent" to R.string.r7_readinghumidity,
    "window" to R.string.room_readings_reading_window,"notes" to R.string.r7_readingnote)
private fun RoomMeterForm.boxes()=mapOf("day" to day.toString(),"time" to time.orEmpty(),"lux" to light.orEmpty(),
    "temperatureC" to temperature.orEmpty(),"humidityPercent" to humidity.orEmpty(),"window" to window.orEmpty(),"notes" to notes.orEmpty())
private fun RoomLightGuess.res()=when(this){RoomLightGuess.Low->R.string.room_readings_reading_guess_low
    RoomLightGuess.Medium->R.string.room_readings_reading_guess_medium;RoomLightGuess.BrightIndirect->R.string.room_readings_reading_guess_bright_indirect
    RoomLightGuess.DirectSun->R.string.room_readings_reading_guess_direct_sun}

@Composable
internal fun RoomReadingsScreen(collection:CollectionView,placeId:String,onBack:()->Unit){
    RoomsHost(collection,"readings:"+placeId,onBack,stringResource(R.string.rooms_title)){s,a,lang->
        val draft=rememberRoomDraft(); val q=remember {mutableStateOf<FormQuestion?>(null)}
        CompositionLocalProvider(RoomQuestions provides q){
            Snapshot(s,collection.revision,a.refresh,lang,{s.meter(placeId,lang.startsWith("da"))}){snapshot->
                if(snapshot==null){Text(stringResource(R.string.rooms_gone));return@Snapshot}
                val page=snapshot.page
                val title = stringResource(R.string.room_readings_readings_page_title,page.placeName)
                RoomParent(if (draft.open && page.mayEdit) title else page.placeName)
                Title(title)
                if(draft.open && page.mayEdit){
                    val f=draft.values
                    val date=runCatching {LocalDate.parse(f.getValue("day"))}.getOrNull()
                    val units=PlantFormUnits("i" in draft.data.box("units"),"f" in draft.data.box("units"),lang.startsWith("da"))
                    val form=date?.let {RoomMeterForm(it,f["time"],f["lux"],f["temperatureC"],f["humidityPercent"],f["window"],f["notes"])}
                    Panel {
                        for((name,res) in meterLabels) {
                            val suffix=when(name){"lux"->if(units.inches)" (fc)" else " (lux)"
                                "temperatureC"->if(units.fahrenheit)" (°F)" else " (°C)";"humidityPercent"->" (%)";else->""}
                            BoxField(draft,name,stringResource(res)+suffix,if(name=="window")60 else if(name=="notes") Int.MAX_VALUE else 256,actions=a)
                            if(name=="time"){
                                Muted(stringResource(R.string.room_readings_reading_time_hint))
                                if(form?.validTime()==false)Text(stringResource(R.string.r7_readingtimeinvalid),androidx.compose.ui.Modifier.live())
                            }
                            if(name=="lux") units.readRoomValues(f["lux"],null,null).lux?.let {Text(stringResource(roomLightGuess(it).res()))}
                            if(name=="window")page.windows.forEach { nameHint->RoomTextButton(enabled=!a.busy,onClick={if(!a.busy)draft.set("window",nameHint)}){Text(nameHint)} }
                        }
                    }
                    val problems=if(form==null)emptyList() else readingProblems(page.placeId,form.day,s.now().date,
                        units.readRoomValues(form.light,form.temperature,form.humidity))
                    if(form!=null) problems.forEach { p->Text(stringResource(when(p){
                        RoomReadingProblem.Future->R.string.room_readings_reading_future
                        RoomReadingProblem.NeedsPlace->R.string.room_readings_reading_needs_place
                        RoomReadingProblem.NeedsValue->R.string.room_readings_reading_needs_value
                        RoomReadingProblem.LuxRange->R.string.room_readings_reading_lux_range
                        RoomReadingProblem.TemperatureRange->R.string.room_readings_reading_temperature_range
                        RoomReadingProblem.HumidityRange->R.string.room_readings_reading_humidity_range
                    })) }
                    FormControls(draft,a,meterLabels,save={answer->
                        if(form!=null){
                            val touched=f.filter { (k,v)->draft.initial.box(k)!=v }.keys
                            val id=draft.id;val raw=draft.raw(s,"placeReadings")
                            a.run(q.value,draft::close){s.meterSave(id,placeId,raw,units,form,touched,answer)}
                        }
                    },enabled=form!=null&&form.validTime()&&problems.isEmpty(),remove=if(!draft.existing)null else ({
                        val raw=requireNotNull(draft.raw(s,"placeReadings"))
                        a.run(done=draft::close){s.removeMeter(raw.key.id,placeId,raw)}
                    }))
                }else {
                    Muted(stringResource(R.string.room_readings_readings_hint,page.placeName))
                    val u=(if(page.units.inches)"i" else "")+(if(page.units.fahrenheit)"f" else "")
                    if(page.mayEdit) PrimaryButton(stringResource(R.string.room_readings_reading_add), true, {
                        draft.start(null,page.open(s.now()).boxes(),u)
                    })
                    if(page.rows.isEmpty())Text(stringResource(R.string.room_readings_readings_empty,page.placeName))
                    for(row in page.rows){ key(row.id){
                        Panel {
                            Text(snapshot.dates.reading(row.day,row.time), style=MaterialTheme.typography.titleMedium)
                            Body(row.values.labels(page.units).joinToString(" · "))
                            row.lightGuess?.let { Muted(stringResource(it.res())) }
                            row.detailWindow?.let { Muted(it) }; row.shownNotes?.let { Body(it) }
                            if(page.mayEdit) RoomTextButton(onClick={draft.start(snapshot.sources.getValue(row.id),page.open(s.now(),row).boxes(),u)}){
                                Text(stringResource(R.string.room_readings_reading_correct))}
                        }
                    }}
                }
            }
        }
    }
}
