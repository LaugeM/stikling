package app.stikling.plants

import app.stikling.Look
import app.stikling.applyFormats
import app.stikling.core.settings.DateStyle
import app.stikling.core.care.CareKind
import app.stikling.core.care.TimelineKind
import app.stikling.core.care.WateringForm
import app.stikling.core.model.TimelineEvent
import app.stikling.core.plants.*
import app.stikling.core.today.HarvestUnit
import app.stikling.propagations.PropagationText
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "da-rDK")
class DiaryTextTest {
    private fun text(language: String = "da") = DiaryText(RuntimeEnvironment.getApplication().resources, language)
    private fun line(saved: String, vararg lines: String) =
        DiaryLine("1", TodayRecords.now, null, saved, lines.map { Json.parseToJsonElement(it).jsonObject })

    @Test
    fun aHistoryLineIsWrittenInTheReadersLanguage() {
        val moved = line("Moved from Kitchen to Hall", """{"key":"MovedFromTo","args":[{"text":"Køkkenet"},{"text":"Gangen"}]}""")
        assertEquals("Flyttet fra Køkkenet til Gangen", text().body(moved))
        assertEquals("Moved from Kitchen to Hall", text("en").body(moved))
        assertEquals("Status: Død (var I samlingen)", text().body(
            line("Status: Died (was In collection)", """{"key":"StatusChanged","args":[{"enum":"PlantStatus.Died"},{"enum":"PlantStatus.Active"}]}""")))
        assertEquals("Gødet med Mix (500 ml): Silica · EC 1,2", text().body(line("Fertilised", """{"key":"Care","args":[
            {"enum":"CareKind.Fertilised"},{},{"text":"Mix"},{"number":0.5},{"text":"Silica"},{},{"number":1.2},{}]}""")))
        // A reading keeps a decimal, and the doses are text in the saved line
        assertEquals("Gødet med Mix (1,5 L): Silica, 0,5 ml/L · EC 1,25 · pH 6,0", text().body(line("Fertilised", """{"key":"Care","args":[
            {"enum":"CareKind.Fertilised"},{},{"text":"Mix"},{"number":1.5},{"text":"Silica, 0.5 ml/L"},{},{"number":1.25},{"number":6}]}""")))
        val english = "Fertilised with Mix (1.5 L): Silica, 0.5 ml/L · EC 1.25 · pH 6.0"
        assertEquals(english, text("en").body(line(english, """{"key":"Care","args":[
            {"enum":"CareKind.Fertilised"},{},{"text":"Mix"},{"number":1.5},{"text":"Silica, 0.5 ml/L"},{},{"number":1.25},{"number":6}]}""")))
    }

    @Test
    fun aLineThisVersionDoesNotKnowIsShownAsItWasSaved() {
        assertEquals("Fjernet fra sit rum\nTaught to dance", text().body(line("Removed from its room\nTaught to dance",
            """{"key":"RemovedFromRoom","args":[]}""", """{"key":"Danced","args":[]}""")))
        assertEquals("Moved", text().body(line("Moved", """{"key":"MovedTo","args":[]}""")))
        assertEquals("Status: X", text().body(line("Status: X", """{"key":"StatusChanged","args":[{"enum":"PlantStatus.X"},{"enum":"PlantStatus.Active"}]}""")))
        assertEquals("An old line", text().body(line("An old line")))
    }

    @Test
    fun measurementsAreOneLineAndANoteIsLeftAsItIs() {
        fun note(kind: TimelineKind, event: TimelineEvent?, saved: String) = DiaryNote("1", TodayRecords.now, kind, event, saved,
            listOf(Json.parseToJsonElement("""{"key":"Measured","args":[{"enum":"MeasureKind.Height"},{"number":34.5},{"enum":"MeasureUnit.Length"},
                {"enum":"MeasureKind.Leaves"},{"number":1},{"enum":"MeasureUnit.Count"},{"text":"Noder"},{"number":3},{"enum":"MeasureUnit.Count"}]}""").jsonObject),
            emptyList(), emptyList(), emptyList(), null, false)
        assertEquals("34,5 cm høj, 1 blad, Noder 3", text().body(note(TimelineKind.Change, TimelineEvent.Measured, "Measured: 34.5 cm tall")))
        assertEquals("My words", text().body(note(TimelineKind.Note, null, "My words")))
    }

