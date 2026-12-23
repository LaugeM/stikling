package app.stikling.core.settings

import app.stikling.core.goldenVectors
import app.stikling.core.model.Weekday
import app.stikling.core.storage.*
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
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
    }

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
            val saved = page.cmFromPotInput(input.getValue("typed").jsonPrimitive.content)?.let { cm ->
                assertTrue(store.saveSetting(context, null) { setPotUpWarnCm(cm) }, case.name)
                store.rows.single().data.getValue("potUpWarnCm").jsonPrimitive.double
            }
            assertEquals(expected.getValue("saved").jsonPrimitive.doubleOrNull, saved, case.name)
        }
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
