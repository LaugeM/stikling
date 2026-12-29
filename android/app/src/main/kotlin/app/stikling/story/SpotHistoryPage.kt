package app.stikling.story

import android.content.res.Resources
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.dp
import app.stikling.*
import app.stikling.R
import app.stikling.problems.BackButton
import app.stikling.problems.Heading
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.Title
import app.stikling.core.plants.*
import kotlin.time.Clock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn

/** Navigate here from an individual room or spot. Back returns to that place. */
@Composable
internal fun SpotHistoryPage(collection: CollectionView, placeId: String, onBack: ()->Unit, onPlant: (String)->Unit) {
    StoryHost(collection,placeId,R.string.st_history_spot_history_gone,onBack,read={s->
        PlantHistoryPages(s.store,s.owner.space,s.zone).spot(placeId,s.language)
    }) { spot,owner,app,dates ->
        SpotHistoryContent(spot,Clock.System.todayIn(TimeZone.currentSystemDefault()),dates,onBack){ id ->
            if(app.sync.state.value.active?.let {it.space==owner.space && it.person==owner.person}==true) onPlant(id)
        }
    }
}

@Composable
internal fun SpotHistoryContent(spot: PlantSpotHistory,today:LocalDate, dates:StoryDates,onBack:()->Unit,onPlant:(String)->Unit) {
    val r=LocalResources.current
    StoryList {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BackButton(spot.name, onBack)
                Title(stringResource(R.string.plant_story_spot_history_title,spot.name))
                Muted(stringResource(R.string.plant_story_spot_history_hint))
            }
        }
        if (spot.plants.isEmpty()) {
            item {
                Panel {
                    Heading(stringResource(R.string.plant_story_spot_history_empty))
                    Muted(stringResource(R.string.plant_story_spot_history_empty_hint))
                }
            }
        }
        items(spot.plants.size,key={spot.plants[it].plantId}){i->
            val row=spot.plants[i]
            Panel {
                StoryLink(row.name){onPlant(row.plantId)}
                row.stays.forEach { stay ->
                    Text(r.getString(when(stay.ending) {
                        SpotEnding.StillThere -> R.string.plant_story_spot_history_still_here
                        SpotEnding.MovedOn -> R.string.plant_story_spot_history_moved_on
                        SpotEnding.Died -> R.string.plant_story_spot_history_died_here
                        SpotEnding.GivenAway -> R.string.plant_story_spot_history_given_away
                        SpotEnding.Sold -> R.string.plant_story_spot_history_sold
                    }),style=MaterialTheme.typography.titleSmall)
                    Muted(stayText(stay,today,r,dates))
                }
            }
        }
    }
}

internal fun stayText(stay:PlantSpotStay,today:LocalDate,r:Resources,dates:StoryDates):String {
    val a=stay.from?.let {dates.day(it)}; val b=stay.to?.let {dates.day(it)}
    val period=when(stay.period()){
        SpotPeriod.Day->requireNotNull(a)
        SpotPeriod.FromTo->r.getString(R.string.st_history_spot_history_from_to,a,b)
        SpotPeriod.AtLeastFromTo->r.getString(R.string.plant_story_spot_history_at_least_from_to,a,b)
        SpotPeriod.Since->r.getString(R.string.st_history_spot_history_since,a)
        SpotPeriod.SinceAtLeast->r.getString(R.string.plant_story_spot_history_since_at_least,a)
        SpotPeriod.From->r.getString(R.string.st_history_spot_history_from,a)
        SpotPeriod.FromAtLeast->r.getString(R.string.plant_story_spot_history_from_at_least,a)
        SpotPeriod.Until->r.getString(R.string.plant_story_spot_history_until,b)
        SpotPeriod.NoDates->r.getString(R.string.plant_story_spot_history_no_dates)
    }
    val duration=stay.duration(today)?.let { d->
        val unit=when(d.unit){
            SpotDurationUnit.Day->R.plurals.st_history_duration_day
            SpotDurationUnit.Week->R.plurals.st_history_duration_week
            SpotDurationUnit.Month->R.plurals.st_history_duration_month
            SpotDurationUnit.Year->R.plurals.st_history_duration_year
        }
        val text=r.getQuantityString(unit,d.count,d.count)
        if(stay.fromLogged) text else r.getString(R.string.plant_story_spot_history_at_least,text)
    }
    return (listOfNotNull(period,duration)+stay.spots).joinToString(" · ")
}
