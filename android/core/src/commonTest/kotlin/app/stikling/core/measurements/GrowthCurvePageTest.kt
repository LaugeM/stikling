package app.stikling.core.measurements

import app.stikling.core.respelledRows
import app.stikling.core.care.SubjectType
import app.stikling.core.goldenVectors
import app.stikling.core.settings.DateStyle
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

open class GrowthCurvePageTest {
    protected open fun spell(rows: JsonObject) = rows

    private val zone = UtcOffset(hours = 2).asTimeZone()
    private fun cases() = Json.parseToJsonElement(goldenVectors("growth-curve-page")).jsonObject.getValue("cases").jsonArray
    private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content
    private fun JsonObject.optional(k: String) = get(k)?.jsonPrimitive?.contentOrNull
    private fun JsonObject.arr(k: String) = getValue(k).jsonArray.map { it.jsonObject }
    private fun profile(id: String, previous: String?, deleted: Boolean = false) = buildJsonObject {
        put("id",id); put("startedOn","2026-02-02"); put("createdAt","2026-01-31T12:00:00Z")
        previous?.let { put("FROMPROPAGATIONID",it.uppercase()) }
        if (deleted) put("DELETEDAT","2026-02-04T15:00:00Z")
    }

    private fun loader(fixture: TodayStore, rows: Map<String,JsonObject>): GrowthCurveLoader {
        val store = object : RecordStore by fixture {
            override suspend fun find(key: RecordKey): RawRecord? {
                assertEquals(fixture.space,key.space)
                return rows[key.id]?.let { RawRecord.read(key.space,key.kind,it.toString()) }
            }
        }
        return GrowthCurveLoader(store,fixture.space,fixture.person,zone)
    }

    @Test
    fun aProfileReadsItsMeasurementsAndLinkedEventsOnceAndOnlyFromItsOwnSpace() = runTest {
        val world = cases().first().jsonObject
        val input = world.getValue("input").jsonObject
        val plant = input.s("plant"); val batch = input.s("batch"); val other = input.s("other")
        val views = world.arr("expected")
        assertEquals(8,views.size)
        for (want in views) {
            val da = want.s("language") == "da-DK"
            val target = want.s("subject"); val cutting = target == batch
            val previous = want.optional("previous")
            val fixture = TodayStore(spell(input))
            val actual = assertNotNull(loader(fixture, mapOf(plant to profile(plant,previous), batch to profile(batch,null),
                other to profile(other,null))).load(target.uppercase(),if(cutting) SubjectType.Propagation else SubjectType.Plant, da))
            val words = Words(da)
            val curves = want.arr("curves")
            assertEquals(curves.size,actual.series.size, want.toString())
            curves.zip(actual.series).forEach { (c,s) ->
                assertEquals(c.optional("kind"),s.kind?.name); assertEquals(c.optional("ownKindId"),s.ownKindId)
                assertEquals(c.s("name"),s.name(words)); assertEquals(c.s("isLength").toBoolean(),s.isLength)
                val points = c.arr("points").map { GrowthPoint(LocalDate.parse(it.s("day")),storedDecimal(it["value"])!!,it.s("entryId")) }
                assertEquals(points,s.points)
            }
            assertEquals(want.arr("events").map { GrowthEvent(LocalDate.parse(it.s("day")),GrowthEventKind.valueOf(it.s("kind")),it.optional("entryId")) },actual.events)
            assertEquals(if(cutting) LocalDate(2026,2,2) else null,actual.startDay)
            assertEquals(setOf("timeline","measurements","ownMeasureKinds","settings") + if(cutting) emptySet() else setOf("careLogs","pestTreatments"),fixture.reads)
        }
    }

