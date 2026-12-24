package app.stikling.core.care

import app.stikling.core.goldenVectors
import app.stikling.core.sync.timestamp
import app.stikling.core.sync.wireJson
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/** Run the shared Stikling.Core fixtures in tests/golden-vectors. */
class CareGoldenVectorsTest {
    private val zone = TimeZone.UTC

    private fun JsonObject.text(name: String): String = getValue(name).jsonPrimitive.content

    private fun JsonObject.stringOrNull(name: String): String? =
        this[name]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content

    private fun JsonObject.dateOrNull(name: String): LocalDate? =
        stringOrNull(name)?.let(LocalDate::parse)

    private fun JsonObject.intOrNull(name: String): Int? =
        this[name]?.takeIf { it !is JsonNull }?.jsonPrimitive?.int

    private fun JsonObject.doubleOrNull(name: String): Double? =
        this[name]?.takeIf { it !is JsonNull }?.jsonPrimitive?.double

    private fun JsonObject.boolOrNull(name: String): Boolean? =
        this[name]?.takeIf { it !is JsonNull }?.jsonPrimitive?.boolean

    private fun JsonObject.instantOrNull(name: String): Instant? =
        stringOrNull(name)?.let { requireNotNull(timestamp(it, zone)) }

    private fun JsonObject.arrayOrNull(name: String): JsonArray? =
        this[name]?.takeIf { it is JsonArray }?.jsonArray

    private inline fun <reified T : Enum<T>> JsonObject.enumOrNull(name: String): T? =
        stringOrNull(name)?.let { enumValueOf<T>(it) }

    private fun plantOf(json: JsonObject) = PlantCareSubject(
        id = json.text("id"),
        growingSeason = json.enumOrNull<GrowingSeason>("growingSeason"),
        dormantSince = json.dateOrNull("dormantSince"),
        waterAt = json.intOrNull("waterAt"),
        wateringSince = json.dateOrNull("wateringSince"),
        notLogged = json.arrayOrNull("notLogged")?.map {
            val row = it.jsonObject
            NotLoggedStretch(LocalDate.parse(row.text("from")), LocalDate.parse(row.text("to")))
        } ?: emptyList(),
        inCollection = json.boolOrNull("inCollection") ?: true,
        deletedAt = json.instantOrNull("deletedAt"),
        displayName = json.stringOrNull("displayName") ?: "",
    )

    private fun logOf(json: JsonObject) = CareLog(
        id = json.text("id"),
        plantId = json.text("plantId"),
        occurredOn = LocalDate.parse(json.text("occurredOn")),
        kind = enumValueOf<CareKind>(json.text("kind")),
        moisture = json.intOrNull("moisture"),
        createdAt = requireNotNull(timestamp(json.text("createdAt"), zone)),
        deletedAt = json.instantOrNull("deletedAt"),
    )

    private fun entryOf(json: JsonObject) = TimelineEntry(
        id = json.text("id"),
        subjectId = json.text("subjectId"),
        subjectType = enumValueOf<SubjectType>(json.text("subjectType")),
        kind = enumValueOf<TimelineKind>(json.text("kind")),
        text = json.stringOrNull("text"),
        occurredAt = requireNotNull(timestamp(json.text("occurredAt"), zone)),
        deletedAt = json.instantOrNull("deletedAt"),
    )

    private fun stretchOf(json: JsonObject) = AwayStretch(
        id = json.text("id"),
        from = LocalDate.parse(json.text("from")),
        until = LocalDate.parse(json.text("until")),
        kind = json.stringOrNull("kind")?.let { AwayKindWire.read(JsonPrimitive(it)) } ?: AwayKind.Away,
        deletedAt = json.instantOrNull("deletedAt"),
    )

    private fun cases(file: String, check: (String, JsonObject, JsonObject) -> Unit) {
        val root = wireJson.parseToJsonElement(goldenVectors(file)).jsonObject
        val rows = root.getValue("cases").jsonArray
        assertTrue(rows.isNotEmpty(), file)
        for (row in rows) {
            val case = row.jsonObject
            check(case.text("name"), case.getValue("input").jsonObject, case.getValue("expected").jsonObject)
        }
    }

    @Test
    fun wateringGuess() = cases("watering-guess") { name, input, expected ->
        val guess = WateringGuess.of(
            plantOf(input.getValue("plant").jsonObject),
            input.getValue("logs").jsonArray.map { logOf(it.jsonObject) },
            emptyList(),
            enumValueOf<WateringForm>(input.text("form")),
            input.getValue("lit").jsonPrimitive.boolean,
            enumValueOf<Hemisphere>(input.text("hemisphere")),
            LocalDate.parse(input.text("today")),
            input.doubleOrNull("seasonFactor"),
            input.getValue("stretches").jsonArray.map { stretchOf(it.jsonObject) },
            zone,
        )
        val actual = buildJsonObject {
            put("form", guess.form.name)
            put("mode", guess.mode.name)
            put("lastWatered", JsonPrimitive(guess.lastWatered?.toString()))
            put("daysSince", JsonPrimitive(guess.daysSince))
            put("usualDays", JsonPrimitive(guess.usualDays))
            put("learnedFrom", guess.learnedFrom)
            put("wateringsNeeded", guess.wateringsNeeded)
            put("checkOn", JsonPrimitive(guess.checkOn?.toString()))
            put("latestReading", guess.latestReading?.let {
                buildJsonObject {
                    put("value", it.value)
                    put("on", it.on.toString())
                    put("daysAgo", it.daysAgo)
                }
            } ?: JsonNull)
            put("seasonAdjusted", guess.seasonAdjusted)
            put("daysShortening", guess.daysShortening)
        }
        assertEquals(expected, actual, name)
    }

    @Test
    fun growingSeasons() = cases("growing-seasons") { name, input, expected ->
        val today = LocalDate.parse(input.text("today"))
        val plant = plantOf(input.getValue("plant").jsonObject)
        val hemisphere = enumValueOf<Hemisphere>(input.text("hemisphere"))
        val timeline = input.getValue("timeline").jsonArray.map { entryOf(it.jsonObject) }
        val periods = DormantPeriods.of(plant, timeline, zone)
        val actual = buildJsonObject {
            put("daysShortening", Seasons.daysShortening(today, hemisphere))
            put("brighterHalf", Seasons.inBrighterHalf(today, hemisphere))
            put("windowStart", JsonPrimitive(RestSeason.windowStart(plant, periods, hemisphere, today)?.toString()))
        }
        assertEquals(expected, actual, name)
    }
}
