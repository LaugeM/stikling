package app.stikling.core.lights

import app.stikling.core.edits.EditAnswers
import app.stikling.core.lights.GrowLightNumber.Problem
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class GrowLightNumberTest {
    @Test fun ambiguousWattsAndNonDecimalSchedulesWarnRatherThanClearing() {
        for (text in listOf("1,000", " +1.500 ", "-1,250", "12,345.678")) {
            val parsed = GrowLightNumber.watts(text)
            assertEquals(Problem.GroupedWatts, parsed.problem, text)
            assertFailsWith<IllegalArgumentException>(text) { parsed.forSave() }
        }
        for (text in listOf("1e1", "5E-1", "12 h", "7,5.0", "＋8", ".", "\u001c")) {
            for (parsed in listOf(GrowLightNumber.hours(text), GrowLightNumber.watts(text))) {
                assertEquals(Problem.NotANumber, parsed.problem, text)
                assertFailsWith<IllegalArgumentException>(text) { parsed.forSave() }
            }
        }
    }

    @Test fun zerosHalvesAndWholeWattsUseTheWebLimitsAfterParsing() {
        fun hours(text: String) = GrowLightNumber.hours(text).forSave().content
        fun watts(text: String) = GrowLightNumber.watts(text).forSave().content
        assertEquals("0", hours("-0,0"))
        assertEquals("0.5", hours(",5"))
        assertEquals("7.500", hours("+7,500"))
        assertEquals("24", hours("24."))
        assertEquals("1", watts("+0,5"))
        assertEquals("5000", watts("4999.5"))
        assertEquals("5000", watts("5000.49"))
        for (text in listOf("-0,5", "24.5", "7.25")) {
            assertEquals(Problem.HoursRange, GrowLightNumber.hours(text).problem, text)
        }
        for (text in listOf("0", ".49", "5000.5", "-12")) {
            assertEquals(Problem.WattsRange, GrowLightNumber.watts(text).problem, text)
        }
        assertEquals(JsonNull, GrowLightNumber.hours(" \t ").forSave())
        assertEquals(JsonNull, GrowLightNumber.watts(null).forSave())
    }

    @Test fun openingAnOlderScheduleDoesNotReformatItOnANoteEdit() {
        val space = RecordSpace(RecordOwner.Collection, "lamp-input-test")
        val id = "a0000000-0000-4000-8000-000000000001"
        val ctx = WriteContext(space, Instant.parse("2026-01-02T10:00:00Z"), TimeZone.UTC, null) { error("No history on a note edit") }
        val opened = RawRecord.read(space, "growLights",
            """{"id":"$id","name":"Reading lamp","watts":30,"hoursPerDay":75e-1,"future":"kept"}""")
        val box = GrowLightNumber.shownHours(opened.data.getValue("hoursPerDay").jsonPrimitive.content)
        assertEquals("7.5", box)
        assertEquals("7.5", GrowLightNumber.shownHours("7.5000"))
        assertEquals("mistyped", GrowLightNumber.shownHours("mistyped"))
        val typed = buildJsonObject {
            put("hoursPerDay", GrowLightNumber.hours(box).forSave())
            put("notes", "By the windowsill")
        }
        val update = RoomScreenEdits.save(id, "growLights", opened, opened, typed, setOf("notes"), EditAnswers(), ctx) { fields, row ->
            GrowLampWrites(ctx, CollectionRole.Editor).save(id, fields, listOfNotNull(row), LitCollection())
        }.single() as RecordWrite.Edit
        val saved = opened.editToSave(update.edits)
        assertEquals(JsonPrimitive("By the windowsill"), saved.data["notes"])
        assertEquals("75e-1", saved.data.getValue("hoursPerDay").jsonPrimitive.content)
        assertEquals(JsonPrimitive("kept"), saved.data["future"])
    }
}
