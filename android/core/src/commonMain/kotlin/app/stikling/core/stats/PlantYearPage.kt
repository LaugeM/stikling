package app.stikling.core.stats

import app.stikling.core.care.SubjectType
import app.stikling.core.care.TimelineKind
import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.plantform.PlantOriginName
import app.stikling.core.storage.webField
import app.stikling.core.today.*
import kotlinx.datetime.*
import kotlinx.serialization.json.*
import kotlin.time.Instant

/** Localized subject name and botanical fields used by the text cards. Photos are metadata, not media. */
data class YearSubject(val id:String,val name:String,val nickname:String?,val genus:String?,val species:String?,val cultivar:String?,
    val qualifier:NameQualifier?,val note:String?)
data class Quickest(val subject:YearSubject,val days:Int,val medium:Int,val hasPhoto:Boolean)
data class YearMedium(val code:Int,val succeeded:Int,val decided:Int,val average:Double?,val qualifying:Int)
data class PhotoWinner(val subject:YearSubject,val count:Int)
data class Growth(val subject:YearSubject,val days:Int,val first:LocalDate,val last:LocalDate)
data class Loss(val subject:YearSubject,val day:LocalDate,val cause:String?)
data class YearPage(val year:Int,val years:List<Int>,val soFar:Boolean,val added:Int,val origins:List<Pair<Int,Int>>,
    val started:Int,val succeeded:Int,val decided:Int,val rooted:Int,val cuttingsOnly:Boolean,val rootedCuttingsOnly:Boolean,
    val photos:Int,val quickest:Quickest?,val medium:YearMedium?,val most:PhotoWinner?,val grown:Growth?,
    val collageSubjects:Int,val lost:List<Loss>,val media:YearDeckMedia = YearDeckMedia()) {
    val empty get() = added == 0 && started == 0 && photos == 0
    val cards:List<String> get() = if (empty) emptyList() else buildList {
        add("title"); if (added>0) add("plants-added"); if (started>0) add("propagations")
        if (quickest!=null) add("quickest-to-root"); if (medium!=null) add("medium")
        if (most!=null) add("most-photographed"); if (grown!=null) add("grown")
        if (collageSubjects>=4) add("collage")
    }
}

private data class Pic(val id:String,val type:Int,val subject:String?,val at:Instant,val frame:YearPhoto)
private fun JsonObject.subject(id:String,name:String) = YearSubject(id,name,text("nickname"),text("genus"),text("species"),
    text("cultivar"),optionalEnum("nameQualifier"),text("nameNote"))

