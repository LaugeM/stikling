package app.stikling.core.plants

import app.stikling.core.care.SubjectType
import app.stikling.core.care.TimelineKind
import app.stikling.core.model.*
import app.stikling.core.storage.webField
import app.stikling.core.sync.guid
import app.stikling.core.timeline.HistoryText
import app.stikling.core.today.Places
import app.stikling.core.today.day
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.serialization.json.*

enum class SpotEnding { StillThere, MovedOn, Died, GivenAway, Sold }
enum class SpotPeriod { Day, FromTo, AtLeastFromTo, Since, SinceAtLeast, From, FromAtLeast, Until, NoDates }
enum class SpotDurationUnit { Day, Week, Month, Year }
data class SpotDuration(val count: Int,val unit: SpotDurationUnit)

internal fun spotDuration(days: Int): SpotDuration = when {
    days < 14 -> SpotDuration(maxOf(0,days),SpotDurationUnit.Day)
    days < 60 -> SpotDuration(days/7,SpotDurationUnit.Week)
    days < 730 -> SpotDuration(days/30,SpotDurationUnit.Month)
    else -> SpotDuration(days/365,SpotDurationUnit.Year)
}
data class PlantSpotStay(val from: LocalDate?,val fromLogged: Boolean,val to: LocalDate?,val ending: SpotEnding,
                         val spots: List<String>) {
    fun period() = when {
        from != null && from == to -> SpotPeriod.Day
        from != null && to != null -> if (fromLogged) SpotPeriod.FromTo else SpotPeriod.AtLeastFromTo
        from != null && ending == SpotEnding.StillThere -> if (fromLogged) SpotPeriod.Since else SpotPeriod.SinceAtLeast
        from != null -> if (fromLogged) SpotPeriod.From else SpotPeriod.FromAtLeast
        to != null -> SpotPeriod.Until
        else -> SpotPeriod.NoDates
    }
    fun duration(today: LocalDate): SpotDuration? = durationDays(today)?.let(::spotDuration)
    fun durationDays(today: LocalDate): Int? {
        val end = if (ending==SpotEnding.StillThere) today else to
        return if (end != null && from != null) from.daysUntil(end).takeIf { it>0 } else null
    }
}
data class PlantSpotRow(val plantId: String,val name: String,val stays: List<PlantSpotStay>)
data class PlantSpotHistory(val placeId: String,val name: String,val plants: List<PlantSpotRow>)

private data class Draft(val openName: String? = null,var closeName: String? = null,var placeId: String? = null,
                         val from: LocalDate? = null,val logged: Boolean = false,var to: LocalDate? = null,
                         var open: Boolean = true,var ending: SpotEnding = SpotEnding.MovedOn,val follows: Boolean = false)

// The shared Today directory's name map unfolds Unicode with lowercase(), and its
// whitespace cleaning is Kotlin's. For historical names, preserve original spellings
// until the OrdinalIgnoreCase lookup, and clean each slash-separated part like RoomName.
private fun historyPlaceName(raw: String?): String? = raw?.split('/')?.map(DotNetText::trim)
    ?.filter { it.isNotEmpty() }?.joinToString(" / ")?.ifEmpty { null }

private fun Places.historyNameOf(id: String?): String? = find(id)?.let { place ->
    if (place.roomId == null) place.name
    else historyPlaceName("${find(place.roomId)?.name.orEmpty()}/${place.name}")
}

private fun sameHistoryPlace(a: String?,b: String?) =
    historyPlaceName(a)?.let(DotNetText::ignoreCaseKey) == historyPlaceName(b)?.let(DotNetText::ignoreCaseKey)