    @Test
    fun deletedOrMissingProfilesHaveNoPageAndDeletedParentsDoNotSupplyPoints() = runTest {
        val input = cases().first().jsonObject.getValue("input").jsonObject
        val plant = input.s("plant"); val batch = input.s("batch")
        for (profiles in listOf(emptyMap(),mapOf(plant to profile(plant,null,true)))) {
            val fixture = TodayStore(input)
            assertNull(loader(fixture,profiles).load(plant,SubjectType.Plant,false))
            assertTrue(fixture.reads.isEmpty())
        }
        val test = TodayStore(input)
        val data = loader(test,mapOf(plant to profile(plant,batch),batch to profile(batch,null,true)))
            .load(plant,SubjectType.Plant,false)!!
        assertEquals(4,data.series.single { it.kind == MeasureKind.Height }.points.size)
    }

    @Test
    fun theDisplayedNumberKeepsTheTwoDifferentRoundingsOfInchesAndTheChosenDecimalSign() {
        val displays = cases().drop(1)
        assertEquals(44,displays.size)
        for (case in displays.map { it.jsonObject }) {
            val a = case.getValue("input").jsonObject
            val length = a.s("length").toBoolean(); val inches = a.s("inches").toBoolean()
            val da = a.s("language") == "da-DK"
            val shown = growthNumber(a.s("value"),length,inches,da) + when {
                !length -> ""
                !inches -> " cm"
                da -> " tommer"
                else -> " in"
            }
            assertEquals(case.s("expected"),shown,case.s("name"))
        }
    }

    private fun reviewCases() = Json.parseToJsonElement(goldenVectors("growth-curve-review"))
        .jsonObject.arr("cases")

