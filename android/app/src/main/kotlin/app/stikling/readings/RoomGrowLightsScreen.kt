package app.stikling.readings

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.res.stringResource
import app.stikling.problems.Body
import app.stikling.problems.Heading
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.Title
import app.stikling.CollectionView
import app.stikling.R
import app.stikling.core.lights.RoomScreenEdits
import app.stikling.core.sync.guid
import app.stikling.core.today.DaylightToday
import kotlin.math.*
import kotlin.time.DurationUnit
import androidx.compose.ui.res.pluralStringResource

private val lampLabels=linkedMapOf("name" to R.string.r7_lampname,"placeId" to R.string.r7_lamplights,
    "watts" to R.string.r7_lampwattslabel,"hoursPerDay" to R.string.r7_lamphourslabel,"notes" to R.string.r7_lampnote)

@Composable
internal fun RoomGrowLightsScreen(collection:CollectionView,placeId:String,onBack:()->Unit){
    RoomsHost(collection,"grow-lights:"+placeId,onBack,stringResource(R.string.rooms_title)){s,a,lang->
        val d=rememberRoomDraft(s.active.person)
        RoomGuard(s,a,d,"grow-light")
        CloseWhenSaved(a,d)
        Snapshot(s,collection.revision,a.refresh,lang,{s.lamps(placeId)}){page->
            if(page==null)return@Snapshot
            val here=page.here
            val editing=d.open && s.active.canEdit
            // A room removed elsewhere still has its open form, so what was typed isn't gone with it
            if(here==null && !editing){Text(stringResource(R.string.rooms_gone));return@Snapshot}
            val title = stringResource(R.string.r7_lampsheading)
            RoomParent(if (editing) title else page.places.nameOf(here))
            Title(title)
            if (!editing) {
                // Visual orientation only: the title and lamp names already announce the same subject.
                Box(Modifier.clearAndSetSemantics {}) { Muted(stringResource(R.string.r7_lampsintro)) }
            }
            page.daylight?.let { DaylightLine(it) }
            if(editing){
                Heading(stringResource(if(d.existing)R.string.r7_lampsheetedit else R.string.r7_lampsheetadd))
                val where=d.values["placeId"].orEmpty()
                val lit=page.places.find(where)?.id
                val boxProblems=listOf("watts","hoursPerDay").mapNotNull { name ->
                    numberProblem(name,d.values[name].orEmpty())?.let { name to it }
                }.toMap()
                val labels=lampLabels.mapValues { stringResource(it.value) }
                if(here==null) Text(stringResource(R.string.rooms_gone),Modifier.live())
                Panel {
                    BoxField(d,"name",stringResource(R.string.r7_lampname),60,a)
                    Text(stringResource(R.string.r7_lamplights))
                    page.places.live.forEach { p->RadioRow(page.places.nameOf(p.id) ?: p.name,lit==p.id,a){d.set("placeId",p.id)} }
                    if(lit==null) Text(stringResource(R.string.r7_lampneedsplace),Modifier.live())
                    for(name in listOf("watts","hoursPerDay","notes"))BoxField(d,name,labels.getValue(name),actions=a,
                        number=name!="notes",problem=boxProblems[name]?.let { stringResource(it) })
                }
                val removed=stringResource(R.string.shelf_photos_place_removed)
                val opening=d.form
                FormControls(d,a,label={ labels[it] ?: it },shown={ field,value ->
                    if(field=="placeId") page.places.nameOf(guid(value)) ?: removed else boxShown(field,value,lang.startsWith("da"))
                },save={ans->
                    val id=d.id;val raw=d.raw(s,"growLights");val boxes=d.values
                    val touched=boxes.filter{(k,v)->d.initial.box(k)!=v}.keys
                    a.run(asks=true,result={RoomDone(opening)}){s.lampSave(id,raw,boxes,touched,ans)}
                },enabled=d.values["name"].orEmpty().isNotBlank() && lit!=null && boxProblems.isEmpty(),
                    remove=if(!d.existing)null else ({
                        val raw=requireNotNull(d.raw(s,"growLights"))
                        a.run(result={RoomDone(opening)}){s.removeLamp(raw.key.id,raw)}
                    }))
            } else if(here!=null) {
                if(page.rows.isEmpty())Muted(stringResource(R.string.r7_lampsnone))
                page.rows.forEach { lamp->
                    val data=RoomScreenEdits.fields(lamp.raw.data,RoomScreenEdits.lamp)
                    val label=buildList {
                        add(data.box("name"))
                        val danish = lang.startsWith("da")
                        boxShown("watts", data.box("watts"), danish).takeIf { it.isNotBlank() }?.let {
                            add(stringResource(R.string.r7_lampwatts, it))
                        }
                        boxShown("hoursPerDay", data.box("hoursPerDay"), danish).takeIf { it.isNotBlank() }?.let {
                            add(stringResource(R.string.r7_lamphours, it))
                        }
                        if(lamp.inherited)add(stringResource(R.string.r7_lampfromroom))
                    }.joinToString(" · ")
                    Panel {
                        if(s.active.canEdit) RoomTextButton(onClick={
                            // A lamp can still point at a room or spot that was merged into another
                            val at=page.places.find(guid(data.box("placeId")))?.id.orEmpty()
                            d.start(lamp.raw,RoomScreenEdits.lamp.associateWith { boxShown(it,data.box(it),lang.startsWith("da")) }+("placeId" to at))
                        }){Text(label)}
                        else Body(label)
                    }
                }
                val name=stringResource(R.string.r7_lampdefaultname)
                if(s.active.canEdit) PrimaryButton(stringResource(R.string.r7_lampadd), true, {
                    d.start(null,mapOf("name" to name,"placeId" to here,"watts" to "","hoursPerDay" to "","notes" to ""))
                })
            }
        }
    }
}

@Composable private fun DaylightLine(sun:DaylightToday){
    val minutes=floor(sun.length.toDouble(DurationUnit.MINUTES)+.5).toInt()
    val duration=stringResource(R.string.today_daylight_hours,(minutes/60).toString(),(minutes%60).toString().padStart(2,'0'))
    val change=sun.minutesChange
    Muted(when{
        sun.midnightSun->stringResource(R.string.today_sun_never_sets)
        sun.polarNight->stringResource(R.string.today_sun_never_rises)
        change==0->stringResource(R.string.today_daylight_same,duration)
        else -> stringResource(if(change<0)R.string.today_daylight_less else R.string.today_daylight_more,
            duration,pluralStringResource(R.plurals.today_daylight_minutes,abs(change),abs(change)))
    })
}