private class PlaceNames(val places: Places,records: List<Place>) {
    // Match Core Places.NamesEverUsed: present names first, then former names, oldest first;
    // a merged room or spot keeps its old name but leads to the surviving place.
    private val known = buildMap {
        fun remember(name: String?,id: String) {
            val folded = name?.let(DotNetText::ignoreCaseKey) ?: return
            if (folded !in this) put(folded,id)
        }
        val byId = records.associateBy { it.id }
        val ordered = byId.values.filter { places.find(it.id)!=null }.sortedWith(compareBy({ it.createdAt },{ it.id }))
        for (place in ordered.filter { places.find(it.id)==it }) remember(places.historyNameOf(place.id),place.id)
        for (place in ordered) {
            val current = places.find(place.id) ?: continue
            val oldName = if (place.roomId == null) historyPlaceName(place.name)
                else historyPlaceName("${byId[place.roomId]?.name.orEmpty()}/${place.name}")
            remember(oldName,current.id)
        }
    }
    private val learned = mutableMapOf<String,String>()
    private fun direct(s: String) = DotNetText.ignoreCaseKey(s).let { known[it] ?: learned[it] }
    fun resolve(s: String?): String? {
        val clean=historyPlaceName(s) ?: return null
        direct(clean)?.let { return it }
        if ('/' !in clean) return null
        val room=direct(DotNetText.trim(clean.substringBefore('/'))) ?: return null
        val spot=DotNetText.trim(clean.substringAfter('/'))
        return places.spotsIn(room).firstOrNull { sameHistoryPlace(it.name,spot) }?.id ?: room
    }
    fun learn(cases: List<Pair<JsonObject,List<Draft>>>) {
        val hints=cases.flatMap { (p,stays) -> stays.map { Triple(it.openName,it.closeName,
            if (it.open) places.find(p.storyId("placeId"))?.id else null) } }
        do {
            var changed=false
            for ((a,b,here) in hints) {
                val x=resolve(a); val y=resolve(b) ?: here
                val teach=if (x == null && y != null) historyPlaceName(a)?.let { it to y }
                    else if (y == null && x != null) historyPlaceName(b)?.let { it to x } else null
                if (teach != null) {
                    learned[DotNetText.ignoreCaseKey(teach.first)]=teach.second
                    changed=true
                }
            }
        } while (changed)
        val ambiguous = hints.mapNotNull { (a,b,here) ->
            val n=historyPlaceName(a)?.let(DotNetText::ignoreCaseKey) ?: return@mapNotNull null
            val earlier=learned[n] ?: return@mapNotNull null
            n.takeIf { (resolve(b) ?: here)?.let { other -> other != earlier } == true }
        }
        ambiguous.forEach(learned::remove)
    }
    fun best(from: String,to: String): Pair<String,String> {
        val whole=from+" to "+to
        var hint: Pair<String,String>?=null
        var pos=whole.indexOf(" to ")
        while (pos >= 0) {
            val a=whole.substring(0,pos); val b=whole.substring(pos+4)
            val one=resolve(a)!=null; val two=resolve(b)!=null
            if (one && two) return a to b
            if ((one || two) && hint==null) hint=a to b
            pos=whole.indexOf(" to ",pos+1)
        }
        return hint ?: (from to to)
    }
}

private fun JsonObject.lineField(name: String): JsonElement? = entries.lastOrNull {
    DotNetText.ignoreCaseKey(it.key) == DotNetText.ignoreCaseKey(name) }?.value
private fun move(line: JsonObject): Pair<String?,String?>? {
    val args=(line.lineField("args") as? JsonArray).orEmpty().map { (it as? JsonObject)?.lineField("text")?.jsonPrimitive?.contentOrNull }
    return when(line.lineField("key")?.jsonPrimitive?.contentOrNull) {
        "MovedFromTo" -> if (args.size==2 && args.all { it!=null }) args[0] to args[1] else null
        "MovedTo","PlacedIn" -> args.singleOrNull()?.let { null to it }
        "RemovedFrom" -> args.singleOrNull()?.let { it to null }
        "RemovedFromRoom" -> null to null
        else -> null
    }
}

// StoredJson reads a null slot as a blank HistoryLine: no move and no status change.
// A present list still takes precedence over legacy text, even when every line is blank.
private fun JsonObject.structuredSpotLines(): Sequence<JsonObject>? {
    val stored = webField("lines")?.takeUnless { it == JsonNull } ?: return null
    return stored.jsonArray.asSequence().filterNot { it == JsonNull }.map { it.jsonObject }
}

private fun JsonObject.moves(names: PlaceNames): List<Pair<String?,String?>> {
    structuredSpotLines()?.let { return it.mapNotNull(::move).toList() }
    return storyString("text").orEmpty().lines().mapNotNull { text ->
        if (!text.startsWith("Moved ") && !text.startsWith("Placed in ") && !text.startsWith("Removed from ")) return@mapNotNull null
        val parsed=HistoryText.parse(text).firstOrNull() ?: return@mapNotNull null
        val m=move(parsed) ?: return@mapNotNull null
        if (m.first != null && m.second != null) names.best(m.first!!,m.second!!) else m
    }
}
private fun JsonObject.statusLine(): Boolean =
    structuredSpotLines()?.any { it.lineField("key")?.jsonPrimitive?.contentOrNull == "StatusChanged" }
        ?: storyString("text").orEmpty().lines().any { it.startsWith("Status: ") }

