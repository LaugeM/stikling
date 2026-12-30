package app.stikling.core.photos

import app.stikling.core.care.SubjectType
import app.stikling.core.goldenVectors
import app.stikling.core.model.Photo
import app.stikling.core.model.RecordReader
import app.stikling.core.sync.wireJson
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

class GhostChoicesTest {
    @Test
    fun choicesMatchTheWebCamera() = runTest {
        val reader = RecordReader(TimeZone.UTC)
        val cases = wireJson.parseToJsonElement(goldenVectors("ghost-choices")).jsonObject.getValue("cases").jsonArray
        for (case in cases.map { it.jsonObject }) {
            val input = case.getValue("input").jsonObject
            val photos = input.getValue("photos").jsonArray.map { reader.decode<Photo>(it.jsonObject, keepDeleted = true)!! }
            val type = SubjectType.valueOf(input.getValue("type").jsonPrimitive.content)
            val id = input.getValue("subject").jsonPrimitive.content
            val expected = case.getValue("expected").jsonArray.map { it.jsonPrimitive.content }
            assertEquals(expected, ghostChoices(photos, type, id).map { it.id })
            // Call the round's real offline read too, not just the ordering rule on predecoded models.
            val store = TodayStore(buildJsonObject { put("photos", input.getValue("photos")) })
            assertEquals(expected, store.ghostChoices(store.space, type, id, TimeZone.UTC).map { it.id })
        }
    }
}