    @Test
    fun lengthsAreInInchesForSomeoneWhoReadsInches() {
        val resources = RuntimeEnvironment.getApplication().resources
        val height = """{"key":"Measured","args":[{"enum":"MeasureKind.Height"},{"number":34.5},{"enum":"MeasureUnit.Length"}]}"""
        val corm = """{"key":"CormSize","args":[{"number":12}]}"""
        val both = line("Measured: 34.5 cm tall\nCorm size: 12 mm", height, corm)
        assertEquals("Målt: 13,6 tommer høj\nKnoldstørrelse: 0,47 tommer", DiaryText(resources, "da", inches = true).body(both))
        assertEquals("Målt: 34,5 cm høj\nKnoldstørrelse: 12 mm", text().body(both))
        assertEquals("Knoldstørrelse: 0,47 tommer", PropagationText(resources, inches = true)
            .lines("Corm size: 12 mm", listOf(Json.parseToJsonElement(corm).jsonObject)))
    }

    @Test
    @Config(qualifiers = "en-rGB")
    fun englishHistoryIsOnlyWrittenAgainForInches() {
        val height = """{"key":"Measured","args":[{"enum":"MeasureKind.Height"},{"number":25.4},{"enum":"MeasureUnit.Length"}]}"""
        val measured = line("Measured: 25.4 cm tall", height)
        val inches = DiaryText(RuntimeEnvironment.getApplication().resources, "en", inches = true)
        assertEquals("Measured: 25.4 cm tall", text("en").body(measured))
        assertEquals("Measured: 10 in tall", inches.body(measured))
        // What C# writes: rounded to two decimals and then to one
        fun tall(cm: String) = line("Measured: $cm cm tall", height.replace("25.4", cm))
        assertEquals("Measured: 13.6 in tall", inches.body(tall("34.5")))
        assertEquals("Measured: 3.2 in tall", inches.body(tall("8")))
        assertEquals("Corm size: 0.31 in", inches.body(line("Corm size: 8 mm", """{"key":"CormSize","args":[{"number":8}]}""")))
        // With a line this version doesn't know the saved text is shown whole
        assertEquals("Measured: 25.4 cm tall\nTaught to dance",
            inches.body(line("Measured: 25.4 cm tall\nTaught to dance", height, """{"key":"Danced","args":[]}""")))
    }

    @Test
    fun careSaysWhatWasTyped() {
        val care = DiaryCare("1", TodayRecords.now, day(0), CareKind.Fertilised, null, null, null, null, "Mix",
            listOf(CareDose("Silica", "0.5", "Millilitres", "1", "Litres"), CareDose("Grøn", "5", "Drops", "4", "Litres"), CareDose("Kalk", null, "Grams", "1", "Litres")),
            "1.5", "1.2", "6", null, null, null, true)
        assertEquals("Mix · 1,5 L · EC 1,2 · pH 6", text().details(care))
        assertEquals(listOf("Silica, 0,5 ml/L", "Grøn, 5 dråber pr. 4 L", "Kalk"), care.doses.map(text()::dose))
        assertEquals("40 g", text().details(care.copy(kind = CareKind.Harvested, feed = null, waterLitres = null, ec = null, ph = null,
            harvestAmount = "40", harvestUnit = HarvestUnit.Grams)))
        assertEquals("40", text().details(care.copy(kind = CareKind.Harvested, feed = null, waterLitres = null, ec = null, ph = null,
            harvestAmount = "40", harvestUnit = null)))
        assertEquals("Fyldt på", text().care(CareKind.ToppedUp, WateringForm.Reservoir))
        assertEquals("Fyldt op", text().care(CareKind.ToppedUp, WateringForm.InWater))
    }

    @Test
    fun anOwnKindHasItsNameOfToday() {
        val care = DiaryCare("1", TodayRecords.now, day(0), CareKind.Rotated, "own", "Misted", null, null, null, emptyList(),
            null, null, null, null, null, null, true)
        fun title(care: DiaryCare) = text().title(care, WateringForm.TopWatered)
        assertEquals("Showered", title(care.copy(currentName = "Showered")))
        assertEquals("Misted", title(care))
        assertEquals("Pleje", title(care.copy(ownName = null)))
        assertEquals("Drejet", title(care.copy(ownKindId = null, ownName = null)))
    }

