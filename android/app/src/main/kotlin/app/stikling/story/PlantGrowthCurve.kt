package app.stikling.story

import android.content.res.Resources
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.*
import app.stikling.R
import app.stikling.problems.Heading
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.*
import kotlinx.datetime.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.hypot

/** Inline in the plant or propagation profile. A chart point opens its exact local timeline entry. */
@Composable
internal fun PlantGrowthCurve(
    collection: CollectionView, id: String, onHistoryEntry: (String) -> Unit, subject: SubjectType = SubjectType.Plant,
) {
    val r=LocalResources.current
    val lang=stringResource(R.string.today_language)
    StoryHost(collection,id,R.string.plant_story_not_found,null,inline=true,read={s->
        GrowthCurveLoader(s.store,s.owner.space,s.owner.person,s.zone)
            .load(id,subject,s.language.startsWith("da"))
    }) { page, owner, app, _ ->
        val charts=remember(page,r,lang){page.charts(GrowthWords(r,lang))}
        GrowthContent(charts) { id ->
            if(app.sync.state.value.active?.let { it.space==owner.space && it.person==owner.person }==true) onHistoryEntry(id)
        }
    }
}

@Composable
internal fun GrowthContent(data: GrowthCharts, onHistoryEntry:(String)->Unit) {
    if(data.charts.isEmpty()) return
    Column(Modifier.fillMaxWidth(), verticalArrangement=Arrangement.spacedBy(8.dp)) {
        data.title?.let { Heading(it) }
        data.charts.forEach { chart ->
            Panel {
                val ink=MaterialTheme.colorScheme.primary
                val guide=MaterialTheme.colorScheme.outline
                val paper=MaterialTheme.colorScheme.surface
                Text(chart.name+" · "+chart.latest,style=MaterialTheme.typography.titleMedium)
                val action by rememberUpdatedState(onHistoryEntry)
                Canvas(Modifier.fillMaxWidth().height(132.dp)
                    .semantics {contentDescription=chart.description}
                    .pointerInput(chart){detectTapGestures { position ->
                        val width=(size.width-24.dp.toPx()).coerceAtLeast(1f)
                        fun x(at:Double) = 12.dp.toPx()+width*at.toFloat()/300f
                        val candidates=chart.points.map { p ->
                            p.entryId to hypot(position.x-x(p.x),position.y-size.height*p.y.toFloat()/100f)
                        }+chart.markers.mapNotNull { m -> m.entryId?.let {it to hypot(position.x-x(m.x),position.y-size.height*.95f)} }
                        candidates.minByOrNull { it.second }?.takeIf { it.second<=24.dp.toPx() }?.let { action(it.first) }
                    }}) {
                    val inset=12.dp.toPx()
                    fun x(at:Double)=inset+(size.width-2*inset).coerceAtLeast(1f)*at.toFloat()/300f
                    fun y(at:Double)=size.height*at.toFloat()/100f
                    chart.yLabels.forEach { l -> drawLine(guide.copy(alpha=.45f),Offset(x(0.0),y(l.at)),Offset(x(300.0),y(l.at)),1.dp.toPx()) }
                    chart.points.zipWithNext().forEach { (a,b) -> drawLine(ink,Offset(x(a.x),y(a.y)),Offset(x(b.x),y(b.y)),2.dp.toPx()) }
                    chart.points.forEach { p -> val c=Offset(x(p.x),y(p.y)); drawCircle(paper,5.dp.toPx(),c)
                        if(p.latest) drawCircle(ink,5.dp.toPx(),c)
                        else drawCircle(ink,4.dp.toPx(),c,style=Stroke(1.5.dp.toPx()))
                    }
                    chart.markers.forEach { m ->
                        val px=x(m.x); val py=size.height*.96f; val radius=4.dp.toPx()
                        drawPath(Path().apply {moveTo(px,py-radius*2);lineTo(px-radius,py);lineTo(px+radius,py);close()},guide)
                    }
                }
                Text(chart.yLabels.joinToString(" / "){it.label})
                Text(chart.xLabels.joinToString(" – "){it.label})
                // Don't inflate hundreds of buttons inside one item on the plant's scrolling page.
                // There is still a full-size, accessible alternative for each overlapping dot or marker.
                if (chart.points.size + chart.markers.size <= 8) {
                    chart.points.forEach { p -> StoryLink(p.label) { onHistoryEntry(p.entryId) } }
                    chart.markers.forEach { m ->
                        if (m.entryId == null) Text(m.label)
                        else StoryLink(m.label) { onHistoryEntry(requireNotNull(m.entryId)) }
                    }
                } else {
                    var details by remember(chart) { mutableStateOf(false) }
                    StoryLink(stringResource(R.string.st_history_measurements)) { details = true }
                    if (details) AlertDialog(
                        onDismissRequest = { details = false }, title = { Text(chart.name) },
                        text = {
                            LazyColumn(Modifier.heightIn(max = 400.dp)) {
                                items(chart.points.size) { i ->
                                    val point = chart.points[i]
                                    StoryLink(point.label) { details = false; onHistoryEntry(point.entryId) }
                                }
                                items(chart.markers.size) { i ->
                                    val marker = chart.markers[i]
                                    val id = marker.entryId
                                    if (id == null) Text(marker.label)
                                    else StoryLink(marker.label) { details = false; onHistoryEntry(id) }
                                }
                            }
                        },
                        confirmButton = { StoryLink(stringResource(R.string.st_history_close)) { details = false } },
                    )
                }
            }
        }
        data.legend?.let { Muted(it) }
    }
}

private class GrowthWords(val r:Resources,lang:String):GrowthCurveWords {
    val locale:Locale=Locale.forLanguageTag(lang)
    override fun date(day:LocalDate,pattern:String):String=java.time.LocalDate.parse(day.toString())
        .format(DateTimeFormatter.ofPattern(pattern,locale))
    override fun text(resource:String,vararg args:Any):String {
        if(resource=="growth_curve_description")return r.getQuantityString(R.plurals.growth_curve_description,args[1] as Int,*args)
        val id=when(resource){
            "growth_curve_title" -> R.string.growth_curve_title
            "growth_curve_day" -> R.string.growth_curve_day
            "growth_curve_point" -> R.string.growth_curve_point
            "growth_curve_markers_description" -> R.string.growth_curve_markers_description
            "growth_curve_markers_legend" -> R.string.growth_curve_markers_legend
            "growth_curve_fed" -> R.string.growth_curve_fed
            "growth_curve_moved" -> R.string.growth_curve_moved
            "plant_stats_year_grown_day_format" -> R.string.plant_stats_year_grown_day_format
            "measure_height" -> R.string.measure_height
            "measure_width" -> R.string.measure_width
            "measure_leaves" -> R.string.measure_leaves
            "measure_root_length" -> R.string.measure_root_length
            "plant_form_unit_inch" -> R.string.plant_form_unit_inch
            "plant_page_dose" -> R.string.plant_page_dose
            "plants_care_repotted" -> R.string.plants_care_repotted
            "problems_treat_kind_treated" -> R.string.problems_treat_kind_treated
            else -> error("Unknown growth resource: "+resource)
        }
        return r.getString(id,*args)
    }
}