internal fun year(year:Int,today:LocalDate,lang:String,diedLabels:Set<String>,plants:List<JsonObject>,prop:List<JsonObject>,
    photos:List<JsonObject>,timeline:List<JsonObject>,zone:TimeZone):YearPage {
    val allPlants = plants.filter { !it.gone(zone) && it.bool("livesElsewhere") != true }.associateBy { it.id() }
    val rawBatches = prop.filterNot { it.gone(zone) }.associateBy { it.id() }
    val batches = rawBatches.values.map { it.readBatch(lang) }
    val names = allPlants.mapValues { (id,r) -> r.subject(id,Plant(id,nickname=r.text("nickname"),genus=r.text("genus"),
        species=r.text("species"),cultivar=r.text("cultivar"),nameQualifier=r.optionalEnum("nameQualifier"),nameNote=r.text("nameNote")).displayName(lang)) }
    val dates = allPlants.mapValues { (_,p) -> p.text("acquiredOn")?.let { LooseDate(it).start.year } ?: p.at("createdAt",zone).day(zone).year }
    val added = allPlants.values.filter { dates[it.id()] == year }
    val origins = added.groupingBy { enumCode<PlantOriginName>(it.webField("origin"),0) }.eachCount().toList()
        .sortedWith(compareByDescending<Pair<Int,Int>> { it.second }.thenBy { it.first })
    val allPhotos = photos.filter { !it.gone(zone) && it.bool("isReference") != true && it.idAt("receivedHistoryId") == null }
        .map { p -> Pic(p.id(),enumCode<SubjectType>(p.webField("subjectType"),0),p.idAt("subjectId"),p.at("takenAt",zone),
            yearPhoto(p)) }
        .filter { it.type == 0 || it.type == 1 }
    val counted = allPhotos.filter { if (it.type==0) it.subject in allPlants else it.subject in rawBatches }
    val inYear = counted.filter { it.at.day(zone).year == year }
    val started = batches.filter { it.start.year == year }; val rooted = batches.filter { it.root?.year == year }
    val quickBatch = rooted.minWithOrNull(compareBy<Batch> { it.days }.thenBy { it.root }.thenBy { it.name.sortName(lang) }.thenBy { it.id })
    val dead = allPlants.filterValues { enumCode<PlantStatus>(it.webField("status"),0) == PlantStatus.Died.ordinal }
    val photoCards = counted.filter { it.type == 1 || it.subject !in dead }
    val newest = compareByDescending<Pic> { it.at }.thenBy { it.id }
    val quickPic = quickBatch?.let { b ->
        val cover = rawBatches.getValue(b.id).idAt("coverPhotoId")
        photoCards.firstOrNull { it.id == cover } ?: photoCards.filter { it.type == 1 && it.subject == b.id }.minWithOrNull(newest)
    }
    val quick = quickBatch?.let { b ->
        Quickest(rawBatches.getValue(b.id).subject(b.id,b.name),b.days!!,b.medium,quickPic != null)
    }
    val candidates = started.groupBy { it.medium }.split().filter { it.row.decided>=3 }
    val best = candidates.sortedWith(compareByDescending<SplitRow> { it.row.rate }.thenByDescending { it.row.decided }
        .thenBy { it.row.days.isEmpty() }.thenBy { it.row.days.takeIf { d->d.isNotEmpty() }?.average() }.thenBy { it.code }).firstOrNull()
    val medium = best?.let { YearMedium(it.code,it.row.succeeded,it.row.decided,it.row.days.takeIf { d->d.isNotEmpty() }?.average(),candidates.size) }
    val grouped = inYear.filter { it.type==1 || it.subject !in dead }.groupBy { it.type to it.subject!! }
    val plantPics = grouped.filterKeys { it.first==0 }.map { (subject, pics) ->
        names.getValue(subject.second) to pics.sortedWith(compareByDescending<Pic> { it.at }.thenBy { it.id })
    }
    val most = plantPics.filter { it.second.size >= 3 }.sortedWith(compareByDescending<Pair<YearSubject,List<Pic>>> { it.second.size }
        .thenByDescending { it.second.first().at }.thenBy { it.first.name.sortName(lang) }.thenBy { it.first.id }).firstOrNull()
    val growth = plantPics.map { (s,pics) ->
        val first=pics.minWith(compareBy<Pic> { it.at }.thenBy { it.id }).at.day(zone);val last=pics.first().at.day(zone)
        Growth(s,first.daysUntil(last),first,last) to pics.size
    }.filter { it.first.days>=90 }.sortedWith(compareByDescending<Pair<Growth,Int>> { it.first.days }.thenByDescending { it.second }
        .thenBy { it.first.subject.name.sortName(lang) }.thenBy { it.first.subject.id }).firstOrNull()?.first
    val mostPic = most?.let { (subject, pics) ->
        pics.firstOrNull { it.id == allPlants.getValue(subject.id).idAt("coverPhotoId") } ?: pics.first()
    }
    val growthPics = growth?.let { g -> plantPics.first { it.first.id == g.subject.id }.second }
    val collage = grouped.entries.sortedWith(compareByDescending<Map.Entry<Pair<Int,String>,List<Pic>>> { it.value.size }
        .thenByDescending { it.value.minWith(newest).at }.thenBy { it.key.second })
        .map { it.value.minWith(newest).frame }
    val media = YearDeckMedia(mostPic?.frame ?: collage.firstOrNull(), quickPic?.frame, mostPic?.frame,
        growthPics?.minWithOrNull(compareBy<Pic> { it.at }.thenBy { it.id })?.frame, growthPics?.firstOrNull()?.frame, collage)
    val deaths = timeline.filterNot { it.gone(zone) }.map { it.event(zone) }
        .filter { it.subjectType==0 && it.kind==TimelineKind.Change.ordinal && it.known !in listOf(TimelineEvent.Measured,TimelineEvent.LookedOver)
            && it.text?.lineSequence()?.any { line -> diedLabels.any { label -> line.startsWith("Status: $label") } }==true }
        .groupBy { it.subject }.mapValues { (_,g)->g.maxOf { it.at }.day(zone) }
    val lost = dead.map { (id, p) ->
        val day = p.date("statusSince") ?: deaths[id] ?: minOf(p.at("updatedAt", zone).day(zone), today)
        Loss(names.getValue(id), day, p.text("causeOfDeath"))
    }.filter { it.day.year==year }.sortedWith(compareBy<Loss> { it.day }.thenBy { it.subject.name.sortName(lang) }.thenBy { it.subject.id })
    val years = (dates.values + batches.map { it.start.year } + counted.map { it.at.day(zone).year } + today.year + year).distinct().sortedDescending()
    val row = started.row()
    return YearPage(year,years,year==today.year,added.size,origins,started.size,row.succeeded,row.decided,rooted.size,
        started.all { it.type==0 },rooted.isNotEmpty() && rooted.all { it.type==0 },inYear.size,quick,medium,
        most?.let { PhotoWinner(it.first,it.second.size) },growth,grouped.size,lost,media)
}