    @Test
    fun aDoseIsWorkedOutForTheWater() {
        val dose = CareDose("Grøn", "5", "Millilitres", "4", "Litres")
        assertEquals("2,5 ml", text().measured(dose, "2"))
        assertEquals("1 dråbe", text().measured(CareDose("K", "2", "Drops", "500", "Millilitres"), "0.25"))
        assertNull(text().measured(dose.copy(amount = null), "2"))
        assertNull(text().measured(dose.copy(per = "0"), "2"))
    }

    @Test
    fun diaryTimesUseTheLocalClockAndSkipEntriesWithoutARealTime() {
        val at = kotlin.time.Instant.fromEpochMilliseconds(
            java.time.LocalDateTime.of(2026, 11, 6, 14, 5).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        )
        try {
            for (language in listOf("da", "en")) {
                RuntimeEnvironment.setQualifiers(if (language == "da") "da-rDK" else "en-rGB")
                Look(clock = app.stikling.core.settings.ClockStyle.TwelveHour).applyFormats()
                assertEquals("2:05 PM", text(language).entryTime(at, TimelineKind.Note))
                assertNull(text(language).entryTime(at, TimelineKind.Created))
                assertNull(text(language).entryTime(null, TimelineKind.Note))
                Look().applyFormats()
                val propagation = PropagationText(RuntimeEnvironment.getApplication().resources)
                assertEquals("14:05", propagation.diary.entryTime(at, TimelineKind.Photo))
            }
        } finally {
            Look().applyFormats()
        }
    }

    @Test
    fun fullDatesKeepThisYearAndPartialDatesKeepTheirPrecision() {
        val date = LocalDate(2026, 11, 6)
        try {
            for ((language, month) in listOf("da" to "november", "en" to "November")) {
                RuntimeEnvironment.setQualifiers(if (language == "da") "da-rDK" else "en-rUS")
                Look(dates = DateStyle.YearFirst).applyFormats()
                val iso = text(language)
                assertEquals("2026-11-06", iso.acquired("2026-11-06"))
                assertEquals("2026-11-06", iso.fullDate(date))
                assertEquals("11-06", iso.shortDay(date))
                assertEquals("$month 2026", iso.acquired("2026-11"))
                assertEquals("2026", iso.acquired("2026"))
                Look(dates = DateStyle.MonthFirst).applyFormats()
                assertEquals("$month 6, 2026", text(language).fullDate(date))
            }
        } finally {
            Look().applyFormats()
        }
    }

    @Test
    fun aDateHasItsYearOnlyWhenItIsAnother() {
        assertEquals("16. juni", text().date(LocalDate(2026, 6, 16), day(0)))
        assertEquals("16. juni 2024", text().date(LocalDate(2024, 6, 16), day(0)))
        assertEquals(listOf("I dag", "I går", "14. december"), listOf(0, -1, -3).map { text().picked(day(it), day(0)) })
        assertEquals(listOf("2024", "maj 2024", "3. maj 2024"), listOf("2024", "2024-05", "2024-05-03").map { text().acquired(it) })
        assertNull(text().acquired("some day"))
    }

    @Test
    fun aPropagationsHistoryAlsoHasTheLinesItSharesWithPlants() {
        val text = PropagationText(RuntimeEnvironment.getApplication().resources)
        fun lines(saved: String, vararg lines: String) = text.lines(saved, lines.map { Json.parseToJsonElement(it).jsonObject })
        val split = """{"key":"SplitOffFrom","args":[{"text":"Basilikum"}]}"""
        val dried = """{"key":"CutEndDriedDays","args":[{"number":3}]}"""
        assertEquals("Delt fra Basilikum\nSnitfladen tørret: 3 dage", lines("Split off from Basilikum\nCut end dried: 3 days", split, dried))
        assertEquals("Taught to dance", lines("Taught to dance", """{"key":"Danced","args":[]}"""))
    }
}
