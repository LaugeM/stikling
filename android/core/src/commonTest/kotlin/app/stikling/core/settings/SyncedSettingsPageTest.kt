package app.stikling.core.settings

import app.stikling.core.goldenVectors
import app.stikling.core.model.NotifyDays
import app.stikling.core.model.UserSettings
import app.stikling.core.model.Weekday
import app.stikling.core.storage.*
import app.stikling.core.sync.wireJson
import app.stikling.core.today.FrostDate
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.TodayLoader
import app.stikling.core.today.TodayStore
import app.stikling.core.today.WriteContext
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class SyncedSettingsPageTest {
    private val context = WriteContext(MainSpaces.person, Instant.parse("2026-11-01T12:00:00Z"), TimeZone.UTC, null) { error("No new id.") }

    /** Keeps the settings it is given, and has care and promises only to read. */
    private class SettingsStore(settings: List<JsonObject>, private val others: Map<String, JsonArray> = emptyMap()) :
        RecordStore by TodayStore(JsonObject(emptyMap())) {
        val rows = settings.map { RawRecord.read(MainSpaces.person, "settings", it.toString()) }.toMutableList()
        var writes = 0

        override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
            assertEquals(if (kind == "settings") MainSpaces.person else MainSpaces.collection, space)
            return if (kind == "settings") rows.toList()
            else others[kind].orEmpty().map { RawRecord.read(space, kind, it.toString()) }
        }

        override suspend fun saveLocal(records: List<RawRecord>) {
            writes++
            for (record in records) {
                val _ = rows.removeAll { it.key == record.key }
                val _ = rows.add(record)
            }
        }

        override suspend fun edit(key: RecordKey, edits: List<JsonEdit>): RawRecord? {
            writes++
            val at = rows.indexOfFirst { it.key == key }
            if (at < 0) return null
            rows[at] = rows[at].edit(edits)
            return rows[at]
        }
    }

    private fun cases(file: String) = wireJson.parseToJsonElement(goldenVectors(file)).jsonObject.getValue("cases").jsonArray
        .map { it.jsonObject }.also { assertTrue(it.isNotEmpty()) }

    private val JsonObject.name get() = getValue("name").jsonPrimitive.content
    private val JsonObject.input get() = getValue("input").jsonObject
    private fun stored(input: JsonObject) = listOfNotNull(input.getValue("settings") as? JsonObject)
    private fun loader(store: RecordStore) = SyncedSettingsLoader(store, MainSpaces.collection, context)

    private fun shown(page: SyncedSettingsPage, check: WaterCheck?) = buildJsonObject {
        put("lengths", page.lengths.name)
        put("temperatures", page.temperatures.name)
        put("photoReminder", page.photoReminder)
        put("goodMonthsLine", page.goodMonthsLine)
        put("stocktakeReminder", page.stocktakeReminder)
        put("promisesOnToday", page.promisesOnToday)
        put("wateringReminder", page.wateringReminder)
        put("outerPotMinutes", page.outerPotMinutes)
        put("dailyRound", page.dailyRound)
        put("roundDays", JsonArray(page.roundDays.map { JsonPrimitive(it.name) }))
        put("potWarningCm", page.potWarningCm)
        put("cleanWeeks", page.cleanWeeks)
        put("quarantineDays", page.quarantineDays)
        put("quarantineNewPlants", page.quarantineNewPlants)
        put("waterCheck", check?.name)
        put("firstFrost", shown(page.firstFrost))
        put("lastFrost", shown(page.lastFrost))
        put("latitude", page.latitude)
    }

    private fun shown(date: FrostDate?) = date?.let {
        buildJsonObject {
            put("month", it.month)
            put("day", it.day)
        }
    } ?: JsonNull

    @Test
    fun thePageShowsWhatTheWebShows() = runTest {
        for (case in cases("settings-page")) {
            val input = case.input
            val store = SettingsStore(stored(input), mapOf("careLogs" to input.getValue("careLogs").jsonArray,
                "promises" to input.getValue("promises").jsonArray))
            val expected = case.getValue("expected").jsonObject
            val page = try {
                shown(loader(store).load(), loader(store).waterCheck())
            } catch (_: IllegalArgumentException) {
                null
            }
            assertEquals(expected.getValue("refused").jsonPrimitive.boolean, page == null, case.name)
            assertEquals(expected.getValue("page"), page ?: JsonNull, case.name)
            assertEquals(0, store.writes, case.name)
        }
    }

    @Test
    fun oneRoundDayIsPickedAtATimeAndADayWithNoNameStays() = runTest {
        for (case in cases("settings-round-days")) {
            val input = case.input
            val store = SettingsStore(stored(input))
            val day = Weekday.valueOf(input.getValue("day").jsonPrimitive.content)
            assertTrue(store.saveSetting(context, null) { setRoundDay(day, input.getValue("picked").jsonPrimitive.boolean) }, case.name)
            assertEquals(case.getValue("expected"), store.rows.single().data["roundDays"], case.name)
        }
    }

    @Test
    fun thePotWarningIsShownAndTypedInThePersonsUnit() = runTest {
        for (case in cases("settings-pot-warning")) {
            val input = case.input
            val store = SettingsStore(stored(input))
            val page = loader(store).load().copy(lengths = LengthUnit.valueOf(input.getValue("unit").jsonPrimitive.content))
            val expected = case.getValue("expected").jsonObject
            assertEquals(expected.getValue("shown").jsonPrimitive.content, page.potWarningText(), case.name)
            val typed = input.getValue("typed").jsonPrimitive.content
            val stored = page.potWarningCm.takeIf { store.rows.single().data["potUpWarnCm"] != null }
            val saved = page.cmFromPotInput(typed)?.let { cm ->
                if (store.saveSetting(context, null) { setPotUpWarnCm(cm) }) {
                    store.rows.single().data.getValue("potUpWarnCm").jsonPrimitive.double
                } else null
            }
            // The web saves nothing for the number that is shown. Here it is a choice while nothing is stored.
            val chosen = page.potWarningCm.toDouble().takeIf { stored == null && typed == page.potWarningText() }
            assertEquals(expected.getValue("saved").jsonPrimitive.doubleOrNull ?: chosen, saved, case.name)
        }
    }

    @Test
    fun theNumberShownPicksTheExactWidthBehindIt() = runTest {
        val store = SettingsStore(emptyList())
        val page = loader(store).load().copy(lengths = LengthUnit.Inches)
        assertEquals("1.97", page.potWarningText())
        assertEquals("5", page.cmFromPotInput("1.97"))
        assertNull(page.cmFromPotInput(" "))
        assertNull(page.cmFromPotInput("wide"))
    }

    @Test
    fun aFrostDateIsPickedByMonthAndDay() = runTest {
        for (case in cases("settings-frost-dates")) {
            val input = case.input
            fun number(name: String) = input.getValue(name).jsonPrimitive.intOrNull
            val stored = input.getValue("stored").jsonPrimitive.contentOrNull
            for ((frost, field) in listOf(Frost.First to "firstFrost", Frost.Last to "lastFrost")) {
                val store = SettingsStore(listOf(buildJsonObject {
                    put("id", "abcdef00-1234-4567-89ab-000000000001")
                    if (stored != null) put(field, stored)
                }))
                val day = number("day")
                val _ = store.saveSetting(context, null) {
                    if (day == null) setFrostMonth(frost, number("month")) else setFrostDay(frost, day, shown = 1)
                }
                assertEquals(case.getValue("expected").jsonObject["saved"], store.rows.single().data[field], case.name)
            }
        }
    }

    @Test
    fun theDayGoesInTheMonthStoredNow() = runTest {
        val store = SettingsStore(emptyList())
        assertTrue(store.saveSetting(context, null) { setFrostDay(Frost.First, 31, shown = 9) })
        assertEquals(JsonPrimitive("09-30"), store.rows.single().data["firstFrost"])
        assertTrue(store.saveSetting(context, null) { setFrostDay(Frost.First, 4, shown = 11) })
        assertEquals(JsonPrimitive("09-04"), store.rows.single().data["firstFrost"])
    }

    @Test
    fun theCitiesAreTheWebs() {
        val expected = cases("settings-cities").map { City(it.name, it.getValue("expected").jsonPrimitive.double) }
        assertEquals(expected, cities)
    }

    @Test
    fun aLatitudeIsTypedAsOnTheWeb() = runTest {
        assertEquals(-33.87, latitudeFromInput(" -33.87 "))
        for (text in listOf("", "north", "12 N", "NaN", "Infinity")) assertNull(latitudeFromInput(text), text)
        val store = SettingsStore(emptyList())
        for ((typed, shown) in listOf("55.684" to "55.68", "-91" to "-90", "56" to "56")) {
            assertTrue(store.saveSetting(context, null) { setLatitude(latitudeFromInput(typed)) })
            assertEquals(shown, loader(store).load().latitudeText())
        }
        assertTrue(store.saveSetting(context, null) { setLatitude(null) })
        assertEquals("", loader(store).load().latitudeText())
    }

    /** Written by other versions: numbers for names, numbers as text, other letter case, and values unknown here. */
    @Test
    fun todayReadsTheSettingsAsThePageDoes() = runTest {
        val row = wireJson.parseToJsonElement("""{"id":"abcdef00-1234-4567-89ab-000000000001","roundDays":[4,"monday",9],
            "notifyWeekdays":[2],"notifyOn":2,"notifyAt":"7:30","cleanWeeks":"6","latitude":"55.68","WateringReminder":true,
            "dailyRound":true,"firstFrost":"10-15","emptyOuterPotMinutes":"30"}""").jsonObject
        val store = SettingsStore(listOf(row))
        val today = TodayLoader.settings(store, MainSpaces.person, TimeZone.UTC)
        val page = loader(store).load()
        assertEquals(listOf(Weekday.Friday, Weekday.Monday), today.roundDays)
        assertEquals(listOf(Weekday.Monday, Weekday.Friday), page.roundDays)
        assertEquals(listOf(Weekday.Wednesday), today.notifyWeekdays)
        assertEquals(NotifyDays.Picked, today.notifyOn)
        assertEquals("07:30:00", today.notifyAt)
        assertEquals(6, today.cleanWeeks)
        assertEquals(page.cleanWeeks, today.cleanWeeks)
        assertEquals(55.68, today.latitude)
        assertEquals(page.latitude, today.latitude)
        assertEquals("10-15", today.firstFrost)
        assertEquals(30, today.emptyOuterPotMinutes)
        assertTrue(today.wateringReminder && today.dailyRound && page.wateringReminder && page.dailyRound)
    }

    @Test
    fun aSettingThatCanNotBeReadLeavesTheOthersOnToday() = runTest {
        val row = wireJson.parseToJsonElement("""{"id":"abcdef00-1234-4567-89ab-000000000001","roundDays":["Someday"],
            "notifyOn":"Future","notifyAt":"soon","cleanWeeks":"bad","latitude":"north","easyDay":"tomorrow","photoReminder":"yes",
            "dailyRound":true,"wateringReminder":true,"backListLength":3}""").jsonObject
        assertEquals(UserSettings(dailyRound = true, wateringReminder = true, backListLength = 3),
            TodayLoader.settings(SettingsStore(listOf(row)), MainSpaces.person, TimeZone.UTC))
        val gone = JsonObject(row + ("deletedAt" to JsonPrimitive("2026-10-01T00:00:00Z")))
        assertEquals(UserSettings(), TodayLoader.settings(SettingsStore(listOf(gone)), MainSpaces.person, TimeZone.UTC))
    }

    @Test
    fun aDefaultPickedTheFirstTimeIsSavedAndTheSameChoiceAgainIsNot() = runTest {
        val store = SettingsStore(emptyList())
        assertTrue(store.saveSetting(context, null) { setLengths(LengthUnit.Centimetres) })
        assertEquals(setOf("id", "lengths", "createdAt", "updatedAt"), store.rows.single().data.keys)
        assertFalse(store.saveSetting(context, null) { setLengths(LengthUnit.Centimetres) })
        assertEquals(1, store.writes)
        assertTrue(store.saveSetting(context, null) { setDailyRound(false) })
        assertEquals(JsonPrimitive(false), store.rows.single().data["dailyRound"])
        assertFalse("deletedAt" in store.rows.single().data)
    }

    @Test
    fun theNewestRecordIsShownAndChangedWhateverItsId() = runTest {
        fun row(id: Int, day: Int, weeks: Int) = wireJson.parseToJsonElement(
            """{"id":"abcdef00-1234-4567-89ab-00000000000$id","updatedAt":"2026-10-0${day}T00:00:00Z","cleanWeeks":$weeks,"future":{"kept":1}}""",
        ).jsonObject
        val store = SettingsStore(listOf(row(1, 1, 2), row(2, 5, 6), row(3, 2, 8)))
        assertEquals(6, loader(store).load().cleanWeeks)
        assertTrue(store.saveSetting(context, null) { setCleanWeeks(4) })
        assertEquals(listOf(2, 4, 8), store.rows.map { it.data.getValue("cleanWeeks").jsonPrimitive.int })
        assertEquals(4, loader(store).load().cleanWeeks)
        assertEquals(buildJsonObject { put("kept", 1) }, store.rows[1].data["future"])
    }

    @Test
    fun aDeletedRecordStartsAgain() = runTest {
        val gone = wireJson.parseToJsonElement("""{"id":"abcdef00-1234-4567-89ab-000000000001","updatedAt":"2026-10-01T00:00:00Z",
            "deletedAt":"2026-10-01T00:00:00Z","dailyRound":true}""").jsonObject
        val store = SettingsStore(listOf(gone))
        assertFalse(loader(store).load().dailyRound)
        assertTrue(store.saveSetting(context, null) { setCleanWeeks(6) })
        val page = loader(store).load()
        assertFalse(page.dailyRound)
        assertEquals(6, page.cleanWeeks)
    }

    @Test
    fun whatCanNotBeReadIsNotWrittenOver() = runTest {
        val store = SettingsStore(listOf(wireJson.parseToJsonElement("""{"id":"abcdef00-1234-4567-89ab-000000000001","cleanWeeks":"bad"}""").jsonObject))
        val change: SettingsWrites.() -> RecordWrite = { setDailyRound(true) }
        assertFailsWith<IllegalArgumentException> { store.saveSetting(context, null, change) }
        assertEquals(0, store.writes)
    }
}
