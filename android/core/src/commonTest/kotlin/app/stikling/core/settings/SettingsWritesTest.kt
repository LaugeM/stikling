package app.stikling.core.settings

import app.stikling.core.goldenVectors
import app.stikling.core.model.*
import app.stikling.core.storage.*
import app.stikling.core.sync.settingDefaults
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class SettingsWritesTest {
    private val now = Instant.parse("2026-11-01T12:00:00.1234567Z")
    private val local = WriteContext(MainSpaces.person, now, TimeZone.UTC, null) { error("No id may be allocated.") }


    @Test
    fun aKelvinSignDoesNotTurnAnUnknownFieldIntoAKnownSetting() {
        val row = RawRecord.read(MainSpaces.person, "settings",
            """{"id":"$SETTINGS_ID","\u212AeepScreenOn":"future"}""")
        val write = SettingsWrites(local, row).setLatitude(56.0) as RecordWrite.Edit
        assertEquals(JsonPrimitive("future"), row.editToSave(write.edits).data["\u212AeepScreenOn"])
    }

    @Test
    fun aDotlessIIsPartOfAnotherSetting() {
        val row = RawRecord.read(MainSpaces.person, "settings",
            """{"id":"$SETTINGS_ID","latitude":55,"lat\u0131tude":"x"}""")
        val write = SettingsWrites(local, row).setLatitude(56.0) as RecordWrite.Edit
        val saved = row.editToSave(write.edits).data
        assertEquals(JsonPrimitive("x"), saved["lat\u0131tude"])
        assertEquals(JsonPrimitive(56), saved["latitude"])
    }

    @Test
    fun aClockFarAheadDoesNotHideASmallLeadInTheOtherSpelling() {
        val ahead = "2026-11-01T12:01:00Z"
        val far = "2099-01-01T00:00:00Z"
        for ((exact, alias) in listOf(ahead to far, far to ahead)) {
            val row = RawRecord.read(MainSpaces.person, "settings",
                """{"id":"$SETTINGS_ID","updatedAt":"$exact","UpdatedAt":"$alias","theme":"Dark"}""")
            val write = SettingsWrites(local, row).setTheme(ThemeMode.Light) as RecordWrite.Edit
            val saved = row.editToSave(write.edits).data
            assertEquals(saved.getValue("updatedAt"), saved.getValue("UpdatedAt"))
            val stamp = Instant.parse(saved.getValue("updatedAt").jsonPrimitive.content)
            assertTrue(stamp > Instant.parse(ahead) && stamp < Instant.parse(far), "$exact $alias")
        }
    }

    private fun apply(s: SettingsWrites, field: String, v: JsonElement) = when (field) {
        "theme" -> s.setTheme(ThemeMode.valueOf(v.jsonPrimitive.content))
        "lengths" -> s.setLengths(LengthUnit.valueOf(v.jsonPrimitive.content))
        "temperatures" -> s.setTemperatures(TemperatureUnit.valueOf(v.jsonPrimitive.content))
        "dates" -> s.setDates(DateStyle.valueOf(v.jsonPrimitive.content))
        "clock" -> s.setClock(ClockStyle.valueOf(v.jsonPrimitive.content))
        "textSize" -> s.setTextSize(TextSize.valueOf(v.jsonPrimitive.content))
        "highContrast" -> s.setHighContrast(v.jsonPrimitive.boolean)
        "reduceMotion" -> s.setReduceMotion(v.jsonPrimitive.boolean)
        "largeButtons" -> s.setLargeButtons(v.jsonPrimitive.boolean)
        "keepScreenOn" -> s.setKeepScreenOn(v.jsonPrimitive.boolean)
        "photoReminder" -> s.setPhotoReminder(v.jsonPrimitive.boolean)
        "stocktakeReminder" -> s.setStocktakeReminder(v.jsonPrimitive.boolean)
        "promisesOnToday" -> s.setPromisesOnToday(v.jsonPrimitive.boolean)
        "goodMonthsLine" -> s.setGoodMonthsLine(v.jsonPrimitive.boolean)
        "googlePhotos" -> s.setGooglePhotos(v.jsonPrimitive.boolean)
        "dailyRound" -> s.setDailyRound(v.jsonPrimitive.boolean)
        "wateringReminder" -> s.setWateringReminder(v.jsonPrimitive.boolean)
        "quarantineNewPlants" -> s.setQuarantineNewPlants(v.jsonPrimitive.boolean)
        "calendarFeed" -> s.setCalendarFeed(v.jsonPrimitive.boolean)
        "firstFrost" -> s.setFirstFrost(v.jsonPrimitive.contentOrNull)
        "lastFrost" -> s.setLastFrost(v.jsonPrimitive.contentOrNull)
        "roundDays" -> s.setRoundDays(v.jsonArray.map { Weekday.valueOf(it.jsonPrimitive.content) })
        "notifyAt" -> s.setNotifyAt(LocalTime.parse(v.jsonPrimitive.content))
        "notifyOn" -> s.setNotifyOn(NotifyDays.valueOf(v.jsonPrimitive.content))
        "notifyWeekdays" -> s.setNotifyWeekdays(v.jsonArray.map { Weekday.valueOf(it.jsonPrimitive.content) })
        "recentChangesDays" -> s.setRecentChangesDays(v.jsonPrimitive.int)
        "cleanWeeks" -> s.setCleanWeeks(v.jsonPrimitive.int)
        "quarantineDays" -> s.setQuarantineDays(v.jsonPrimitive.int)
        "potUpWarnCm" -> s.setPotUpWarnCm(v.jsonPrimitive.content)
        "latitude" -> s.setLatitude(v.jsonPrimitive.contentOrNull?.toDouble())
        "emptyOuterPotMinutes" -> s.setEmptyOuterPotMinutes(v.jsonPrimitive.int)
        "calendarLeaveOut" -> s.setCalendarPartShown(v.jsonObject.getValue("key").jsonPrimitive.content, v.jsonObject.getValue("shown").jsonPrimitive.boolean)
        "backListLength" -> s.setBackListLength(v.jsonPrimitive.int)
        "ghostOpacity" -> s.setGhostOpacity(v.jsonPrimitive.int)
        "waterCheck" -> s.setWaterCheck(WaterCheck.valueOf(v.jsonPrimitive.content))
        "everydayNames" -> s.setEverydayNames(EverydayNameLanguage.valueOf(v.jsonPrimitive.content))
        "language" -> s.setLanguage(v.jsonPrimitive.content)
        "yearHiddenFor" -> s.hideYear(v.jsonPrimitive.int)
        "easyDay" -> s.setEasyDay(v.jsonPrimitive.contentOrNull?.let(LocalDate::parse))
        else -> error("Unknown settings action: $field")
    }

    @Test
    fun eachSettingWritesTheSamePersonalRecordAsTheWebService() {
        val cases = wireJson.parseToJsonElement(goldenVectors("settings-writes")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 170, "The review regressions must also be present.")
        for (c in cases.map { it.jsonObject }) {
            val name = c.getValue("name").jsonPrimitive.content
            val input = c.getValue("input").jsonObject
            val expected = c.getValue("expected").jsonObject
            val ctx = local.copy(now = Instant.parse(input.getValue("now").jsonPrimitive.content))
            val old = input.getValue("stored").takeUnless { it == JsonNull }?.let {
                RawRecord.read(ctx.space, "settings", it.toString())
            }
            fun write() = apply(SettingsWrites(ctx, old), input.getValue("field").jsonPrimitive.content, input.getValue("argument"))
            if (expected.getValue("rejected").jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(name) { write() }
                continue
            }
            val change = write()
            val actual = when (change) {
                is RecordWrite.New -> change.record
                is RecordWrite.Edit -> requireNotNull(old).edit(change.edits)
            }
            assertEquals(RecordKey(ctx.space, "settings", SETTINGS_ID), actual.key, name)
            val want = expected.getValue("row").jsonObject
            if (change is RecordWrite.New) {
                // The web saves every field. The app saves the changed one, and the web reads the rest as the defaults.
                val field = input.getValue("field").jsonPrimitive.content
                assertEquals(listOf("id", field, "createdAt", "updatedAt"), actual.data.keys.toList(), name)
                assertEquals(want, JsonObject(settingDefaults + actual.data + ("deletedAt" to JsonNull)), name)
            } else assertEquals(want, actual.data, name)
        }
    }

    @Test
    fun aSavedChoiceCarriesTheNewTimestampThatSyncActuallyReads() {
        val old = RawRecord.read(local.space, "settings",
            """{"id":"$SETTINGS_ID","updatedAt":"2026-10-25T10:00:00Z","UpdatedAt":"2026-10-27T10:00:00Z","language":"en","future":42}""")
        val edited = old.edit(assertIs<RecordWrite.Edit>(SettingsWrites(local, old).setLanguage("da")).edits)
        val stamp = assertNotNull(app.stikling.core.sync.RecordStamp.read(edited.json, local.zone))

        assertEquals(now, stamp.updatedAt)
        assertEquals(JsonPrimitive("da"), edited.data["language"])
        assertEquals(JsonPrimitive(42), edited.data["future"])
    }

    @Test
    fun aRecordUnderAnotherIdIsEditedAndNotJoinedByASecondOne() {
        val other = "abcdef00-1234-4567-89ab-000000000009"
        val old = RawRecord.read(MainSpaces.person, "settings", """{"id":"$other","updatedAt":"2026-10-01T00:00:00Z","theme":"Dark"}""")
        val edit = assertIs<RecordWrite.Edit>(SettingsWrites(local, old).setLanguage("da"))
        assertEquals(old.key, edit.key)
        assertEquals(JsonPrimitive("Dark"), old.edit(edit.edits).data["theme"])
    }

    @Test
    fun aDeletedRecordStartsAgainUnderItsOwnIdWithAStampPastTheDeletion() {
        val other = "abcdef00-1234-4567-89ab-000000000009"
        val gone = "2026-11-01T12:02:00Z"
        val old = RawRecord.read(MainSpaces.person, "settings", """{"id":"$other","updatedAt":"$gone","deletedAt":"$gone"}""")
        val row = assertIs<RecordWrite.New>(SettingsWrites(local, old).setLanguage("da")).record
        assertEquals(old.key, row.key)
        assertTrue(Instant.parse(row.data.getValue("updatedAt").jsonPrimitive.content) > Instant.parse(gone))
    }

    @Test
    fun personalSettingsAreNeverWrittenIntoACollectionOrAnotherPersonsSpace() {
        val a = "abcdef00-1234-4567-89ab-000000000001"
        val b = "abcdef00-1234-4567-89ab-000000000002"
        val person = RecordSpace(RecordOwner.Person, a)
        val signed = local.copy(space = person, createdBy = a.uppercase())
        val new = assertIs<RecordWrite.New>(SettingsWrites(signed, null).setLanguage("da")).record
        assertEquals(person, new.key.space)
        assertFailsWith<IllegalArgumentException> { SettingsWrites(signed.copy(createdBy = b), null) }
        assertFailsWith<IllegalArgumentException> { SettingsWrites(local.copy(space = MainSpaces.collection), null) }
        assertFailsWith<IllegalArgumentException> { SettingsWrites(local, new) }
        assertFailsWith<IllegalArgumentException> { SettingsWrites(signed.copy(createdBy = null), null) }
        val alien = RawRecord.read(person, "plants", new.json)
        assertFailsWith<IllegalArgumentException> { SettingsWrites(signed, alien) }
    }
}
