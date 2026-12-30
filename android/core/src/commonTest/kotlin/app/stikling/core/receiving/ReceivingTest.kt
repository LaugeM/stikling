package app.stikling.core.receiving

import app.stikling.core.goldenVectors
import app.stikling.core.storage.MainSpaces
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class ReceivingTest {
    @Test fun receivedCopiesMatchWebRecords() {
        val cases = Json.parseToJsonElement(goldenVectors("receiving")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 4)
        for (case in cases) {
            val input = case.jsonObject.getValue("input").jsonObject
            val copy = ShareCopy.read(input.getValue("copy").toString())
            val request = input.getValue("request").jsonObject
            fun field(key: String) = request.getValue(key).jsonPrimitive.contentOrNull
            val now = Instant.parse(input.getValue("now").jsonPrimitive.content)
            val rules = ReceivedRecords(copy, WriteContext(MainSpaces.collection, now, TimeZone.UTC, null) { error("random id") })
            val rows = rules.initial(ReceiveRequest(field("nickname"), field("givenBy"), field("placeId"),
                field("count")!!.toInt()), copy.ids.keys).map { JsonObject(it.data - "updatedAt") }
            val actual = buildJsonObject {
                put("plant", if (copy.plant) rows.first() else JsonNull)
                put("propagation", if (!copy.plant) rows.first() else JsonNull)
                put("timeline", rows[1])
                put("history", rows[2])
                put("photos", JsonArray(rows.drop(3)))
            }
            assertEquals(case.jsonObject.getValue("expected"), actual, case.jsonObject["name"].toString())
        }
    }
}
