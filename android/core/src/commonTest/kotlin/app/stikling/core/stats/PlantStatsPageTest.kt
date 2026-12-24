package app.stikling.core.stats

import app.stikling.core.goldenVectors
import app.stikling.core.model.GrowingMedium
import app.stikling.core.sync.wireJson
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

class PlantStatsPageTest {
    private val zone = TimeZone.UTC
    private fun ResultsRow.json() = buildJsonObject {
        put("batches",batches);put("succeeded",succeeded);put("failed",failed);put("growing",growing)
        putJsonArray("days") { days.forEach { add(it) } }
    }
    private fun split(rows:List<SplitRow>) = buildJsonArray {
        rows.forEach { add(buildJsonObject { put("code",it.code);put("row",it.row.json()) }) }
    }
    @Test fun bothPagesMatchTheWebRulesOnTheSameCollection() {
        for (c in wireJson.parseToJsonElement(goldenVectors("plant-stats-page")).jsonObject.getValue("cases").jsonArray) {
            val name=c.jsonObject.getValue("name").jsonPrimitive.content;val input=c.jsonObject.getValue("input").jsonObject
            val exp=c.jsonObject.getValue("expected").jsonObject
            fun rows(key:String) = input.getValue(key).jsonArray.map { it.jsonObject }
            val r=results(rows("props"),emptyList(),rows("logs"),rows("entries"),zone)
            fun match(k:String,v:JsonElement?) = assertEquals(exp[k] ?: JsonNull,v ?: JsonNull,"$name: $k")
            match("overall",r.overall?.json());match("byMedium",split(r.medium));match("byType",split(r.type))
            match("aids",buildJsonArray { r.aids.forEach { add(buildJsonObject { put("code",it.code);put("yes",it.with.json());put("no",it.without.json()) }) } })
            match("drying",JsonArray(r.drying.map { it.row.json() }));match("water",JsonArray(r.water.map { it.row.json() }))
            match("lost",r.loss?.total?.let(::JsonPrimitive));match("reasons",r.loss?.let { l -> buildJsonArray {
                l.reasons.forEach { (r,n)->add(buildJsonObject { put("reason",r?.name);put("units",n) }) }
            } });match("across",JsonArray(r.differences.getValue("Medium").map(::JsonPrimitive)))
            val y=year(2024,LocalDate(2024,1,1),"en",setOf("Died"),rows("plants"),rows("props"),rows("photos"),rows("entries"),zone)
            match("count",JsonPrimitive(y.added))
            match("propagations",buildJsonObject {
                put("started",y.started);put("succeeded",y.succeeded);put("decided",y.decided);put("rooted",y.rooted)
                put("allCuttings",y.cuttingsOnly);put("rootedAllCuttings",y.rootedCuttingsOnly)
            })
            match("photosTaken",JsonPrimitive(y.photos));match("quickest",y.quickest?.subject?.id?.let(::JsonPrimitive))
            match("medium",y.medium?.let { JsonPrimitive(GrowingMedium.entries[it.code].name) })
            match("most",y.most?.subject?.id?.let(::JsonPrimitive));match("grown",y.grown?.days?.let(::JsonPrimitive))
            match("dead",JsonArray(y.lost.map { JsonPrimitive(it.subject.id) }));match("cards",JsonArray(y.cards.map(::JsonPrimitive)))
        }
    }

    @Test fun smallSamplesShowCountsAndAnAverageDayRoundsAwayFromZero() {
        val small=ResultsRow(2,2,2,3,listOf(2,3))
        assertEquals(50,small.percent);assertFalse(small.showBar);assertEquals(3,small.roundedDays)
        assertTrue(small.copy(failed=3).showBar);assertNull(small.copy(succeeded=0,failed=0).percent)
    }

    @Test fun theRequestedYearIsOfferedEvenIfItNeverHadAnyRecords() {
        val y=year(2021,LocalDate(2024,1,1),"en",emptySet(),emptyList(),emptyList(),emptyList(),emptyList(),zone)
        assertEquals(listOf(2024,2021),y.years);assertTrue(y.empty);assertTrue(y.cards.isEmpty())
    }

    @Test fun photosOfLostPlantsCountButAreNotOnAnyPhotoCard() {
        val id="00000000-0000-0000-0000-000000000001"
        val p=buildJsonObject { put("id",id);put("sTatUS", "Died");put("acquiredOn","2020-04");put("statusSince","2024-02-01") }
        val photo=buildJsonObject { put("id",id);put("subjectId",id);put("takenAt","2024-01-03T00:00:00Z") }
        val y=year(2024,LocalDate(2025,1,1),"da",setOf("Died","Død"),listOf(p),emptyList(),listOf(photo),emptyList(),zone)
        assertEquals(listOf("title"),y.cards);assertEquals(1,y.photos);assertEquals(0,y.collageSubjects)
        assertEquals(id,y.lost.single().subject.id)
    }

    @Test fun cardWordsUseCountsForRootedCuttingsAndNeverTurnALossIntoACard() {
        val id="00000000-0000-0000-0000-000000000001"
        val prop=buildJsonObject {
            put("id",id);put("startedOn","2023-12-11");put("rootedOn","2024-01-03")
            put("stage","Rooted");put("medium","Water");put("nickname","Cutting")
        }
        val plant=buildJsonObject { put("id",id);put("acquiredOn","2024");put("origin","Gift") }
        val y=year(2024,LocalDate(2024,2,1),"en",setOf("Died"),listOf(plant),listOf(prop),emptyList(),emptyList(),zone)
        val w=object:StatsWords {
            override fun text(resource:String,vararg args:Any) = resource+args.joinToString()
            override fun plural(resource:String,count:Int,vararg args:Any) = "$resource:$count"
            override fun medium(code:Int) = "Water"
            override fun date(day:LocalDate,pattern:String) = day.toString()
        }
        val cards=y.words(w)
        assertEquals(listOf("title","plants-added","quickest-to-root"),cards.map { it.id })
        assertEquals(listOf("plant_stats_year_figure_added:1","plant_stats_year_figure_cutting:1"),
            cards[0].figures.map { it.caption })
        assertEquals("Cutting",cards.last().title);assertTrue(cards.last().spoken.contains("water"))
        assertTrue(cards[1].line.orEmpty().contains("origin_gift"))
    }
}
