package app.stikling.readings

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.core.lights.RoomScreenEdits
import app.stikling.edits.FormQuestion
import app.stikling.core.today.DaylightToday
import kotlin.math.*
import kotlin.time.DurationUnit
import androidx.compose.ui.res.pluralStringResource

private val lampLabels=linkedMapOf("name" to R.string.r7_lampname,"placeId" to R.string.r7_lamplights,
    "watts" to R.string.r7_lampwattslabel,"hoursPerDay" to R.string.r7_lamphourslabel,"notes" to R.string.r7_lampnote)

@Composable
internal fun RoomGrowLightsScreen(collection:CollectionView,placeId:String,onBack:()->Unit){
    RoomsHost(collection,"grow-lights:"+placeId,onBack){s,a,lang->
        val d=rememberRoomDraft(); val q=remember{mutableStateOf<FormQuestion?>(null)}
        CompositionLocalProvider(RoomQuestions provides q){
            Snapshot(s,collection.revision,a.refresh,lang,{s.lamps(placeId)}){page->
                if(page==null){Text(stringResource(R.string.rooms_gone));return@Snapshot}
                Heading(stringResource(R.string.r7_lampsheading));page.daylight?.let { DaylightLine(it) }
                if(d.open && s.active.canEdit){
                    Heading(stringResource(if(d.existing)R.string.r7_lampsheetedit else R.string.r7_lampsheetadd))
                    BoxField(d,"name",stringResource(R.string.r7_lampname),60,a)
                    Text(stringResource(R.string.r7_lamplights))
                    val where=d.values["placeId"].orEmpty()
                    RadioRow("—",where.isEmpty(),a){d.set("placeId","")}
                    page.places.live.forEach { p->RadioRow(page.places.nameOf(p.id) ?: p.name,where==p.id,a){d.set("placeId",p.id)} }
                    for(name in listOf("watts","hoursPerDay","notes"))BoxField(d,name,stringResource(lampLabels.getValue(name)),actions=a)
                    FormControls(d,a,lampLabels,save={ans->
                        val id=d.id;val raw=d.raw(s,"growLights");val boxes=d.values
                        val touched=boxes.filter{(k,v)->d.initial.box(k)!=v}.keys
                        a.run(q.value,d::close){s.lampSave(id,placeId,raw,boxes,touched,ans)}
                    },enabled=d.values["name"].orEmpty().isNotBlank(),remove=if(!d.existing)null else ({
                        val raw=requireNotNull(d.raw(s,"growLights"));a.run(done=d::close){s.removeLamp(raw.key.id,raw)}
                    }))
                } else {
                    if(page.rows.isEmpty())Text(stringResource(R.string.r7_lampsnone))
                    page.rows.forEach { lamp->
                        val data=RoomScreenEdits.fields(lamp.raw.data,RoomScreenEdits.lamp)
                        val label=buildList {
                            add(data.box("name"));data.box("watts").takeIf{it.isNotBlank()}?.let{add(stringResource(R.string.r7_lampwatts,it))}
                            data.box("hoursPerDay").takeIf{it.isNotBlank()}?.let {add(stringResource(R.string.r7_lamphours,
                                if(lang.startsWith("da")) it.replace('.',',') else it))}
                            if(lamp.inherited)add(stringResource(R.string.r7_lampfromroom))
                        }.joinToString(" · ")
                        if(s.active.canEdit) TextButton(onClick={d.start(lamp.raw,RoomScreenEdits.lamp.associateWith(data::box))}){Text(label)}
                        else Text(label)
                    }
                    val name=stringResource(R.string.r7_lampdefaultname)
                    if(s.active.canEdit) Button(onClick={d.start(null,mapOf("name" to name,"placeId" to page.here,"watts" to "","hoursPerDay" to "","notes" to ""))}){Text(stringResource(R.string.r7_lampadd))}
                }
            }
        }
    }
}

@Composable private fun DaylightLine(sun:DaylightToday){
    val minutes=floor(sun.length.toDouble(DurationUnit.MINUTES)+.5).toInt()
    val duration=stringResource(R.string.today_daylight_hours,(minutes/60).toString(),(minutes%60).toString().padStart(2,'0'))
    val change=sun.minutesChange
    Text(when{
        sun.midnightSun->stringResource(R.string.today_sun_never_sets)
        sun.polarNight->stringResource(R.string.today_sun_never_rises)
        change==0->stringResource(R.string.today_daylight_same,duration)
        else -> stringResource(if(change<0)R.string.today_daylight_less else R.string.today_daylight_more,
            duration,pluralStringResource(R.plurals.today_daylight_minutes,abs(change),abs(change)))
    })
}