    @Test
    fun pointsLinkToTheLastSpellingOfTheHistoryIdRatherThanItsStorageId() = runTest {
        val case = reviewCases().first()
        val input = case.getValue("input").jsonObject
        val plant = input.s("plant")
        val page = assertNotNull(loader(TodayStore(input), mapOf(plant to profile(plant, null)))
            .load(plant, SubjectType.Plant, false))
        val expected = case.getValue("expected").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf(expected), page.series.map { series -> series.points.map { it.entryId } })
        assertEquals(expected, page.charts(Words(false)).charts.single().points.map { it.entryId })
    }

    @Test
    fun customCurveNamesFollowTheWebOrderInBothLanguagesAndBothInputDirections() = runTest {
        for (case in reviewCases().drop(1)) {
            val input = case.getValue("input").jsonObject
            val plant = input.s("plant")
            val entries = input.getValue("entries").jsonArray
            val stored = buildJsonObject {
                putJsonArray("timeline") {
                    for (id in entries) addJsonObject { put("id", id); put("subjectId", plant) }
                }
                putJsonArray("measurements") {
                    for (kind in input.arr("kinds")) for ((index, entry) in entries.withIndex()) addJsonObject {
                        put("id", kind.getValue("readingIds").jsonArray[index]); put("entryId", entry)
                        put("subjectId", plant); put("ownKindId", kind.getValue("kindId"))
                        put("ownKindName", kind.getValue("name")); put("value", 1)
                    }
                }
            }
            for ((language, order) in case.getValue("expected").jsonObject) {
                val page = assertNotNull(loader(TodayStore(spell(stored)), mapOf(plant to profile(plant, null)))
                    .load(plant, SubjectType.Plant, danish = language == "da-DK"))
                assertEquals(order.jsonArray.map { it.jsonPrimitive.content }, page.series.map { it.ownName },
                    "${case.s("name")} $language")
            }
        }
    }

    private class Words(private val da: Boolean) : GrowthCurveWords {
        override fun date(day: LocalDate, pattern: String) = "$pattern:$day"
        override fun text(resource: String, vararg args: Any) = when(resource) {
            "measure_height" -> if(da) "Højde" else "Height"
            "measure_leaves" -> if(da) "Blade" else "Leaves"
            "measure_root_length" -> if(da) "Rodlængde" else "Root length"
            "measure_width" -> if(da) "Bredde" else "Width"
            "growth_curve_day" -> "day " + args[0]
            "growth_curve_title" -> "Growth"
            "growth_curve_moved" -> "Moved"
            "growth_curve_fed" -> "Fed"
            "plants_care_repotted" -> "Repotted"
            "problems_treat_kind_treated" -> "Treated"
            "plant_page_dose" -> args.joinToString(", ")
            "growth_curve_point" -> args.joinToString(", ") + ". Show it in the history."
            "growth_curve_description" -> "${args[0]}: ${args[1]} measurements from ${args[2]} to ${args[3]}, latest ${args[4]}."
            "growth_curve_markers_description" -> "Markers show repots, moves, feeds and treatments."
            "growth_curve_markers_legend" -> "Legend"
            "plant_form_unit_inch" -> if(da) "tommer" else "in"
            "plant_stats_year_grown_day_format" -> if(da) "d. MMM" else "d MMM"
            else -> error(resource)
        }
    }
    private fun day(n: Int) = LocalDate(2026,2,n)
    private fun page(points: List<GrowthPoint>,markers: List<GrowthEvent> = emptyList()) =
        GrowthCurvePage(day(2),listOf(GrowthSeries(MeasureKind.Height,null,null,true,points)),markers,false,false,DateStyle.DayFirst)

    @Test
    fun theChartAnnouncesEveryEventButOnlyOneMarkerPerDayAndOnlyLinksRealEntries() {
        val points = listOf(GrowthPoint(day(2),"6","one"),GrowthPoint(day(3),"4","two"),GrowthPoint(day(6),"8","three"))
        val events = listOf(GrowthEvent(day(1),GrowthEventKind.Fed,null),GrowthEvent(day(2),GrowthEventKind.Fed,null),
            GrowthEvent(day(3),GrowthEventKind.Repotted,null),GrowthEvent(day(3),GrowthEventKind.Moved,"move"),
            GrowthEvent(day(3),GrowthEventKind.Treated,"spray"),GrowthEvent(day(7),GrowthEventKind.Moved,"late"))
        val charts = page(points,events).charts(Words(false))
        val chart = charts.charts.single()
        assertNotNull(charts.legend)
        assertEquals("Height",chart.name); assertEquals("8 cm",chart.latest)
        assertEquals(listOf(10.0,80.0,290.0),chart.points.map { it.x })
        assertEquals(listOf(50.0,90.0,10.0),chart.points.map { it.y })
        assertEquals(listOf(false,false,true),chart.points.map { it.latest })
        assertEquals(listOf("one","two","three"),chart.points.map { it.entryId })
        assertEquals("4 cm, day 1. Show it in the history.",chart.points[1].label)
        assertEquals(listOf("day 0","day 4"),chart.xLabels.map { it.label })
        assertEquals(listOf(0.0,300.0),chart.xLabels.map { it.at })
        assertEquals(listOf("8 cm","4 cm"),chart.yLabels.map { it.label })
        assertEquals(listOf(null,"move"),chart.markers.map { it.entryId })
        assertEquals("Repotted, day 1, Moved, day 1, Treated, day 1",chart.markers[1].label)
        assertEquals("Height: 3 measurements from day 0 to day 4, latest 8 cm. Markers show repots, moves, feeds and treatments. Fed, day 0. Repotted, day 1. Moved, day 1. Treated, day 1.",chart.description)
    }

    @Test
    fun aFlatCurveOnTheSameDayIsCenteredAndHasOnlyOneLabelPerAxis() {
        val data = page((1..3).map { GrowthPoint(day(1),"5","p$it") })
        val chart = data.charts(Words(false))
        val c = chart.charts.single()
        assertEquals(listOf("d MMM:2026-02-01"),c.xLabels.map { it.label })
        assertEquals(listOf("5 cm"),c.yLabels.map { it.label })
        assertTrue(c.points.all { it.x == 150.0 && it.y == 50.0 }); assertNull(chart.legend)
        assertFalse("Markers" in c.description)
        val empty = data.copy(series=emptyList()).charts(Words(false))
        assertTrue(empty.charts.isEmpty()); assertNull(empty.title); assertNull(empty.legend)
        assertEquals("MMM d:2026-02-01",data.copy(dateStyle=DateStyle.MonthFirst).dayText(day(1),Words(false)))
        assertEquals("MM-dd:2026-02-01",data.copy(dateStyle=DateStyle.YearFirst).dayText(day(1),Words(false)))
        assertEquals("d. MMM:2026-02-01",data.copy(startDay=null).dayText(day(1),Words(true)))
    }

    @Test
    fun theCurrentPersonsPreferencesAreUsedEvenWhenThePlantHasNoCurves() = runTest {
        val p = "abcdef00-1234-4567-89ab-000000000101"
        val source = TodayStore(buildJsonObject { put("settings",buildJsonObject {
            put("id",p); put("Lengths","Inches"); put("Dates","YearFirst"); put("updatedAt","2026-11-01T14:00:00Z")
        }) })
        val actual = loader(source,mapOf(p to profile(p,null))).load(p,SubjectType.Plant,true)!!
        assertTrue(actual.inches); assertTrue(actual.danish); assertEquals(DateStyle.YearFirst,actual.dateStyle)
        assertTrue(actual.series.isEmpty())
    }

    @Test
    fun carryingOverFallsBackToTheLocalDayOfPlantCreationWhenItsCreatedEntryIsGone() = runTest {
        val input = cases().first().jsonObject.getValue("input").jsonObject
        val plant = input.s("plant"); val batch = input.s("batch")
        val clean = JsonArray(input.arr("timeline").filterNot { it.optional("relatedType") == "Propagation" })
        val fixture = TodayStore(JsonObject(input + ("timeline" to clean)))
        // UTC 23:30 on the first is already February 2 in the collection's local zone.
        val profile = JsonObject(profile(plant,batch) + ("createdAt" to JsonPrimitive("2026-02-01T23:30:00Z")))
        val data = loader(fixture,mapOf(plant to profile,batch to profile(batch,null))).load(plant,SubjectType.Plant,false)!!
        val ids = data.series.single { it.kind == MeasureKind.Height }.points.map { it.entryId.takeLast(3) }
        assertEquals(listOf("201","202","204","206","205","207"),ids)
    }

    @Test
    fun previousPropagationReadingsStayOnTheChartWithoutOfferingAnUnreachableHistoryRow() = runTest {
        val input = cases().first().jsonObject.getValue("input").jsonObject
        val plant = input.s("plant"); val batch = input.s("batch")
        val onPlant = input.arr("timeline").filter { it.optional("subjectId") == plant }
            .map { it.s("id") }.toSet()
        val data = loader(TodayStore(input), mapOf(plant to profile(plant,batch), batch to profile(batch,null)))
            .load(plant, SubjectType.Plant, false, onPlant)!!
        val series = data.series.first { it.kind == MeasureKind.Height }
        val chart = data.charts(Words(false)).charts.first { it.name == "Height" }
        assertTrue(series.points.any { it.entryId !in onPlant })
        assertTrue(series.points.any { it.entryId in onPlant })
        assertEquals(series.points.size, chart.points.size)
        series.points.zip(chart.points).forEach { (reading, draw) ->
            assertEquals(reading.entryId.takeIf { it in onPlant }, draw.entryId)
            assertEquals(reading.entryId in onPlant, "Show it in the history" in draw.label)
        }
    }

    @Test
    fun roundingAPlottedPointDoesNotChangeTheExactLatestValueReadOutForTheCurve() {
        val data = page((1..3).map { GrowthPoint(day(it),"0.114300000000000000001","entry$it") }).copy(inches=true)
        val chart = data.charts(Words(false)).charts.single()
        // The SVG formats a binary coordinate cast back to decimal, while its headline uses the original decimal.
        assertEquals("0.1 in",chart.latest)
        assertTrue(chart.description.endsWith("latest 0.1 in."))
        assertTrue(chart.points.all { it.label.startsWith("0 in,") })
    }
}

/** The same vectors with every field name spelled another way, so a read by an exact name shows. */
class RespelledGrowthCurvePageTest : GrowthCurvePageTest() {
    override fun spell(rows: JsonObject) = rows.respelledRows()
}