internal fun PlantHistorySnapshot.spot(id: String): PlantSpotHistory? {
    val reader=RecordReader(zone)
    val records=kinds["places"].orEmpty().mapNotNull { reader.decode<Place>(it, keepMerges=true) }
    val map=Places(records)
    val target=map.find(guid(id)) ?: return null
    val lookup=PlaceNames(map,records)
    val events=live("timeline").filter { it.storyEnum<SubjectType>("subjectType","Plant")=="Plant" &&
        it.storyEnum<TimelineKind>("kind","Created")=="Change" }.sortedWith(compareBy<JsonObject> {
        it.storyTime("occurredAt",zone) }.thenBy { it.storyTime("createdAt",zone) }.thenBy { it.storyId }).groupBy { it.storyId("subjectId") }
    val drafts=plants.filterNot { it.storyBool("livesElsewhere") }.sortedBy { it.storyId }.map { p ->
        val stays=mutableListOf<Draft>()
        var current: Draft?=null
        for (e in events[p.storyId].orEmpty()) {
            val day=e.storyTime("occurredAt",zone).day(zone)
            for ((from,to) in e.moves(lookup)) {
                if (from!=null && current==null) {
                    current=Draft(openName=from,from=if (stays.isEmpty()) minOf(day,p.storyTime("createdAt",zone).day(zone)) else null)
                    stays.add(current)
                }
                current?.apply { closeName=from; this.to=day; open=false }
                current=null
                if (to!=null) {
                    current=Draft(openName=to,from=day,logged=true,follows=from!=null)
                    stays.add(current)
                }
            }
        }
        p to stays
    }
    lookup.learn(drafts)
    val rows=drafts.mapNotNull { (p,stays) ->
        for (s in stays) s.placeId=lookup.resolve(s.openName) ?: lookup.resolve(s.closeName)
        val here=map.find(p.storyId("placeId"))?.id
        val last=stays.lastOrNull()
        if (last!=null && last.open) {
            if (here!=null && (last.placeId==null || last.placeId==here ||
                    sameHistoryPlace(last.openName,map.historyNameOf(here)))) {
                last.placeId=here; last.ending=SpotEnding.StillThere
            } else {
                last.open=false
                if (here!=null) stays+=Draft(placeId=here,ending=SpotEnding.StillThere)
            }
        } else if (here!=null) stays+=Draft(placeId=here,from=if (stays.isEmpty()) p.storyTime("createdAt",zone).day(zone) else null,
            ending=SpotEnding.StillThere)
        val end=when(p.storyEnum<PlantStatus>("status","Active")) {
            "Died" -> SpotEnding.Died; "Sold" -> SpotEnding.Sold; "GivenAway" -> SpotEnding.GivenAway; else -> null
        }
        if (end!=null) {
            val day=p.storyDay("statusSince") ?: events[p.storyId].orEmpty().lastOrNull { it.statusLine() }?.storyTime("occurredAt",zone)?.day(zone)
            if (day!=null) stays.removeAll { it.logged && it.from!=null && it.from>day }
            stays.lastOrNull()?.let { s -> if (day==null || s.to?.let { it<day }!=true) { s.ending=end;s.to=day ?: s.to } }
        }
        val shown=mutableListOf<PlantSpotStay>()
        var follows=false
        for (s in stays) {
            if (!map.isIn(s.placeId,target.id)) { follows=false; continue }
            val spot=map.find(s.placeId)?.takeIf { it.roomId!=null && it.id!=target.id }?.name
            val spots=listOfNotNull(spot)
            if (follows && s.follows) {
                val previous=shown.last()
                shown[shown.lastIndex]=previous.copy(to=s.to,ending=s.ending,spots=(previous.spots+spots).distinctBy(DotNetText::ignoreCaseKey))
            } else shown+=PlantSpotStay(s.from,s.logged,s.to,s.ending,spots)
            follows=true
        }
        if (shown.isEmpty()) null else PlantSpotRow(p.storyId,name(p),shown.asReversed())
    }.sortedWith(compareByDescending<PlantSpotRow> { it.stays.first().ending==SpotEnding.StillThere }
        .thenByDescending { it.stays.first().to ?: it.stays.first().from ?: MIN_DAY }
        .thenBy(names) { it.name }.thenBy { it.plantId })
    return PlantSpotHistory(target.id,map.historyNameOf(target.id) ?: target.name,rows)
}
