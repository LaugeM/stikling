package app.stikling.core.stats

import kotlinx.datetime.LocalDate
import kotlin.math.roundToInt

/** Resource lookup is supplied by the UI. No image, share sheet, file or platform dependency is involved. */
interface StatsWords {
    fun text(resource:String,vararg args:Any):String
    fun plural(resource:String,count:Int,vararg args:Any):String
    fun medium(code:Int):String
    fun date(day:LocalDate,pattern:String):String
}
data class YearFigure(val value:Int,val caption:String) {
    val label: String get() = "$value $caption"
}
data class YearCardWords(val id:String,val title:String,val line:String?,val figures:List<YearFigure>,
    val spoken:String,val heading:String?=null,val subject:YearSubject?=null,
    val before:String?=null,val after:String?=null)

fun YearPage.titleWords(w: StatsWords): YearCardWords {
    val title = w.text("plant_stats_year_title", year)
    fun figure(id: String, n: Int) = YearFigure(n, w.plural("plant_stats_year_figure_" + id, n))
    val figures = buildList {
        if (added > 0) add(figure("added", added))
        if (rooted > 0) add(figure(if (rootedCuttingsOnly) "cutting" else "propagation", rooted))
        if (photos > 0) add(figure("photo", photos))
    }
    return YearCardWords("title", title, null, figures, title + "." + if (figures.isEmpty()) "" else
        " " + figures.joinToString(", ") { "${it.value} ${it.caption}" } + ".")
}

/** The visible words and their accessible reading, in web card order. Lost plants never appear as a card. */
fun YearPage.words(w:StatsWords):List<YearCardWords> {
    if (empty) return emptyList()
    fun t(id:String,vararg args:Any) = w.text("plant_stats_year_"+id,*args)
    fun q(id:String,n:Int,vararg args:Any) = w.plural("plant_stats_year_"+id,n,*args)
    fun fig(id:String,n:Int) = YearFigure(n,q("figure_"+id,n))
    fun days(n:Int) = w.plural("plant_page_days",n,n)
    fun medium(code:Int) = w.medium(code).let { if (it.any(Char::isLowerCase)) it.lowercase() else it }
    return buildList {
        add(titleWords(w))
        if (added>0) {
            val h=t("kicker_added",year)
            val lines=origins.map { (code,n)->when(code) {
                0->t("origin_bought",n);1->t("origin_propagated",n);2->t("origin_seed",n)
                3->q("origin_gift",n,n);4->q("origin_swap",n,n);else->t("origin_other",n)
            } }
            add(YearCardWords("plants-added",h,lines.joinToString(" · "),listOf(fig("added",added)),
                "$h: $added. ${lines.joinToString(", ")}.",h))
        }
        if (started>0) {
            val h=t(if (cuttingsOnly) "kicker_cuttings" else "kicker_propagations",year)
            val f=if (decided>0) YearFigure(succeeded,t("made_it",decided)) else YearFigure(started,t("started"))
            add(YearCardWords("propagations",h,t("started_rooted",started,rooted),listOf(f),t("propagations_alt",h,f.value,f.caption,started,rooted),h))
        }
        quickest?.let { b ->
            val h=t("quickest");val m=medium(b.medium);val n=b.subject.name
            add(if (b.hasPhoto) YearCardWords("quickest-to-root",n,t("quickest_line",days(b.days),m),emptyList(),
                t("quickest_alt_photo",h,n,days(b.days),m),h,b.subject)
            else YearCardWords("quickest-to-root",n,t("quickest_line_number",n,m),listOf(fig("day",b.days)),
                t("quickest_alt_number",h,n,days(b.days),m),h,b.subject))
        }
        this@words.medium?.let { b ->
            val compared=b.qualifying>1
            val h=t(if (compared) "kicker_best_medium" else "kicker_my_medium",year)
            val figure=YearFigure(b.succeeded,t("medium_made_it",b.decided,medium(b.code)))
            val line=listOfNotNull(if (compared) t("medium_best",b.qualifying) else null,b.average?.let { t("medium_average",days(it.roundToInt())) })
                .joinToString(" ").ifEmpty { null }
            add(YearCardWords("medium",h,line,listOf(figure),"$h: ${figure.value} ${figure.caption}."+(line?.let { " $it" } ?: ""),h))
        }
        most?.let { b ->
            val h=t("most_photographed");val line=q("most_line",b.count,b.count,year)
            add(YearCardWords("most-photographed",b.subject.name,line,emptyList(),t("most_alt",h,b.subject.name,line),h,b.subject))
        }
        grown?.let { b ->
            val h=if (soFar) t("grown_so_far") else t("grown_in",year)
            val line=t("grown_line",b.days);val fmt=t("grown_day_format");val a=w.date(b.first,fmt);val z=w.date(b.last,fmt)
            add(YearCardWords("grown",b.subject.name,line,emptyList(),t("grown_alt",h,b.subject.name,a,z,line),h,b.subject,a,z))
        }
        if (collageSubjects>=4) {
            val line=q("collage_line",photos,photos)
            add(YearCardWords("collage",t("collage_title",year),line,emptyList(),t("collage_alt",year,line),t("collage_kicker",year)))
        }
    }
}
