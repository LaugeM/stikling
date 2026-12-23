package app.stikling.core.settings

import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.model.Weekday
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.TodayStore
import app.stikling.core.today.WriteContext
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class SyncedSettingsPageTest {
    private val today = LocalDate(2028, 2, 29)
    private val ctx = WriteContext(MainSpaces.person, Instant.parse("2028-02-29T12:00:00Z"), TimeZone.UTC, null) { error("No new id.") }
    private val id = "abcdef00-1234-4567-89ab-000000000001"
    private val deleted = """"deletedAt":"2028-02-28T12:00:00Z""""

    private fun row(fields: String, kind: String = "settings") =
        RawRecord.read(if (kind == "settings") MainSpaces.person else MainSpaces.collection, kind,
            """{"id":"${if (kind == "settings") SETTINGS_ID else id}",$fields}""")

    private suspend fun page(fields: String? = null, promise: String? = null, log: String? = null, secondLog: String? = null): SyncedSettingsPage {
        val store = object : RecordStore by TodayStore(JsonObject(emptyMap())) {
            override suspend fun find(key: RecordKey): RawRecord? {
                assertEquals(RecordKey(MainSpaces.person, "settings", SETTINGS_ID), key)
                return fields?.let { row(it) }
            }
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
                assertEquals(MainSpaces.collection, space)
                return listOfNotNull(when (kind) {
                    "promises" -> promise
                    "careLogs" -> log
                    else -> error("Read an unrelated kind.")
                }?.let { row(it, kind) }) + if (kind == "careLogs" && secondLog != null)
                    listOf(RawRecord.read(space, kind, """{"id":"abcdef00-1234-4567-89ab-000000000002",$secondLog}""")) else emptyList()
            }
        }
        return SyncedSettingsLoader(store, MainSpaces.collection, ctx).load(today)
    }

    private fun actions(page: SyncedSettingsPage) = SyncedSettingsActions(SettingsWrites(ctx, null), page)
    private fun RecordWrite?.saved(field: String) = assertIs<RecordWrite.New>(this).record.data.getValue(field)

    @Test
    fun untouchedSettingsComeFromWebDefaultsAndThePromiseSwitchWaitsForALivePromise() = runTest {
        val p = page()
        assertEquals(LengthUnit.Centimetres, p.lengths)
        assertEquals(TemperatureUnit.Celsius, p.temperatures)
        assertEquals(DateStyle.DayFirst, p.dates)
        assertTrue(p.showOuterPotWait)
        assertEquals(60, p.outerPotMinutes)
        assertEquals("5", p.potWarningCm)
        assertEquals(4, p.cleanWeeks)
        assertEquals(14, p.quarantineDays)
        assertFalse(p.dailyRound || p.wateringReminder || p.photoReminder || p.goodMonthsLine || p.stocktakeReminder || p.quarantineNewPlants)
        assertEquals(SyncedSettingsField.entries.filter { it != SyncedSettingsField.PromisesOnToday }, p.visibleSettings())
        assertFalse(SyncedSettingsField.OuterPotWait in p.copy(outerPotMinutes = 0).visibleSettings())
        assertEquals(SyncedSettingsField.entries.toList(), p.copy(promisesOnToday = false).visibleSettings())
        assertNull(p.promisesOnToday)
        assertNull(actions(p).promisesOnToday(true))
        assertEquals(false, page(promise = """"future":1""").promisesOnToday)
        assertNull(page(promise = deleted).promisesOnToday)
        assertEquals(false, page(""""promisesOnToday":false""").promisesOnToday)
        assertEquals(true, page(""""promisesOnToday":true""").promisesOnToday)
        assertEquals(p, page("""$deleted,"dailyRound":true"""))
    }

    @Test
    fun selectedValuesSurviveWireSpellingAndOnlyOfferedDaysAndWeeksCanBeChosen() = runTest {
        val p = page(""""dailyRound":true,"DAILYROUND":false,"quarantineDays":"21","lengths":"Inches","dates":1,"temperatures":"future","roundDays":[4,"monday"],"emptyOuterPotMinutes":-2,"potUpWarnCm":"3.175","cleanWeeks":"06"""")
        assertFalse(p.dailyRound)
        assertEquals(21, p.quarantineDays)
        assertEquals(LengthUnit.Inches, p.lengths)
        assertEquals(DateStyle.DayFirst, p.dates)
        assertEquals(TemperatureUnit.Celsius, p.temperatures)
        assertEquals(listOf(Weekday.Friday, Weekday.Monday), p.roundDays)
        assertEquals("3.175", p.potWarningCm)
        assertEquals(6, p.cleanWeeks)
        assertFalse(p.showOuterPotWait)
        assertEquals(JsonPrimitive(60), actions(p).outerPot(true).saved("emptyOuterPotMinutes"))
        assertNull(actions(p).outerPotWait("30"))
        assertEquals(JsonArray(listOf(JsonPrimitive("Friday"))), actions(p).roundDay(Weekday.Monday).saved("roundDays"))
        assertEquals(JsonPrimitive(21), actions(p).quarantineWeeks(3).saved("quarantineDays"))
        assertFailsWith<IllegalArgumentException> { actions(p).quarantineWeeks(5) }
        assertEquals(listOf(2, 4, 6, 8), SyncedSettingsPage.cleanWeekChoices)
        assertEquals(listOf(1, 2, 3, 4), SyncedSettingsPage.quarantineWeekChoices)
        assertEquals(listOf(15, 30, 60, 120, 180), SyncedSettingsPage.outerPotChoices)
        assertNull(actions(page()).outerPotWait("not a number"))
        assertEquals(JsonPrimitive(30), actions(page()).outerPotWait(" 30 ").saved("emptyOuterPotMinutes"))
        assertFailsWith<IllegalArgumentException> { page(""""cleanWeeks":"bad"""") }
    }

    @Test
    fun meterHistoryAndThePersonsChoiceDriveTheWaterCheckOnTheLoggingPage() = runTest {
        assertEquals(WaterCheck.Soil, page().waterCheck)
        assertEquals(WaterCheck.Meter, page(log = """"KiNd":"moisturereading"""").waterCheck)
        assertEquals(WaterCheck.Soil, page(log = """$deleted,"kind":"MoistureReading"""").waterCheck)
        val p = page(""""waterCheck":"sOil"""", log = """"kind":9""")
        assertEquals(WaterCheck.Soil, p.waterCheck)
        assertNull(actions(p).waterCheck(WaterCheck.Meter, CollectionRole.Viewer))
        assertNull(actions(p).waterCheck(WaterCheck.Soil, CollectionRole.Editor))
        assertEquals(JsonPrimitive("Meter"), actions(p).waterCheck(WaterCheck.Meter, CollectionRole.Helper).saved("waterCheck"))
    }

    @Test
    fun unknownCareNumbersAreNotMeterReadingsAndDoNotHideARealOne() = runTest {
        assertEquals(WaterCheck.Soil, page(log = """"kind":99""").waterCheck)
        assertEquals(WaterCheck.Meter, page(log = """"kind":99""", secondLog = """"kind":"MoistureReading"""").waterCheck)
        assertFailsWith<IllegalArgumentException> { page(log = """"kind":"NotAKnownCareName"""") }
    }

    @Test
    fun anExplicitFutureWaterCheckHasNoSelectedButtonButCanBeReplaced() = runTest {
        val fields = """"waterCheck":42,"future":"kept""""
        val p = page(fields, log = """"kind":9""")
        assertNull(p.waterCheck)
        val old = row(fields)
        for (choice in listOf(WaterCheck.Meter, WaterCheck.Soil)) {
            val result = SyncedSettingsActions(SettingsWrites(ctx, old), p).waterCheck(choice, CollectionRole.Helper)
            val updated = old.edit(assertIs<RecordWrite.Edit>(result).edits)
            assertEquals(JsonPrimitive(choice.name), updated.data["waterCheck"])
            assertEquals(JsonPrimitive("kept"), updated.data["future"])
        }
        assertFailsWith<IllegalArgumentException> { page(""""waterCheck":"UnknownName"""") }
    }

    @Test
    fun aKnownDayCanBeToggledWithoutShowingOrDroppingAnUnnamedDay() = runTest {
        val fields = """"RoUnDdAyS":[0,7],"future":"kept""""
        val p = page(fields)
        assertEquals(listOf(Weekday.Monday), p.roundDays)
        val old = row(fields)
        val change = SyncedSettingsActions(SettingsWrites(ctx, old), p).roundDay(Weekday.Tuesday)
        val updated = old.edit(assertIs<RecordWrite.Edit>(change).edits)
        val expected = listOf(JsonPrimitive("Monday"), JsonPrimitive("Tuesday"), JsonPrimitive(7))
        assertEquals(JsonArray(expected), updated.data["RoUnDdAyS"])
        assertFalse("roundDays" in updated.data)
        assertEquals(JsonPrimitive("kept"), updated.data["future"])
        assertEquals(JsonArray(listOf(JsonPrimitive(7))), actions(p).roundDay(Weekday.Monday).saved("roundDays"))
        val mixed = page(""""roundDays":[7,0,-1,7]""")
        assertEquals(JsonArray(listOf(JsonPrimitive(-1), JsonPrimitive(7))), actions(mixed).roundDay(Weekday.Monday).saved("roundDays"))
        assertFailsWith<IllegalArgumentException> { page(""""roundDays":["Someday"]""") }
    }

    @Test
    fun easyDayIsPersonalAndExpiresAtMidnightWithoutErasingTheStoredDate() = runTest {
        val p = page(""""easyDay":"2028-02-28"""")
        assertFalse(p.isEasyToday)
        assertNull(actions(p).easyDay(true, away = true, hasPlantsOrBatches = true))
        assertNull(actions(p).easyDay(true, away = false, hasPlantsOrBatches = false))
        assertEquals(JsonPrimitive(today.toString()), actions(p).easyDay(true, false, true).saved("easyDay"))
        val active = page(""""easyDay":"2028-02-29"""")
        assertTrue(active.isEasyToday)
        assertEquals(JsonNull, actions(active).easyDay(false, false, true).saved("easyDay"))
    }

    @Test
    fun inchInputDoesNotRoundTripAnUnchangedLimitAndThePersonalWriterClampsActualEdits() = runTest {
        val p = page(""""lengths":"Inches","potUpWarnCm":"5"""")
        assertEquals("1.97", p.potWarningText())
        assertNull(p.cmFromPotInput(" 1.97 "))
        assertNull(p.cmFromPotInput(""))
        assertNull(p.cmFromPotInput("invalid"))
        assertEquals("3.81", p.cmFromPotInput("1.5"))
        assertEquals(JsonPrimitive(20), actions(p).potWarningCm(p.cmFromPotInput("80")).saved("potUpWarnCm"))
        assertEquals(JsonPrimitive(1), actions(p).potWarningCm(p.cmFromPotInput("-0.5")).saved("potUpWarnCm"))
        assertEquals("1", p.copy(potWarningCm = "2.5527").potWarningText())
        assertEquals("1.02", p.copy(potWarningCm = "2.5781").potWarningText())
        assertEquals("2028-02-29", syncedDateExample(today, DateStyle.YearFirst, "feb.", true))
        assertEquals("29. feb. 2028", syncedDateExample(today, DateStyle.DayFirst, "feb.", true))
        assertEquals("Feb 29, 2028", syncedDateExample(today, DateStyle.MonthFirst, "Feb", false))
    }
}
