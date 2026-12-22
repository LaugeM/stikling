package app.stikling.core.photos

import app.stikling.core.goldenVectors
import app.stikling.core.sync.wireJson
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal fun photoCases(file: String): List<JsonObject> =
    wireJson.parseToJsonElement(goldenVectors(file)).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }

internal fun JsonObject.obj(name: String) = getValue(name).jsonObject
internal fun JsonObject.str(name: String) = getValue(name).jsonPrimitive.contentOrNull
internal val vectorZone = UtcOffset(hours = 1).asTimeZone()

/** JavaScript has no named time zones, so [named] gives them only where there are some. */
internal fun checkPhotoDates(named: ((String) -> TimeZone)?): Int {
    var run = 0
    for (case in photoCases("photo-dates")) {
        val input = case.obj("input")
        val name = input.str("zone")
        val zone = if (name == null) vectorZone else named?.invoke(name) ?: continue
        val (taken, source) = PhotoDates.pick(input.str("cameraDate"), input.str("fileName"),
            Instant.parse(input.str("fileDate")!!), Instant.parse(input.str("now")!!), zone)
        val expected = case.obj("expected")
        assertEquals(expected.str("takenAt"), taken.wire(), case.str("name"))
        assertEquals(expected.str("source"), source.name, case.str("name"))
        run++
    }
    assertTrue(run > 20)
    return run
}

